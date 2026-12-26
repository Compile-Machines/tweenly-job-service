package com.jianofreo.job.controller;

import com.jianofreo.job.dto.auth.ApiCaller;
import com.jianofreo.job.dto.auth.ApiKeyLogin;
import com.jianofreo.job.dto.auth.ApiKeyRequest;
import com.jianofreo.job.dto.auth.ApiKeyResponse;
import com.jianofreo.job.service.ApiKeyService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Internal API, called by the BFF only. The BFF checks who is logged in. */
@RestController
@RequestMapping("api-keys")
@RequiredArgsConstructor
public class ApiKeyController {

    private final ApiKeyService apiKeyService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ApiKeyResponse create(@Valid @RequestBody ApiKeyRequest request) {
        return apiKeyService.create(request);
    }

    @GetMapping
    public List<ApiKeyResponse> list(@RequestParam Integer userId) {
        return apiKeyService.list(userId);
    }

    @DeleteMapping("{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Integer id, @RequestParam Integer userId) {
        apiKeyService.delete(userId, id);
    }

    @PostMapping("authenticate")
    public ApiCaller authenticate(@Valid @RequestBody ApiKeyLogin request) {
        return apiKeyService.authenticate(request.key());
    }
}
