package com.jianofreo.job.client;

import com.jianofreo.job.dto.media.MediaResponse;
import com.jianofreo.job.dto.media.MergeRequest;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.tweenly.media.v1.DeleteMediaRequest;
import com.jianofreo.tweenly.media.v1.DeleteWorkdirRequest;
import com.jianofreo.tweenly.media.v1.GetMediaRequest;
import com.jianofreo.tweenly.media.v1.MediaFile;
import com.jianofreo.tweenly.media.v1.MediaGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * gRPC calls from job-service to media-service (src/main/proto/media.proto).
 *
 * Every call waits for a connection instead of failing at once. Otherwise calls would keep failing for a while after
 * media-service is back, because gRPC pauses longer and longer between its own tries to connect.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaClient {

    private static final long GET_SECONDS = 10;
    /** Short: deleting a job makes up to three of these calls while somebody waits. */
    private static final long DELETE_SECONDS = 4;

    private final ManagedChannel mediaChannel;

    public MediaResponse getMedia(Integer mediaId) {
        try {
            return toResponse(stub().withDeadlineAfter(GET_SECONDS, TimeUnit.SECONDS)
                    .getMedia(GetMediaRequest.newBuilder().setId(mediaId).build()));
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.NOT_FOUND) {
                throw ApiException.badRequest("Source media " + mediaId + " does not exist");
            }
            throw failed(e);
        }
    }

    /** No time limit: joining a long video takes a while. While media-service restarts, this waits for it. */
    public MediaResponse merge(MergeRequest request) {
        var message = com.jianofreo.tweenly.media.v1.MergeRequest.newBuilder()
                .setJobId(request.getJobId()).setSourceMediaId(request.getSourceMediaId()).addAllChunkPaths(request.getChunkPaths());
        if (request.getOutputFileName() != null) {
            message.setOutputFileName(request.getOutputFileName());
        }
        try {
            return toResponse(stub().merge(message.build()));
        } catch (StatusRuntimeException e) {
            throw failed(e);
        }
    }

    /** Best effort: a missing file must never block deleting a job. Returns whether the file is gone. */
    public boolean deleteMediaQuietly(Integer mediaId) {
        if (mediaId == null) {
            return true;
        }
        try {
            stub().withDeadlineAfter(DELETE_SECONDS, TimeUnit.SECONDS)
                    .deleteMedia(DeleteMediaRequest.newBuilder().setId(mediaId).build());
            return true;
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.NOT_FOUND) { // already gone
                return true;
            }
            log.warn("Could not delete media {}: {}", mediaId, e.getMessage());
            return false;
        }
    }

    public void deleteWorkdirQuietly(Integer jobId) {
        try {
            stub().withDeadlineAfter(DELETE_SECONDS, TimeUnit.SECONDS)
                    .deleteWorkdir(DeleteWorkdirRequest.newBuilder().setJobId(jobId).build());
        } catch (StatusRuntimeException e) {
            log.warn("Could not delete workdir of job {}: {}", jobId, e.getMessage());
        }
    }

    private MediaGrpc.MediaBlockingStub stub() {
        mediaChannel.resetConnectBackoff(); // if it is down, try again now
        return MediaGrpc.newBlockingStub(mediaChannel).withWaitForReady();
    }

    private static ApiException failed(StatusRuntimeException e) {
        Status status = e.getStatus();
        boolean unavailable = status.getCode() == Status.Code.UNAVAILABLE || status.getCode() == Status.Code.DEADLINE_EXCEEDED;
        log.warn("media_call_failed {}", e.getMessage());
        return new ApiException(HttpStatus.BAD_GATEWAY, unavailable ? "media-service is unavailable"
                : "media-service: " + (status.getDescription() == null ? status.getCode() : status.getDescription()));
    }

    private static MediaResponse toResponse(MediaFile file) {
        return new MediaResponse(file.getId(),
                file.hasKind() ? file.getKind() : null,
                file.hasFileName() ? file.getFileName() : null,
                file.hasPath() ? file.getPath() : null,
                file.hasSizeBytes() ? (Long) file.getSizeBytes() : null,
                file.hasFps() ? file.getFps() : null,
                file.hasFpsValue() ? (Double) file.getFpsValue() : null,
                file.hasWidth() ? (Integer) file.getWidth() : null,
                file.hasHeight() ? (Integer) file.getHeight() : null,
                file.hasFrameCount() ? (Integer) file.getFrameCount() : null,
                file.hasDurationMs() ? (Long) file.getDurationMs() : null,
                file.hasHasAudio() ? (Boolean) file.getHasAudio() : null);
    }
}
