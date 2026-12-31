package com.jianofreo.job.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Everything in application.properties that starts with "app.".
 *
 * @param mediaGrpcTarget       host and gRPC port of media-service, e.g. media-service:9082
 * @param storageRoot           the shared volume root; chunk outputs go to {storageRoot}/jobs/{jobId}/
 * @param chunkSeconds          how much video one engine run covers. Smaller = more parallelism, more overhead.
 * @param bffEventsUrl          where job changes are pushed so the BFF can show them live
 * @param internalKey           shared secret sent with those pushes (the BFF rejects requests without it)
 * @param engineGrpcTarget      host and gRPC port of the engine, e.g. engine:9000
 * @param engineKey             shared secret sent to the engine (its ENGINE_KEY)
 * @param engineThreads         how many chunks the engine gets at the same time
 * @param progressIntervalMs    minimum time between two progress reports for one chunk
 * @param chunkTimeoutMinutes   a chunk running longer than this is stopped and counts as failed
 *
 * Per-plan usage limits ("app.plans.*") are in {@link PlanProperties}.
 */
@ConfigurationProperties(prefix = "app")
public record AppProperties(String mediaGrpcTarget, String storageRoot, double chunkSeconds,
                            String bffEventsUrl, String internalKey,
                            String engineGrpcTarget, String engineKey, int engineThreads,
                            long progressIntervalMs, long chunkTimeoutMinutes) {
}
