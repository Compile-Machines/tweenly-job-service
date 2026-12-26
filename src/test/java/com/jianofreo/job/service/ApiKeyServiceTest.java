package com.jianofreo.job.service;

import com.jianofreo.job.dto.auth.ApiKeyRequest;
import com.jianofreo.job.dto.auth.ApiKeyResponse;
import com.jianofreo.job.entity.ApiKey;
import com.jianofreo.job.entity.User;
import com.jianofreo.job.exception.ApiException;
import com.jianofreo.job.repository.ApiKeyRepository;
import com.jianofreo.job.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class ApiKeyServiceTest {

    private final ApiKeyRepository keys = mock(ApiKeyRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ApiKeyService service = new ApiKeyService(keys, users,
            new AuthService(users, mock(PasswordEncoder.class), mock(SettingsService.class)));

    private void account(Instant proUntil) {
        User user = new User(4, "dev@b.co", "hash", null, Instant.now());
        user.setProUntil(proUntil);
        when(users.findById(4)).thenReturn(Optional.of(user));
    }

    @Test
    void onlyAHashOfTheKeyIsStored() {
        account(Instant.now().plusSeconds(3600));
        when(keys.save(any())).thenAnswer(call -> call.getArgument(0));
        ApiKeyResponse created = service.create(new ApiKeyRequest(4, " My app "));
        assertThat(created.key()).matches("tw_[A-Za-z0-9_-]{43}").startsWith(created.prefix());
        ArgumentCaptor<ApiKey> saved = ArgumentCaptor.forClass(ApiKey.class);
        verify(keys).save(saved.capture());
        assertThat(saved.getValue().getName()).isEqualTo("My app");
        assertThat(saved.getValue().toString()).doesNotContain(created.key());

        when(keys.findByKeyHash(ApiKeyService.hash(created.key()))).thenReturn(Optional.of(saved.getValue()));
        assertThat(service.authenticate(created.key()).user().getEmail()).isEqualTo("dev@b.co");
        when(keys.findByUserIdOrderByIdDesc(4)).thenReturn(List.of(saved.getValue()));
        assertThat(service.list(4)).allSatisfy(key -> assertThat(key.key()).isNull());
    }

    @Test
    void makingAKeyNeedsPro() {
        account(Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> service.create(new ApiKeyRequest(4, "app"))).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getCode()).isEqualTo(QuotaService.PRO_REQUIRED));
        verify(keys, never()).save(any());
    }

    @Test
    void fiveKeysAtMost() {
        account(Instant.now().plusSeconds(3600));
        when(keys.findByUserIdOrderByIdDesc(4)).thenReturn(Collections.nCopies(5, new ApiKey()));
        assertThatThrownBy(() -> service.create(new ApiKeyRequest(4, "app"))).hasMessageContaining("5 keys");
    }

    @Test
    void anUnknownKeyIsRefusedAndNobodyDeletesSomeoneElsesKey() {
        assertThatThrownBy(() -> service.authenticate("tw_wrong")).isInstanceOfSatisfying(ApiException.class,
                e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED));
        when(keys.deleteByIdAndUserId(9, 5)).thenReturn(0);
        assertThatThrownBy(() -> service.delete(5, 9)).isInstanceOf(ApiException.class);
    }

    @Test
    void lastUsedIsWrittenOncePerMinute() {
        account(null);
        ApiKey key = new ApiKey(1, 4, "app", ApiKeyService.hash("k"), "tw_", Instant.now(), Instant.now().minusSeconds(10));
        when(keys.findByKeyHash(ApiKeyService.hash("k"))).thenReturn(Optional.of(key));
        service.authenticate("k");
        verify(keys, never()).used(any(), any());
        key.setLastUsedAt(Instant.now().minusSeconds(120));
        service.authenticate("k");
        verify(keys).used(eq(1), any());
    }
}
