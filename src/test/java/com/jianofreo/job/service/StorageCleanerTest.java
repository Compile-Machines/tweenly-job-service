package com.jianofreo.job.service;

import com.jianofreo.job.client.MediaClient;
import com.jianofreo.job.entity.Job;
import com.jianofreo.job.entity.SiteSettings;
import com.jianofreo.job.repository.AdminActionRepository;
import com.jianofreo.job.repository.JobRepository;
import com.jianofreo.job.repository.PlanSettingsRepository;
import com.jianofreo.job.repository.SiteSettingsRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StorageCleanerTest {

    private static final long GB = 1_000_000_000L;

    private final JobRepository jobs = mock(JobRepository.class);
    private final MediaClient media = mock(MediaClient.class);
    private final SiteSettingsRepository site = mock(SiteSettingsRepository.class);
    private final AdminActionRepository actions = mock(AdminActionRepository.class);
    private final StorageCleaner cleaner = new StorageCleaner(jobs, media,
            new SettingsService(site, mock(PlanSettingsRepository.class), actions, QuotaServiceTest.PLANS), actions);

    @BeforeEach
    void limitOf9Gb() {
        limit(9);
        when(media.deleteMediaQuietly(anyInt())).thenReturn(true);
        when(jobs.oldestSources(any())).thenReturn(List.of(job(1), job(2)), List.of());
        when(jobs.oldestOutputs(any())).thenReturn(List.of(job(1), job(2)), List.of());
    }

    private void limit(int gb) {
        when(site.findById(1)).thenReturn(Optional.of(new SiteSettings(1, true, true, true, null, true, 300, 3600, gb)));
    }

    /** Its original is media 10x and its result 20x, 1 GB each. */
    private static Job job(int id) {
        Job job = new Job();
        job.setId(id);
        job.setSourceMediaId(100 + id);
        job.setOutputMediaId(200 + id);
        job.setSourceSizeBytes(GB);
        job.setOutputSizeBytes(GB);
        return job;
    }

    @Test
    void nothingIsRemovedWhileThereIsRoomOrWithoutALimit() {
        when(jobs.storedBytes()).thenReturn(9 * GB);
        cleaner.makeRoom();
        limit(0);
        when(jobs.storedBytes()).thenReturn(900 * GB);
        cleaner.makeRoom();
        verifyNoInteractions(media);
    }

    @Test
    void removesOriginalsFirstAndOnlyAsMuchAsNeeded() {
        when(jobs.storedBytes()).thenReturn(9 * GB + 1);
        cleaner.makeRoom();
        verify(media).deleteMediaQuietly(101);
        verify(jobs).sourceRemoved(eq(1), any());
        verifyNoMoreInteractions(media);
        verify(actions).save(any());
    }

    @Test
    void thenResultsInTheOrderOfTheDatabase() {
        when(jobs.storedBytes()).thenReturn(12 * GB);
        cleaner.makeRoom();
        var order = inOrder(media);
        for (int id : new int[]{101, 102, 201}) order.verify(media).deleteMediaQuietly(id);
        verify(jobs).outputRemoved(eq(1), any());
        verify(jobs, never()).outputRemoved(eq(2), any());
    }

    @Test
    void stopsWhenAFileCanNotBeDeletedAndForgetsNothing() {
        when(jobs.storedBytes()).thenReturn(12 * GB);
        when(media.deleteMediaQuietly(101)).thenReturn(false);
        cleaner.makeRoom();
        verify(jobs, never()).sourceRemoved(any(), any());
        verify(media, times(1)).deleteMediaQuietly(any());
    }

    @Test
    void endsWhenEverythingLeftIsTooNew() {
        when(jobs.storedBytes()).thenReturn(50 * GB);
        cleaner.makeRoom();
        verify(media, times(4)).deleteMediaQuietly(anyInt());
    }
}
