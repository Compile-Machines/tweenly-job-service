package com.jianofreo.job.service;

import com.jianofreo.job.dto.auth.ApiCaller;
import com.jianofreo.job.dto.auth.ApiKeyRequest;
import com.jianofreo.job.dto.auth.ApiKeyResponse;
import com.jianofreo.job.entity.ApiKey;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.job.repository.ApiKeyRepository;
import com.jianofreo.job.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** Keys for the developer API. Making one needs Pro; what a key may do is checked on every video (QuotaService). */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiKeyService {

    static final int MAX_KEYS = 5;
    private static final String PREFIX = "tw_";
    private static final Duration LAST_USED_STEP = Duration.ofMinutes(1);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ApiKeyRepository keyRepository;
    private final UserRepository userRepository;
    private final AuthService authService;

    public ApiKeyResponse create(ApiKeyRequest request) {
        boolean pro = userRepository.findById(request.userId()).map(QuotaService::isPro).orElse(false);
        if (!pro) {
            throw new ApiException(HttpStatus.FORBIDDEN, QuotaService.PRO_REQUIRED, "API keys are part of Pro.");
        }
        if (keyRepository.findByUserIdOrderByIdDesc(request.userId()).size() >= MAX_KEYS) {
            throw new ApiException(HttpStatus.CONFLICT, "You can have " + MAX_KEYS + " keys. Delete one you don't use first.");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String key = PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        ApiKey saved = keyRepository.save(new ApiKey(null, request.userId(), request.name().trim(), hash(key),
                key.substring(0, 9), Instant.now(), null));
        log.info("api_key_created id={} user={}", saved.getId(), saved.getUserId());
        return toResponse(saved, key);
    }

    public List<ApiKeyResponse> list(Integer userId) {
        return keyRepository.findByUserIdOrderByIdDesc(userId).stream().map(key -> toResponse(key, null)).toList();
    }

    public void delete(Integer userId, Integer id) {
        if (keyRepository.deleteByIdAndUserId(id, userId) == 0) {
            throw ApiException.notFound("This key does not exist");
        }
        log.info("api_key_deleted id={} user={}", id, userId);
    }

    public ApiCaller authenticate(String key) {
        ApiKey found = keyRepository.findByKeyHash(hash(key))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "invalid_key", "This API key is not valid"));
        Instant now = Instant.now();
        if (found.getLastUsedAt() == null || found.getLastUsedAt().isBefore(now.minus(LAST_USED_STEP))) {
            keyRepository.used(found.getId(), now);
        }
        return new ApiCaller(found.getId(), authService.get(found.getUserId()));
    }

    private static ApiKeyResponse toResponse(ApiKey key, String secret) {
        return new ApiKeyResponse(key.getId(), key.getName(), key.getPrefix(), key.getCreatedAt(), key.getLastUsedAt(), secret);
    }

    static String hash(String key) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e); // every Java has SHA-256
        }
    }
}
