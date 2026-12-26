package com.jianofreo.job.service;

import com.jianofreo.job.client.MediaClient;
import com.jianofreo.job.entity.Job;
import com.jianofreo.job.entity.JobStatus;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.job.repository.JobChunkRepository;
import com.jianofreo.job.repository.JobRepository;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** What is different about a video that came through the developer API. */
class ApiJobTest {

    private final JobRepository jobs = mock(JobRepository.class);
    private final MediaClient media = mock(MediaClient.class);
    private final JobService service = new JobService(jobs, mock(JobChunkRepository.class), media,
            mock(JobEventPublisher.class), mock(JobRunner.class), mock(ProgressTracker.class), mock(QuotaService.class), null);

    private Job job(int id, JobStatus status) {
        Job job = new Job();
        job.setId(id);
        job.setStatus(status);
        job.setViaApi(true);
        job.setFactor(2);
        job.setSourceMediaId(10);
        job.setOutputMediaId(11);
        when(jobs.findById(id)).thenReturn(Optional.of(job));
        when(jobs.save(job)).thenReturn(job);
        return job;
    }

    @Test
    void deletingRemovesTheFilesButKeepsCountingForTheDailyLimit() {
        Job job = job(1, JobStatus.COMPLETED);
        service.deleteJob(1);
        verify(media).deleteMediaQuietly(10);
        verify(media).deleteMediaQuietly(11);
        verify(jobs, never()).deleteById(any());
        assertThat(job.getDeletedAt()).isNotNull();
        assertThatThrownBy(() -> service.getJob(1)).isInstanceOf(ApiException.class);
    }

    @Test
    void deletingARunningVideoStopsItFirst() {
        Job job = job(1, JobStatus.PROCESSING);
        service.deleteJob(1);
        assertThat(job.getStatus()).isEqualTo(JobStatus.CANCELLED);
    }

    @Test
    void expiredVideosAreRemovedUnlessTheyAreStillRunning() {
        List<Job> expired = List.of(job(1, JobStatus.COMPLETED), job(2, JobStatus.PROCESSING), job(3, JobStatus.FAILED));
        when(jobs.findTop200ByExpiresAtBeforeOrderByIdAsc(any(Instant.class))).thenReturn(expired);
        service.deleteExpiredApiJobs();
        verify(jobs).deleteById(1);
        verify(jobs, never()).deleteById(2);
        verify(jobs).deleteById(3);
    }
}
