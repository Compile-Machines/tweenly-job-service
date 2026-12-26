package com.jianofreo.job.dto.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ApiKeyRequest(@NotNull Integer userId, @NotBlank @Size(max = 60) String name) {
}
