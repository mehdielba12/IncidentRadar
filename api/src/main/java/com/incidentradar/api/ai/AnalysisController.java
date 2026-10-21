package com.incidentradar.api.ai;

import com.incidentradar.api.ai.IncidentAnalysisService.AnalysisRecord;
import com.incidentradar.api.auth.AuthenticatedUser;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class AnalysisController {

    private final IncidentAnalysisService analyses;

    public AnalysisController(IncidentAnalysisService analyses) {
        this.analyses = analyses;
    }

    /** Whether the assistant is configured, so the UI can hide the button rather than fail. */
    @GetMapping("/api/ai/status")
    public Map<String, Object> status() {
        return analyses.status();
    }

    /**
     * Produces an analysis and stores it in the incident history (type AI_ANALYSIS). Developers and
     * administrators only: each call is billed by the AI provider.
     */
    @PostMapping("/api/incidents/{id}/analysis")
    @PreAuthorize("hasAnyRole('DEVELOPER', 'ADMIN')")
    public AnalysisRecord analyze(@PathVariable long id, @AuthenticationPrincipal AuthenticatedUser user) {
        return analyses.analyze(user.organizationId(), id, user.id());
    }
}
