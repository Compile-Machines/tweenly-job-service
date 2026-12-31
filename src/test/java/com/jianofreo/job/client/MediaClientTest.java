package com.jianofreo.job.client;

import com.jianofreo.job.dto.media.MediaResponse;
import com.jianofreo.job.dto.media.MergeRequest;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.tweenly.media.v1.*;
import io.grpc.*;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

/** Talks to a small fake media-service over real gRPC. Media 5 exists, 6 is broken, the rest is not there. */
class MediaClientTest {

    private final AtomicReference<com.jianofreo.tweenly.media.v1.MergeRequest> merged = new AtomicReference<>();
    private Server server;
    private ManagedChannel channel;
    private MediaClient client;

    @BeforeEach
    void start() throws IOException {
        server = server(0);
        channel = Grpc.newChannelBuilder("127.0.0.1:" + server.getPort(), InsecureChannelCredentials.create()).build();
        client = new MediaClient(channel);
    }

    @AfterEach
    void stop() {
        channel.shutdownNow();
        server.shutdownNow();
    }

    private Server server(int port) throws IOException {
        // Netty comes with the client. Loopback only, so Windows doesn't ask about the firewall
        return io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder
                .forAddress(new InetSocketAddress(InetAddress.getLoopbackAddress(), port)).addService(new FakeMedia()).build().start();
    }

    private class FakeMedia extends MediaGrpc.MediaImplBase {
        @Override
        public void getMedia(GetMediaRequest request, StreamObserver<MediaFile> answer) {
            if (request.getId() == 5) {
                answer.onNext(MediaFile.newBuilder().setId(5).setPath("/a.mp4").setFrameCount(0).build());
                answer.onCompleted();
            } else {
                answer.onError((request.getId() == 6 ? Status.INTERNAL.withDescription("Internal server error") : Status.NOT_FOUND).asException());
            }
        }

        @Override
        public void merge(com.jianofreo.tweenly.media.v1.MergeRequest request, StreamObserver<MediaFile> answer) {
            merged.set(request);
            answer.onNext(MediaFile.newBuilder().setId(9).setSizeBytes(5_000_000_000L).build());
            answer.onCompleted();
        }

        @Override
        public void deleteMedia(DeleteMediaRequest request, StreamObserver<DeleteMediaResponse> answer) {
            answer.onError(Status.NOT_FOUND.asException());
        }
    }

    @Test
    void valuesThatWereNotSentAreNull() {
        MediaResponse media = client.getMedia(5);
        assertThat(media.getPath()).isEqualTo("/a.mp4");
        assertThat(media.getFrameCount()).isZero();
        assertThat(media.getDurationMs()).isNull();
        assertThat(media.getHasAudio()).isNull();
    }

    @Test
    void errorsBecomeApiErrors() {
        assertThatThrownBy(() -> client.getMedia(404)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(e.getMessage()).isEqualTo("Source media 404 does not exist");
        });
        assertThatThrownBy(() -> client.getMedia(6)).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.BAD_GATEWAY));
    }

    @Test
    void mergeSendsEverything() {
        MediaResponse output = client.merge(new MergeRequest(7, 5, List.of("/b", "/a"), "clip_4x.mp4"));
        assertThat(output.getSizeBytes()).isEqualTo(5_000_000_000L);
        assertThat(merged.get()).isEqualTo(com.jianofreo.tweenly.media.v1.MergeRequest.newBuilder().setJobId(7).setSourceMediaId(5)
                .addChunkPaths("/b").addChunkPaths("/a").setOutputFileName("clip_4x.mp4").build());
    }

    @Test
    void deletingNeverThrows() {
        client.deleteMediaQuietly(null);
        client.deleteMediaQuietly(404);
        client.deleteWorkdirQuietly(7); // the fake doesn't know this call
    }

    @Test
    void waitsForAMediaServiceThatIsRestarting() throws Exception {
        int port = server.getPort();
        server.shutdownNow().awaitTermination();
        CompletableFuture<MediaResponse> answer = CompletableFuture.supplyAsync(() -> client.getMedia(5));
        Thread.sleep(500);
        assertThat(answer).isNotDone();
        server = server(port);
        assertThat(answer.get(10, TimeUnit.SECONDS).getId()).isEqualTo(5);
    }
}
