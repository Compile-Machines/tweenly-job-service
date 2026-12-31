package com.jianofreo.job.dto.admin;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record SwitchesRequest(@NotNull Boolean videosOn, @NotNull Boolean signupsOn, @NotNull Boolean paymentsOn,
                              @Size(max = 300) String message,
                              /* Null = leave as it is */
                              Boolean apiOn, @Min(0) @Max(86_400) Integer apiDailySeconds,
                              @Min(0) @Max(604_800) Integer freeDailySeconds,
                              @Min(0) @Max(10_000) Integer storageLimitGb) {

    public SwitchesRequest(Boolean videosOn, Boolean signupsOn, Boolean paymentsOn, String message) {
        this(videosOn, signupsOn, paymentsOn, message, null, null, null, null);
    }
}
