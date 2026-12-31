package com.jianofreo.job.dto.admin;

import java.time.Instant;
import java.util.List;

/**
 * What is happening right now.
 *
 * @param top  who used the most in the last 24 hours
 * @param disk the shared video storage, or null when it can't be read
 * @param freeUsedSeconds   what all guests and free accounts together used in the last 24 hours
 * @param storageLimitBytes 0 = no limit
 */
public record MonitorResponse(List<AdminJobResponse> running, List<Usage> top, Disk disk, List<LogEntry> log,
                              long freeUsedSeconds, long freeLimitSeconds, long storedBytes, long storageLimitBytes) {

    /** @param email null for the guests of one address, who are counted together under guestKey */
    public record Usage(Integer userId, String email, String guestKey, String plan, long usedSeconds, long limitSeconds,
                        long videos, boolean banned) {
    }

    public record Disk(long freeBytes, long totalBytes) {
    }

    public record LogEntry(Integer id, String text, Instant createdAt) {
    }
}
