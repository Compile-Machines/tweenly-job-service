package com.jianofreo.job.service;

import com.jianofreo.job.config.AppProperties;
import com.jianofreo.job.dto.engine.ChunkTask;
import com.jianofreo.job.dto.engine.EngineResult;
import com.jianofreo.tweenly.engine.v1.ChunkEvent;
import com.jianofreo.tweenly.engine.v1.EngineGrpc;
import io.grpc.Context;
import io.grpc.Deadline;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.MetadataUtils;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * Gives the engine (tweenly-engine) one chunk over gRPC: {@code Engine.RunChunk} in src/main/proto/engine.proto.
 * The answer is a stream: progress while it works, then done / cancelled / error.
 *
 * The engine only does the math. Everything else (timeouts, cancelling, what a failure means) is decided here.
 * Ending the call is how a chunk is stopped: the engine then deletes its half-written file.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EngineRunner {

    /** How long to keep trying when nothing answers, so updating the engine doesn't fail the videos in progress. */
    private static final Duration PATIENCE = Duration.ofSeconds(60);
    private static final Metadata.Key<String> ENGINE_KEY = Metadata.Key.of("x-engine-key", Metadata.ASCII_STRING_MARSHALLER);

    private final AppProperties props;
    private final ManagedChannel engineChannel;

    /** Chunks at the engine right now, by job id, so a cancel can find them. */
    private final Map<Integer, Set<Context.CancellableContext>> running = new ConcurrentHashMap<>();

    /** Blocks until the engine is finished. onProgress receives "source frames finished" counts. */
    public EngineResult run(ChunkTask task, IntConsumer onProgress) {
        return run(task, onProgress, Deadline.after(props.chunkTimeoutMinutes(), TimeUnit.MINUTES));
    }

    EngineResult run(ChunkTask task, IntConsumer onProgress, Deadline deadline) {
        int jobId = task.getJobId();
        Context.CancellableContext call = Context.ROOT.withCancellation();
        running.compute(jobId, (id, calls) -> {
            Set<Context.CancellableContext> set = calls == null ? ConcurrentHashMap.newKeySet() : calls;
            set.add(call);
            return set;
        });
        Context before = call.attach(); // calls made by this thread now end when "call" is cancelled
        try {
            return read(call, task, onProgress, deadline);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return EngineResult.failed("interrupted");
        } finally {
            call.detach(before);
            call.cancel(null); // also when we stopped reading halfway: the engine must not go on
            running.computeIfPresent(jobId, (id, calls) -> {
                calls.remove(call);
                return calls.isEmpty() ? null : calls; // atomic: no lost registration
            });
        }
    }

    private EngineResult read(Context call, ChunkTask task, IntConsumer onProgress, Deadline deadline) throws InterruptedException {
        long giveUp = System.nanoTime() + PATIENCE.toNanos();
        while (true) {
            boolean answered = false;
            try {
                Iterator<ChunkEvent> events = stub(deadline).runChunk(toMessage(task));
                while (events.hasNext()) {
                    ChunkEvent event = events.next();
                    answered = true;
                    switch (event.getEventCase()) {
                        case PROGRESS -> onProgress.accept(event.getProgress().getFramesDone());
                        case DONE -> {
                            return EngineResult.done(event.getDone().getFramesDone(), event.getDone().getOutputPath());
                        }
                        case CANCELLED -> {
                            return EngineResult.cancelled();
                        }
                        case ERROR -> {
                            return EngineResult.failed(event.getError().getMessage());
                        }
                        case EVENT_NOT_SET -> log.warn("engine_event_unknown job={} chunk={}", task.getJobId(), task.getChunkIndex());
                    }
                }
                return call.isCancelled() ? EngineResult.cancelled() : EngineResult.failed("lost contact with the engine");
            } catch (StatusRuntimeException e) {
                if (Thread.interrupted()) {
                    throw new InterruptedException();
                }
                if (call.isCancelled()) {
                    return EngineResult.cancelled();
                }
                Status status = e.getStatus();
                if (status.getCode() == Status.Code.DEADLINE_EXCEEDED) {
                    return EngineResult.failed("timed out after " + props.chunkTimeoutMinutes() + " min");
                }
                boolean down = status.getCode() == Status.Code.UNAVAILABLE && !answered;
                if (!down || System.nanoTime() > giveUp) {
                    return EngineResult.failed("lost contact with the engine: " + (down ? "it is not running" : e.getMessage()));
                }
            }
            Thread.sleep(1000);
            engineChannel.resetConnectBackoff(); // gRPC itself would wait longer and longer between tries
        }
    }

    private EngineGrpc.EngineBlockingStub stub(Deadline deadline) {
        Metadata headers = new Metadata();
        headers.put(ENGINE_KEY, props.engineKey());
        return EngineGrpc.newBlockingStub(engineChannel).withDeadline(deadline)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));
    }

    private static com.jianofreo.tweenly.engine.v1.ChunkTask toMessage(ChunkTask task) {
        var message = com.jianofreo.tweenly.engine.v1.ChunkTask.newBuilder()
                .setJobId(task.getJobId()).setChunkIndex(task.getChunkIndex())
                .setSourcePath(task.getSourcePath()).setOutputPath(task.getOutputPath())
                .setStartFrame(task.getStartFrame()).setFrameCount(task.getFrameCount()).setLast(task.getLast())
                .setFactor(task.getFactor()).setMode(task.getMode())
                .setFps(task.getFps()).setWidth(task.getWidth()).setHeight(task.getHeight());
        if (task.getPreprocess() != null) {
            message.setPreprocess(task.getPreprocess());
        }
        return message.build();
    }

    /** Stops every chunk of this job (called when the job is cancelled or fails). */
    public void cancelJob(int jobId) {
        Set<Context.CancellableContext> calls = running.get(jobId);
        if (calls != null && !calls.isEmpty()) {
            log.info("engine_stopping job={} chunks={}", jobId, calls.size());
            calls.forEach(call -> call.cancel(null));
        }
    }

    @PreDestroy
    public void shutdown() {
        running.values().forEach(calls -> calls.forEach(call -> call.cancel(null)));
    }
}
