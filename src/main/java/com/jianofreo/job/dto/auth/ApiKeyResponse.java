package com.jianofreo.job.dto.auth;

import java.time.Instant;

/** @param key the whole key, only in the answer to creating it. Null everywhere else. */
public record ApiKeyResponse(Integer id, String name, String prefix, Instant createdAt, Instant lastUsedAt, String key) {
}
