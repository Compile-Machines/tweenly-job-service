package com.jianofreo.job.service;

import com.jianofreo.job.config.PlanProperties;
import com.jianofreo.job.config.PlanProperties.Plan;
import com.jianofreo.job.config.PlanProperties.PlanLimits;
import com.jianofreo.job.dto.admin.ControlsResponse;
import com.jianofreo.job.dto.admin.ControlsResponse.PlanRule;
import com.jianofreo.job.dto.admin.PlanRuleRequest;
import com.jianofreo.job.dto.admin.SwitchesRequest;
import com.jianofreo.job.entity.AdminAction;
import com.jianofreo.job.entity.PlanSettings;
import com.jianofreo.job.entity.SiteSettings;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.job.repository.AdminActionRepository;
import com.jianofreo.job.repository.PlanSettingsRepository;
import com.jianofreo.job.repository.SiteSettingsRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The switches and plan limits the admin sets on /admin. Read from the database every time, so a change works
 * for the very next video. Whatever was never changed follows application.properties.
 */
@Service
@RequiredArgsConstructor
public class SettingsService {

    private static final SiteSettings ALL_ON = new SiteSettings(SiteSettings.ID, true, true, true, null);

    /** Low on purpose: programs can use up a limit every day, people rarely do. */
    static final int DEFAULT_API_DAILY_SECONDS = 300;
    static final int DEFAULT_FREE_DAILY_SECONDS = 3600;

    private final SiteSettingsRepository siteRepository;
    private final PlanSettingsRepository planRepository;
    private final AdminActionRepository actionRepository;
    private final PlanProperties defaults;

    /** 0 (never remove anything) unless the server says otherwise. */
    @Value("${app.storage-limit-gb:0}")
    private int defaultStorageLimitGb;

    public ControlsResponse current() {
        SiteSettings site = siteRepository.findById(SiteSettings.ID).orElse(ALL_ON);
        Map<String, PlanSettings> saved = planRepository.findAll().stream()
                .collect(Collectors.toMap(PlanSettings::getPlan, Function.identity()));
        Map<String, PlanRule> plans = new LinkedHashMap<>();
        for (Plan plan : Plan.values()) {
            PlanSettings row = saved.get(plan.key());
            plans.put(plan.key(), row == null ? new PlanRule(true, defaults.forPlan(plan))
                    : new PlanRule(row.isEnabled(), new PlanLimits(row.getDailySeconds(), row.getMaxClipSeconds(),
                            row.getMaxFactor(), row.getMaxActive())));
        }
        return new ControlsResponse(site.isVideosOn(), site.isSignupsOn(), site.isPaymentsOn(), site.getMessage(), plans,
                !Boolean.FALSE.equals(site.getApiOn()),
                site.getApiDailySeconds() == null ? DEFAULT_API_DAILY_SECONDS : site.getApiDailySeconds(),
                site.getFreeDailySeconds() == null ? DEFAULT_FREE_DAILY_SECONDS : site.getFreeDailySeconds(),
                site.getStorageLimitGb() == null ? defaultStorageLimitGb : site.getStorageLimitGb());
    }

    @Transactional
    public ControlsResponse saveSwitches(SwitchesRequest request) {
        ControlsResponse before = current();
        String message = request.message() == null || request.message().isBlank() ? null : request.message().trim();
        boolean apiOn = request.apiOn() == null ? before.apiOn() : request.apiOn();
        int apiDailySeconds = request.apiDailySeconds() == null ? before.apiDailySeconds() : request.apiDailySeconds();
        int freeDailySeconds = request.freeDailySeconds() == null ? before.freeDailySeconds() : request.freeDailySeconds();
        int storageLimitGb = request.storageLimitGb() == null ? before.storageLimitGb() : request.storageLimitGb();
        siteRepository.save(new SiteSettings(SiteSettings.ID, request.videosOn(), request.signupsOn(), request.paymentsOn(), message,
                apiOn, apiDailySeconds, freeDailySeconds, storageLimitGb));

        List<String> changes = new ArrayList<>();
        addSwitch(changes, "new videos", before.videosOn(), request.videosOn());
        addSwitch(changes, "sign-ups", before.signupsOn(), request.signupsOn());
        addSwitch(changes, "Pro payments", before.paymentsOn(), request.paymentsOn());
        addSwitch(changes, "the developer API", before.apiOn(), apiOn);
        addNumber(changes, "API seconds a day", before.apiDailySeconds(), apiDailySeconds);
        addNumber(changes, "Seconds a day for all guests and free accounts", before.freeDailySeconds(), freeDailySeconds);
        addNumber(changes, "Storage limit in GB", before.storageLimitGb(), storageLimitGb);
        if (!Objects.equals(before.message(), message)) {
            changes.add(message == null ? "Removed the message" : "Changed the message to \"" + message + "\"");
        }
        log(changes);
        return current();
    }

    @Transactional
    public ControlsResponse savePlan(String key, PlanRuleRequest request) {
        PlanRule before = current().plans().get(key);
        if (before == null) {
            throw ApiException.notFound("There is no plan called " + key);
        }
        planRepository.save(new PlanSettings(key, request.enabled(), request.dailySeconds(), request.maxClipSeconds(),
                request.maxFactor(), request.maxActive()));

        String name = Character.toUpperCase(key.charAt(0)) + key.substring(1);
        PlanLimits old = before.limits();
        List<String> changes = new ArrayList<>();
        addSwitch(changes, name, before.enabled(), request.enabled());
        addNumber(changes, name + " seconds a day", old.dailySeconds(), request.dailySeconds());
        addNumber(changes, name + " longest clip", old.maxClipSeconds(), request.maxClipSeconds());
        addNumber(changes, name + " highest factor", old.maxFactor(), request.maxFactor());
        addNumber(changes, name + " videos at once", old.maxActive(), request.maxActive());
        log(changes);
        return current();
    }

    private void log(List<String> changes) {
        if (!changes.isEmpty()) {
            actionRepository.save(AdminAction.of(String.join(". ", changes)));
        }
    }

    private static void addSwitch(List<String> changes, String what, boolean before, boolean after) {
        if (before != after) changes.add("Turned " + (after ? "on " : "off ") + what);
    }

    private static void addNumber(List<String> changes, String what, int before, int after) {
        if (before != after) changes.add(what + " from " + before + " to " + after);
    }
}
