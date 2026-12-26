package com.jianofreo.job.dto.auth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ApiKeyLogin(@NotBlank @Size(max = 200) String key) {
}
