package com.jianofreo.job.dto.admin;

import com.jianofreo.job.config.PlanProperties.Plan;
import com.jianofreo.job.config.PlanProperties.PlanLimits;

import java.util.Map;

/**
 * The switches and limits in force right now.
 *
 * @param message what people read when something is off, or null for the standard text
 * @param plans   by plan key: guest, free, pro
 * @param apiOn   the developer API, for Pro accounts only
 * @param apiDailySeconds how much of a Pro account's daily limit can be used through the API
 * @param freeDailySeconds video time a day for all guests and free accounts together
 * @param storageLimitGb   above this the oldest video files are removed, 0 = never
 */
public record ControlsResponse(boolean videosOn, boolean signupsOn, boolean paymentsOn, String message,
                               Map<String, PlanRule> plans, boolean apiOn, int apiDailySeconds,
                               int freeDailySeconds, int storageLimitGb) {

    public record PlanRule(boolean enabled, PlanLimits limits) {
    }

    public long storageLimitBytes() {
        return storageLimitGb * 1_000_000_000L;
    }

    public PlanLimits limits(Plan plan) {
        return plans.get(plan.key()).limits();
    }

    public boolean accepts(Plan plan) {
        return videosOn && plans.get(plan.key()).enabled();
    }

    /** Nobody should pay for a plan they can't use: off when Pro or all new videos are switched off. */
    public boolean canBuyPro() {
        return paymentsOn && accepts(Plan.PRO);
    }

    /** The admin's own words when there are any. */
    public String say(String standard) {
        return message == null ? standard : message;
    }
}
