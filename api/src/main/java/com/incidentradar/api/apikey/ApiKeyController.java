package com.incidentradar.api.apikey;

import com.incidentradar.api.apikey.ApiKeyService.ApiKey;
import com.incidentradar.api.apikey.ApiKeyService.Created;
import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The organization's API keys, managed by its administrators (never with a key: keys have no admin rights). */
@RestController
@RequestMapping("/api/api-keys")
@PreAuthorize("hasRole('ADMIN')")
public class ApiKeyController {

    /** @param expiresInDays null for a key that does not expire */
    public record CreateRequest(
            @NotBlank @Size(max = 100) String name,
            @NotNull @Pattern(regexp = "READ|WRITE") String scope,
            @Min(1) @Max(730) Integer expiresInDays) {}

    private final ApiKeyService keys;

    public ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    @GetMapping
    public List<ApiKey> list(@AuthenticationPrincipal AuthenticatedUser admin) {
        return keys.list(admin.organizationId());
    }

    /** The full key is in this response only. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Created create(@Valid @RequestBody CreateRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return keys.create(admin, request.name(), request.scope(), request.expiresInDays());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        keys.revoke(admin.organizationId(), id);
    }
}
