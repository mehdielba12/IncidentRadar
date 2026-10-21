package com.incidentradar.api.rule;

import com.incidentradar.api.auth.AuthenticatedUser;
import com.incidentradar.api.rule.CustomRuleService.CustomRuleRequest;
import com.incidentradar.api.rule.RuleController.RuleResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The organization's own rules: created, changed and deleted by its administrators. */
@RestController
@RequestMapping("/api/rules/custom")
@PreAuthorize("hasRole('ADMIN')")
public class CustomRuleController {

    private final CustomRuleService rules;

    public CustomRuleController(CustomRuleService rules) {
        this.rules = rules;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RuleResponse create(
            @Valid @RequestBody CustomRuleRequest request, @AuthenticationPrincipal AuthenticatedUser admin) {
        return rules.create(admin.organizationId(), request);
    }

    /** The kind of a rule does not change: delete it and create another. */
    @PutMapping("/{id}")
    public RuleResponse update(
            @PathVariable long id,
            @Valid @RequestBody CustomRuleRequest request,
            @AuthenticationPrincipal AuthenticatedUser admin) {
        return rules.update(admin.organizationId(), id, request);
    }

    /** Deletes the rule, or archives it (disabled, hidden) when incidents refer to it. */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser admin) {
        rules.delete(admin.organizationId(), id);
    }
}
