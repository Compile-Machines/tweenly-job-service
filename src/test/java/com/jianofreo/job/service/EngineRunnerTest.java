package com.jianofreo.job.service;

import com.jianofreo.job.config.AppProperties;
import com.jianofreo.job.dto.engine.ChunkTask;
import com.jianofreo.job.dto.engine.EngineResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Talks to a small fake engine over real HTTP. What it answers is picked by the task's "mode". */
class EngineRunnerTest {

    private final CountDownLatch hungUp = new CountDownLatch(1);
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private HttpServer server;
    private EngineRunner runner;

    @BeforeEach
    void start() throws IOException {
        server = server(0);
        runner = runner(server.getAddress().getPort(), "key");
    }

    @AfterEach
    void stop() {
        runner.shutdown();
        server.stop(0);
        pool.shutdownNow();
    }

    private HttpServer server(int port) throws IOException {
        HttpServer created = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
        created.setExecutor(pool);
        created.createContext("/internal/chunks", this::answer);
        created.start();
        return created;
    }

    private static EngineRunner runner(int port, String key) {
        return new EngineRunner(new AppProperties("http://unused", "/data", 2, "http://unused", "k",
                "http://127.0.0.1:" + port, key, 1, 0, 30), JsonMapper.builder().build());
    }

    private void answer(HttpExchange exchange) throws IOException {
        String task = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (!"key".equals(exchange.getRequestHeaders().getFirst("X-Engine-Key"))) {
            exchange.sendResponseHeaders(401, -1);
            return;
        }
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            if (task.contains("\"ok\"")) {
                for (int n = 1; n <= 3; n++) line(out, "{\"event\":\"progress\",\"framesDone\":" + n + "}");
                line(out, "not json");
                line(out, "{\"event\":\"done\",\"framesDone\":3,\"framesWritten\":7,\"outputPath\":\"/out/chunk_00000.mp4\"}");
            } else if (task.contains("\"error\"")) {
                line(out, "{\"event\":\"error\",\"message\":\"boom\"}");
            } else if (task.contains("\"cut\"")) {
                line(out, "{\"event\":\"progress\",\"framesDone\":1}");
            } else {
                while (true) {
                    line(out, "{\"event\":\"progress\",\"framesDone\":1}");
                    Thread.sleep(20);
                }
            }
        } catch (IOException e) {
            hungUp.countDown();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void line(OutputStream out, String json) throws IOException {
        out.write((json + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static ChunkTask task(String mode) {
        return new ChunkTask(7, 0, "/in.mp4", 0, 3, false, 2, mode, "24/1", 64, 48, "/out/chunk_00000.mp4", null);
    }

    @Test
    void doneWithProgress() {
        List<Integer> progress = new CopyOnWriteArrayList<>();
        EngineResult result = runner.run(task("ok"), progress::add);
        assertThat(result).isEqualTo(EngineResult.done(3, "/out/chunk_00000.mp4"));
        assertThat(progress).containsExactly(1, 2, 3);
    }

    @Test
    void errorEventBecomesFailure() {
        assertThat(runner.run(task("error"), n -> { })).isEqualTo(EngineResult.failed("boom"));
    }

    @Test
    void anAnswerThatStopsHalfwayIsAFailure() {
        assertThat(runner.run(task("cut"), n -> { }).error()).contains("lost contact");
    }

    @Test
    void aWrongKeyIsAFailure() {
        EngineRunner wrong = runner(server.getAddress().getPort(), "other");
        assertThat(wrong.run(task("ok"), n -> { }).error()).contains("401");
        wrong.shutdown();
    }

    @Test
    void cancelHangsUpOnTheEngine() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        Future<EngineResult> future = pool.submit(() -> runner.run(task("slow"), n -> started.countDown()));
        assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
        runner.cancelJob(7);
        assertThat(future.get(5, TimeUnit.SECONDS)).isEqualTo(EngineResult.cancelled());
        assertThat(hungUp.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void waitsForAnEngineThatIsRestarting() throws Exception {
        int port = server.getAddress().getPort();
        server.stop(0);
        Future<EngineResult> future = pool.submit(() -> runner.run(task("ok"), n -> { }));
        Thread.sleep(1200);
        assertThat(future.isDone()).isFalse();
        server = server(port);
        assertThat(future.get(10, TimeUnit.SECONDS).status()).isEqualTo(EngineResult.Status.DONE);
    }

    @Test
    void cancelWorksWhileTheEngineIsDown() throws Exception {
        server.stop(0);
        Future<EngineResult> future = pool.submit(() -> runner.run(task("ok"), n -> { }));
        Thread.sleep(300);
        runner.cancelJob(7);
        assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(EngineResult.cancelled());
    }
}
