package com.incidentradar.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.common.user.Role;
import org.junit.jupiter.api.Test;

/** Without an API key the assistant is off; everything else keeps working. */
class AnalysisDisabledTest extends IntegrationTest {

    @Test
    void reportsTheAssistantAsUnavailable() throws Exception {
        String developer = login(createUser(Role.DEVELOPER));

        mvc.perform(get("/api/ai/status").header(AUTHORIZATION, developer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        mvc.perform(post("/api/incidents/1/analysis").header(AUTHORIZATION, developer))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("The AI assistant is not configured (set ANTHROPIC_API_KEY)"));
    }
}
