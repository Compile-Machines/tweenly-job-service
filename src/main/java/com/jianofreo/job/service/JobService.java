package com.jianofreo.job.service;

import com.jianofreo.job.client.MediaClient;
import com.jianofreo.job.config.AppProperties;
import com.jianofreo.job.dto.job.ChunkResponse;
import com.jianofreo.job.dto.job.JobRequest;
import com.jianofreo.job.dto.job.JobResponse;
import com.jianofreo.job.dto.media.MediaResponse;
import com.jianofreo.job.dto.engine.ChunkTask;
import com.jianofreo.job.entity.ChunkStatus;
import com.jianofreo.job.entity.Job;
import com.jianofreo.job.entity.JobChunk;
import com.jianofreo.job.entity.JobStatus;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.job.repository.JobChunkRepository;
import com.jianofreo.job.repository.JobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.ResourceAccessException;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class JobService {

    private static final List<JobStatus> ACTIVE = List.of(JobStatus.QUEUED, JobStatus.PROCESSING, JobStatus.MERGING);

    static final Duration API_VIDEO_LIFETIME = QuotaService.WINDOW;

    private final JobRepository jobRepository;
    private final JobChunkRepository jobChunkRepository;
    private final MediaClient mediaClient;
    private final JobEventPublisher jobEventPublisher;
    private final JobRunner jobRunner;
    private final ProgressTracker progressTracker;
    private final QuotaService quotaService;
    private final AppProperties props;

    /**
     * 1. ask media-service what the source video is (fps, frames, size)
     * 2. plan frame-range chunks
     * 3. save job + chunks
     * 4. hand the chunks to the JobRunner: free engine threads start on them right away
     */
    public JobResponse createJob(JobRequest request) {
        // Plan limits before any work: a rejected request costs nothing
        quotaService.checkRequest(request.getOwnerId(), request.getClientKey(), request.getFactor(), request.isViaApi());

        MediaResponse media;
        try {
            media = mediaClient.getMedia(request.getSourceMediaId());
        } catch (ResourceAccessException e) {
            throw MediaClient.unavailable(e);
        }
        quotaService.checkVideo(request.getOwnerId(), request.getClientKey(),
                media.getDurationMs() == null ? 0 : media.getDurationMs(), request.isViaApi());

        String mode = request.getMode() == null ? "flow" : request.getMode();
        String preprocess = request.getPreprocess() == null || request.getPreprocess().isBlank() ? null : request.getPreprocess();
        int framesPerChunk = ChunkPlanner.framesPerChunk(media.getFpsValue(), props.chunkSeconds());
        List<ChunkPlanner.ChunkPlan> plans = ChunkPlanner.plan(media.getFrameCount(), framesPerChunk);

        Instant now = Instant.now();
        Job job = new Job(null, null, JobStatus.QUEUED, mode, request.getFactor(), 0, null,
                media.getId(), null,
                media.getFileName(), media.getPath(), media.getFps(), media.getFpsValue(),
                media.getWidth(), media.getHeight(), media.getFrameCount(), media.getDurationMs(),
                media.getHasAudio(), media.getSizeBytes(), null,
                plans.size(), 0, now, now, null, null, preprocess, request.getOwnerId(), request.getClientKey(),
                request.isViaApi(), request.isViaApi() ? now.plus(API_VIDEO_LIFETIME) : null, null);
        Job saved = jobRepository.save(job);

        List<JobChunk> chunks = new ArrayList<>();
        for (ChunkPlanner.ChunkPlan plan : plans) {
            chunks.add(new JobChunk(null, saved, plan.index(), plan.startFrame(), plan.frameCount(),
                    ChunkStatus.PENDING, null, null, null, null));
        }
        jobChunkRepository.saveAll(chunks);
        progressTracker.seed(saved.getId(), chunks);

        List<ChunkTask> tasks = new ArrayList<>();
        for (ChunkPlanner.ChunkPlan plan : plans) {
            tasks.add(new ChunkTask(saved.getId(), plan.index(), media.getPath(),
                    plan.startFrame(), plan.frameCount(), plan.last(), saved.getFactor(), mode,
                    media.getFps(), media.getWidth(), media.getHeight(), chunkOutputPath(saved.getId(), plan.index()), preprocess));
        }
        jobRunner.start(tasks);
        jobEventPublisher.publishJobChanged(saved);

        log.info("job_created id={} file={} frames={} factor={} mode={} chunks={}x{}f",
                saved.getId(), saved.getFileName(), saved.getFrameCount(), saved.getFactor(), mode,
                plans.size(), framesPerChunk);
        return JobMapper.toResponse(saved);
    }

    /**
     * The waiting chunks are only in this process's memory, so a restart loses the work in flight. Mark those jobs as failed
     * on startup instead of leaving them "processing" forever.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedJobs() {
        for (Job job : jobRepository.findByStatusIn(ACTIVE)) {
            job.setStatus(JobStatus.FAILED);
            job.setErrorMessage("Interrupted by a restart. Please upload the video again.");
            job.setFinishedAt(Instant.now());
            job.setUpdatedAt(Instant.now());
            jobRepository.save(job);
            log.warn("job_interrupted id={}", job.getId());
        }
    }

    /** @param viaApi the videos of the developer API, or the ones of the website: they are never mixed */
    public List<JobResponse> listJobs(String ownerId, int limit, boolean activeOnly, boolean viaApi) {
        PageRequest page = PageRequest.of(0, Math.max(1, Math.min(200, limit)));
        return jobRepository.history(ownerId, viaApi, activeOnly ? ACTIVE : List.of(JobStatus.values()), page).stream()
                .map(JobMapper::toResponse).toList();
    }

    public JobResponse getJob(Integer id) {
        return JobMapper.toResponse(findJob(id));
    }

    public List<ChunkResponse> getChunks(Integer jobId) {
        findJob(jobId);
        return jobChunkRepository.findByJob_IdOrderByChunkIndexAsc(jobId).stream()
                .map(chunk -> JobMapper.toResponse(chunk, chunk.getStatus() == ChunkStatus.COMPLETED
                        ? chunk.getFrameCount()
                        : progressTracker.framesDone(jobId, chunk.getChunkIndex())))
                .toList();
    }

    public JobResponse cancelJob(Integer id) {
        return cancelJob(id, "Cancelled by user");
    }

    /** @param reason what the owner reads on the video */
    public JobResponse cancelJob(Integer id, String reason) {
        for (int attempt = 0; ; attempt++) {
            Job job = findJob(id);
            if (job.getStatus().isTerminal()) {
                return JobMapper.toResponse(job);
            }
            job.setStatus(JobStatus.CANCELLED);
            job.setErrorMessage(reason);
            job.setFinishedAt(Instant.now());
            job.setUpdatedAt(Instant.now());
            try {
                Job saved = jobRepository.save(job);
                jobRunner.cancel(id);
                jobEventPublisher.publishJobChanged(saved);
                progressTracker.clear(id);
                mediaClient.deleteWorkdirQuietly(id);
                log.info("job_cancelled id={}", id);
                return JobMapper.toResponse(saved);
            } catch (ObjectOptimisticLockingFailureException e) {
                if (attempt >= 3) throw e; // the progress listener saved at the same moment: reload and retry
            }
        }
    }

    /**
     * A deleted API video loses its files at once, but its row stays until it leaves the 24-hour window: a program
     * could otherwise delete every video right away and never reach the daily limit.
     */
    private void deleteApiJob(Integer id) {
        cancelJob(id); // does nothing when it already finished
        Job job = findJob(id);
        mediaClient.deleteMediaQuietly(job.getSourceMediaId());
        mediaClient.deleteMediaQuietly(job.getOutputMediaId());
        job.setDeletedAt(Instant.now());
        jobRepository.save(job);
        log.info("api_job_deleted id={}", id);
    }

    /** API videos are kept for a day, so nobody has to delete them and the disk doesn't fill up. */
    @Scheduled(fixedDelay = 10, initialDelay = 1, timeUnit = TimeUnit.MINUTES)
    public void deleteExpiredApiJobs() {
        for (Job job : jobRepository.findTop200ByExpiresAtBeforeOrderByIdAsc(Instant.now())) {
            if (!job.getStatus().isTerminal()) continue;
            try {
                delete(job);
            } catch (RuntimeException e) {
                log.warn("could_not_delete_expired id={} error={}", job.getId(), e.getMessage());
            }
        }
    }

    public void deleteJob(Integer id) {
        Job job = findJob(id);
        if (job.isApi()) deleteApiJob(id);
        else delete(job);
    }

    private void delete(Job job) {
        Integer id = job.getId();
        if (!job.getStatus().isTerminal()) {
            jobRunner.cancel(id);
        }
        mediaClient.deleteMediaQuietly(job.getSourceMediaId());
        mediaClient.deleteMediaQuietly(job.getOutputMediaId());
        mediaClient.deleteWorkdirQuietly(id);
        jobChunkRepository.deleteByJob_Id(id);
        jobRepository.deleteById(id);
        progressTracker.clear(id);
        if (!job.isApi()) jobEventPublisher.publishJobDeleted(id, job.getOwnerId());
        log.info("job_deleted id={}", id);
    }

    /** Moves the jobs of a guest browser to the account that just signed up or logged in. */
    public int claimJobs(String from, String to) {
        if (!from.startsWith("g:") || !to.startsWith("u:")) {
            throw ApiException.badRequest("Only guest jobs can be moved to an account");
        }
        int moved = jobRepository.reassignOwner(from, to);
        log.info("jobs_claimed moved={}", moved);
        return moved;
    }

    Job findJob(Integer id) {
        return jobRepository.findById(id).filter(job -> job.getDeletedAt() == null).orElseThrow(() -> ApiException.notFound("Job " + id + " not found"));
    }

    private String chunkOutputPath(Integer jobId, int chunkIndex) {
        return Path.of(props.storageRoot(), "jobs", String.valueOf(jobId), String.format("chunk_%05d.mp4", chunkIndex))
                .toString().replace('\\', '/');
    }
}
