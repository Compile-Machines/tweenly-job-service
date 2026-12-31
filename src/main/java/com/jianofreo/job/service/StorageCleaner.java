package com.jianofreo.job.service;

import com.jianofreo.job.client.MediaClient;
import com.jianofreo.job.entity.AdminAction;
import com.jianofreo.job.entity.Job;
import com.jianofreo.job.repository.AdminActionRepository;
import com.jianofreo.job.repository.JobRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Videos are kept for as long as there is room. Only above the storage limit are the oldest files removed, just enough:
 * first uploaded originals, then the results of guests, free accounts and Pro. The videos stay in the history.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StorageCleaner {

    /** Everybody gets at least this long to download a video. */
    static final Duration SAFE = Duration.ofHours(24);

    private final JobRepository jobRepository;
    private final MediaClient mediaClient;
    private final SettingsService settings;
    private final AdminActionRepository actionRepository;

    @Scheduled(fixedDelay = 10, initialDelay = 2, timeUnit = TimeUnit.MINUTES)
    public void makeRoom() {
        long limit = settings.current().storageLimitBytes();
        if (limit == 0) return;
        long tooMuch = jobRepository.storedBytes() - limit;
        if (tooMuch <= 0) return;

        Instant before = Instant.now().minus(SAFE);
        int removed = 0;
        for (boolean source : new boolean[]{true, false}) {
            while (tooMuch > 0) {
                List<Job> jobs = source ? jobRepository.oldestSources(before) : jobRepository.oldestOutputs(before);
                if (jobs.isEmpty()) break;
                for (Job job : jobs) {
                    if (tooMuch <= 0) break;
                    if (!mediaClient.deleteMediaQuietly(source ? job.getSourceMediaId() : job.getOutputMediaId())) {
                        note(removed);
                        return; // media-service is busy or restarting: next time
                    }
                    if (source) jobRepository.sourceRemoved(job.getId(), Instant.now());
                    else jobRepository.outputRemoved(job.getId(), Instant.now());
                    tooMuch -= Objects.requireNonNullElse(source ? job.getSourceSizeBytes() : job.getOutputSizeBytes(), 0L);
                    removed++;
                }
            }
        }
        note(removed);
        if (tooMuch > 0) log.warn("storage_full bytes_over={} (everything left is newer than a day or still running)", tooMuch);
    }

    private void note(int removed) {
        if (removed == 0) return;
        log.info("storage_cleaned files={}", removed);
        actionRepository.save(AdminAction.of("Storage almost full: removed the " + removed + " oldest video files"));
    }
}
