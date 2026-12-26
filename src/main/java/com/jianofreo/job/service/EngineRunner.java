package com.jianofreo.job.service;

import com.jianofreo.job.config.AppProperties;
import com.jianofreo.job.dto.engine.ChunkTask;
import com.jianofreo.job.dto.engine.EngineEvent;
import com.jianofreo.job.dto.engine.EngineResult;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.IntConsumer;

/**
 * Gives the engine (tweenly-engine) one chunk: {@code POST /internal/chunks}.
 *
 *   request   the chunk task as JSON
 *   response  one JSON event per line while it works: progress / done / cancelled / error
 *
 * The engine only does the math. Everything else (timeouts, cancelling, what a failure means) is decided here.
 * Closing the connection is how a chunk is stopped: the engine then deletes its half-written file.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EngineRunner {

    /** How long to keep trying when nothing answers, so updating the engine doesn't fail the videos in progress. */
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    private final AppProperties props;
    private final ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();

    /** Chunks at the engine right now, by job id, so a cancel can find them. */
    private final Map<Integer, Set<Call>> running = new ConcurrentHashMap<>();

    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "engine-watchdog");
        thread.setDaemon(true);
        return thread;
    });

    /** Blocks until the engine is finished. onProgress receives "source frames finished" counts. */
    public EngineResult run(ChunkTask task, IntConsumer onProgress) {
        int jobId = task.getJobId();
        Call call = new Call();
        running.compute(jobId, (id, calls) -> {
            Set<Call> set = calls == null ? ConcurrentHashMap.newKeySet() : calls;
            set.add(call);
            return set;
        });
        ScheduledFuture<?> timeout = watchdog.schedule(() -> call.stop(true), props.chunkTimeoutMinutes(), TimeUnit.MINUTES);
        try {
            EngineEvent last = read(call, task, onProgress);
            if (last != null && "done".equals(last.getEvent())) {
                return EngineResult.done(last.getFramesDone() == null ? 0 : last.getFramesDone(), last.getOutputPath());
            }
            if (call.stopped) {
                return stopped(call);
            }
            if (last == null) {
                return EngineResult.failed("lost contact with the engine");
            }
            return "cancelled".equals(last.getEvent()) ? EngineResult.cancelled() : EngineResult.failed(last.getMessage());
        } catch (IOException | CancellationException e) {
            return call.stopped ? stopped(call) : EngineResult.failed("lost contact with the engine: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            call.stop(false);
            return EngineResult.failed("interrupted");
        } finally {
            timeout.cancel(false);
            running.computeIfPresent(jobId, (id, calls) -> {
                calls.remove(call);
                return calls.isEmpty() ? null : calls; // atomic: no lost registration
            });
        }
    }

    private EngineResult stopped(Call call) {
        return call.timedOut ? EngineResult.failed("timed out after " + props.chunkTimeoutMinutes() + " min") : EngineResult.cancelled();
    }

    /** Returns the last event that isn't progress, or null when the connection ended without one. */
    private EngineEvent read(Call call, ChunkTask task, IntConsumer onProgress) throws IOException, InterruptedException {
        HttpResponse<InputStream> response = connect(call, task);
        EngineEvent last = null;
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            if (response.statusCode() != 200) {
                throw new IOException("it answered " + response.statusCode());
            }
            String line;
            while ((line = lines.readLine()) != null) {
                EngineEvent event = parse(line, task);
                if (event == null) {
                    continue;
                }
                if (!"progress".equals(event.getEvent())) {
                    last = event;
                } else if (event.getFramesDone() != null) {
                    onProgress.accept(event.getFramesDone());
                }
            }
        }
        return last;
    }

    private HttpResponse<InputStream> connect(Call call, ChunkTask task) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(props.engineUrl() + "/internal/chunks"))
                .header("Content-Type", "application/json").header("X-Engine-Key", props.engineKey())
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(task))).build();
        long giveUp = System.nanoTime() + PATIENCE.toNanos();
        while (true) {
            CompletableFuture<HttpResponse<InputStream>> answer = http.sendAsync(request, HttpResponse.BodyHandlers.ofInputStream());
            call.waitingFor(answer);
            try {
                HttpResponse<InputStream> response = answer.get();
                call.reading(response.body());
                return response;
            } catch (ExecutionException e) {
                boolean down = e.getCause() instanceof ConnectException;
                if (!down || call.stopped || System.nanoTime() > giveUp) {
                    throw new IOException(down ? "it is not running" : String.valueOf(e.getCause().getMessage()), e.getCause());
                }
                Thread.sleep(1000);
            }
        }
    }

    /** Stops every chunk of this job (called when the job is cancelled or fails). */
    public void cancelJob(int jobId) {
        Set<Call> calls = running.get(jobId);
        if (calls != null && !calls.isEmpty()) {
            log.info("engine_stopping job={} chunks={}", jobId, calls.size());
            calls.forEach(call -> call.stop(false));
        }
    }

    @PreDestroy
    public void shutdown() {
        running.values().forEach(calls -> calls.forEach(call -> call.stop(false)));
        watchdog.shutdownNow();
    }

    private EngineEvent parse(String line, ChunkTask task) {
        try {
            return objectMapper.readValue(line, EngineEvent.class);
        } catch (JacksonException e) {
            log.warn("engine_answer_not_json job={} chunk={} line={}", task.getJobId(), task.getChunkIndex(), line);
            return null;
        }
    }

    /** One request to the engine, which another thread can end at any moment. */
    private static final class Call {
        private volatile boolean stopped;
        private volatile boolean timedOut;
        private CompletableFuture<?> answer;
        private InputStream body;

        synchronized void waitingFor(CompletableFuture<?> answer) {
            this.answer = answer;
            if (stopped) answer.cancel(true);
        }

        synchronized void reading(InputStream body) {
            this.body = body;
            if (stopped) close();
        }

        synchronized void stop(boolean timeout) {
            if (stopped) return;
            timedOut = timeout;
            stopped = true;
            if (answer != null) answer.cancel(true);
            close();
        }

        private void close() {
            if (body == null) return;
            try {
                body.close();
            } catch (IOException ignored) {
                // closed already
            }
        }
    }
}
