package com.jianofreo.job.service;

import com.jianofreo.job.config.AppProperties;
import com.jianofreo.job.dto.engine.EngineResult;
import com.jianofreo.tweenly.engine.v1.*;
import com.jianofreo.tweenly.engine.v1.Error;
import io.grpc.*;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

/** Talks to a small fake engine over real gRPC. What it answers is picked by the task's "mode". */
class EngineRunnerTest {

    private static final Metadata.Key<String> KEY = Metadata.Key.of("x-engine-key", Metadata.ASCII_STRING_MARSHALLER);

    private final CountDownLatch hungUp = new CountDownLatch(1);
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final List<ManagedChannel> channels = new CopyOnWriteArrayList<>();
    private volatile ChunkTask received;
    private Server server;
    private EngineRunner runner;

    @BeforeEach
    void start() throws IOException {
        server = server(0);
        runner = runner(server.getPort(), "key");
    }

    @AfterEach
    void stop() {
        runner.shutdown();
        channels.forEach(ManagedChannel::shutdownNow);
        server.shutdownNow();
        pool.shutdownNow();
    }

    private Server server(int port) throws IOException {
        // Netty comes with the client. Loopback only, so Windows doesn't ask about the firewall
        return io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
                .forAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), port))
                .executor(pool).addService(ServerInterceptors.intercept(new FakeEngine(), new CheckKey())).build().start();
    }

    private EngineRunner runner(int port, String key) {
        ManagedChannel channel = Grpc.newChannelBuilder("127.0.0.1:" + port, InsecureChannelCredentials.create()).build();
        channels.add(channel);
        return new EngineRunner(new AppProperties("unused", "/data", 2, "http://unused", "k", "unused", key, 1, 0, 30), channel);
    }

    private static class CheckKey implements ServerInterceptor {
        @Override
        public <Q, A> ServerCall.Listener<Q> interceptCall(ServerCall<Q, A> call, Metadata headers, ServerCallHandler<Q, A> next) {
            if ("key".equals(headers.get(KEY))) {
                return next.startCall(call, headers);
            }
            call.close(Status.UNAUTHENTICATED.withDescription("Wrong engine key"), new Metadata());
            return new ServerCall.Listener<>() { };
        }
    }

    private class FakeEngine extends EngineGrpc.EngineImplBase {
        @Override
        public void runChunk(ChunkTask task, StreamObserver<ChunkEvent> answer) {
            received = task;
            switch (task.getMode()) {
                case "ok" -> {
                    for (int n = 1; n <= 3; n++) answer.onNext(progress(n));
                    answer.onNext(ChunkEvent.getDefaultInstance()); // an event from a newer engine
                    answer.onNext(ChunkEvent.newBuilder().setDone(Done.newBuilder()
                            .setFramesDone(3).setFramesWritten(7).setOutputPath("/out/chunk_00000.mp4")).build());
                    answer.onCompleted();
                }
                case "error" -> {
                    answer.onNext(ChunkEvent.newBuilder().setError(Error.newBuilder().setMessage("boom")).build());
                    answer.onCompleted();
                }
                case "cut" -> {
                    answer.onNext(progress(1));
                    answer.onCompleted();
                }
                case "crash" -> {
                    answer.onNext(progress(1));
                    answer.onError(Status.UNAVAILABLE.asException());
                }
                default -> {
                    ((ServerCallStreamObserver<ChunkEvent>) answer).setOnCancelHandler(hungUp::countDown);
                    answer.onNext(progress(1));
                }
            }
        }
    }

    private static ChunkEvent progress(int frames) {
        return ChunkEvent.newBuilder().setProgress(Progress.newBuilder().setFramesDone(frames)).build();
    }

    private static com.jianofreo.job.dto.engine.ChunkTask task(String mode) {
        return new com.jianofreo.job.dto.engine.ChunkTask(7, 0, "/in.mp4", 0, 3, false, 2, mode, "24/1", 64, 48,
                "/out/chunk_00000.mp4", null);
    }

    @Test
    void doneWithProgress() {
        List<Integer> progress = new CopyOnWriteArrayList<>();
        EngineResult result = runner.run(task("ok"), progress::add);
        assertThat(result).isEqualTo(EngineResult.done(3, "/out/chunk_00000.mp4"));
        assertThat(progress).containsExactly(1, 2, 3);
        assertThat(received).isEqualTo(ChunkTask.newBuilder().setJobId(7).setSourcePath("/in.mp4").setFrameCount(3).setFactor(2)
                .setMode("ok").setFps("24/1").setWidth(64).setHeight(48).setOutputPath("/out/chunk_00000.mp4").build());
    }

    @Test
    void errorEventBecomesFailure() {
        assertThat(runner.run(task("error"), n -> { })).isEqualTo(EngineResult.failed("boom"));
    }

    @Test
    void anAnswerThatStopsHalfwayIsAFailure() {
        assertThat(runner.run(task("cut"), n -> { }).error()).contains("lost contact");
        assertThat(runner.run(task("crash"), n -> { }).error()).contains("lost contact");
    }

    @Test
    void aWrongKeyIsAFailure() {
        EngineRunner wrong = runner(server.getPort(), "other");
        assertThat(wrong.run(task("ok"), n -> { }).error()).contains("Wrong engine key");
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
        int port = server.getPort();
        server.shutdownNow().awaitTermination();
        Future<EngineResult> future = pool.submit(() -> runner.run(task("ok"), n -> { }));
        Thread.sleep(1200);
        assertThat(future.isDone()).isFalse();
        server = server(port);
        assertThat(future.get(10, TimeUnit.SECONDS).status()).isEqualTo(EngineResult.Status.DONE);
    }

    @Test
    void cancelWorksWhileTheEngineIsDown() throws Exception {
        server.shutdownNow().awaitTermination();
        Future<EngineResult> future = pool.submit(() -> runner.run(task("ok"), n -> { }));
        Thread.sleep(300);
        runner.cancelJob(7);
        assertThat(future.get(10, TimeUnit.SECONDS)).isEqualTo(EngineResult.cancelled());
    }

    @Test
    void aChunkThatTakesTooLongIsStopped() throws Exception {
        EngineResult result = runner.run(task("slow"), n -> { }, Deadline.after(500, TimeUnit.MILLISECONDS));
        assertThat(result).isEqualTo(EngineResult.failed("timed out after 30 min"));
        assertThat(hungUp.await(5, TimeUnit.SECONDS)).isTrue();
    }
}
