package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.api.auth.JwtService;
import com.incidentradar.api.sso.SsoAccountService;
import com.incidentradar.api.sso.SsoAccountService.Identity;
import com.incidentradar.api.sso.SsoAccountService.Refusal;
import com.incidentradar.common.organization.OrganizationRepository;
import com.incidentradar.common.user.Role;
import com.incidentradar.common.user.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;

/** Which account an SSO sign-in opens, and who may claim an email domain. */
class SsoAccountTest extends IntegrationTest {

    @Autowired
    private SsoAccountService sso;

    @Autowired
    private JwtService jwt;

    @Autowired
    private OrganizationRepository organizations;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private NamedParameterJdbcTemplate namedJdbc;

    private static Identity google(String subject, String email, boolean verified) {
        return new Identity("google", subject, email, verified, "Alice Martin");
    }

    private String session(User user) {
        return "Bearer " + jwt.issue(user).accessToken();
    }

    @Test
    void aNewPersonCreatesAnOrganizationAndSignsInAgainWithTheSameIdentity() {
        var user = sso.signIn(google("sub-1", "Alice@Acme-Corp.test", true));

        assertThat(user.getRole()).isEqualTo(Role.ADMIN);
        assertThat(user.getEmail()).isEqualTo("alice@acme-corp.test");
        assertThat(user.getOrganizationId()).isNotEqualTo(1L);
        assertThat(organizations
                        .findById(user.getOrganizationId())
                        .orElseThrow()
                        .getName())
                .isEqualTo("Équipe acme-corp.test");
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM alert_rules WHERE organization_id = ?",
                        Long.class,
                        user.getOrganizationId()))
                .isEqualTo(6);

        // Later sign-ins go by the provider's subject, even if the email changed there.
        assertThat(sso.signIn(google("sub-1", "alice.martin@elsewhere.test", true))
                        .getId())
                .isEqualTo(user.getId());
    }

    @Test
    void anUnverifiedEmailIsRefused() {
        assertThatThrownBy(() -> sso.signIn(google("sub-2", "bob@acme-corp.test", false)))
                .isInstanceOfSatisfying(
                        SsoAccountService.RefusedException.class,
                        e -> assertThat(e.refusal()).isEqualTo(Refusal.EMAIL_NOT_VERIFIED));
    }

    @Test
    void anExistingAccountIsLinkedAndItsPasswordStopsWorking() throws Exception {
        var existing = createUser(Role.DEVELOPER, "carol@acme-corp.test", true);
        String oldSession = login(existing);

        var user = sso.signIn(google("sub-3", "carol@acme-corp.test", true));

        assertThat(user.getId()).isEqualTo(existing.getId());
        assertThat(user.getOrganizationId()).isEqualTo(1L);
        mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials("carol@acme-corp.test", PASSWORD)))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").header(AUTHORIZATION, oldSession)).andExpect(status().isUnauthorized());
    }

    @Test
    void aDisabledAccountCannotSignIn() {
        createUser(Role.VIEWER, "dave@acme-corp.test", false);
        assertThatThrownBy(() -> sso.signIn(google("sub-4", "dave@acme-corp.test", true)))
                .isInstanceOfSatisfying(
                        SsoAccountService.RefusedException.class,
                        e -> assertThat(e.refusal()).isEqualTo(Refusal.ACCOUNT_DISABLED));
    }

    @Test
    void peopleOfAClaimedDomainJoinItsOrganizationAsReaders() throws Exception {
        var founder = sso.signIn(google("sub-5", "erin@acme-corp.test", true));
        mvc.perform(put("/api/organization/sso-domain")
                        .header(AUTHORIZATION, session(founder))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"domain\": \"Acme-Corp.test\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ssoDomain").value("acme-corp.test"));

        var colleague = sso.signIn(google("sub-6", "frank@acme-corp.test", true));

        assertThat(colleague.getOrganizationId()).isEqualTo(founder.getOrganizationId());
        assertThat(colleague.getRole()).isEqualTo(Role.VIEWER);
    }

    @Test
    void aDomainCanOnlyBeClaimedByAnAdminWhoProvedItWithSso() throws Exception {
        // A password account: its email was never verified by anyone.
        String admin = login(createUser(Role.ADMIN, "grace@acme-corp.test", true));
        claim(admin, "acme-corp.test").andExpect(status().isForbidden());

        var founder = sso.signIn(google("sub-7", "heidi@acme-corp.test", true));
        claim(session(founder), "other-corp.test").andExpect(status().isForbidden());
        claim(session(founder), "gmail.com").andExpect(status().isBadRequest());
        claim(session(founder), "not a domain").andExpect(status().isBadRequest());
        claim(session(founder), "acme-corp.test").andExpect(status().isOk());

        // Another organization's SSO admin of the same domain cannot take it over.
        var rival = new SsoAccountService(users, organizations, passwordEncoder, namedJdbc, true);
        jdbc.update("UPDATE organizations SET sso_domain = NULL WHERE id = ?", founder.getOrganizationId());
        var other = rival.signIn(google("sub-8", "ivan@acme-corp.test", true));
        jdbc.update("UPDATE organizations SET sso_domain = 'acme-corp.test' WHERE id = ?", founder.getOrganizationId());
        claim(session(other), "acme-corp.test").andExpect(status().isConflict());
    }

    @Test
    void withoutSignUpAnUnknownPersonIsRefused() {
        var closed = new SsoAccountService(users, organizations, passwordEncoder, namedJdbc, false);
        assertThatThrownBy(() -> closed.signIn(google("sub-9", "judy@acme-corp.test", true)))
                .isInstanceOfSatisfying(
                        SsoAccountService.RefusedException.class,
                        e -> assertThat(e.refusal()).isEqualTo(Refusal.NO_ACCOUNT));
    }

    private ResultActions claim(String token, String domain) throws Exception {
        return mvc.perform(put("/api/organization/sso-domain")
                .header(AUTHORIZATION, token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"domain\": \"%s\"}".formatted(domain)));
    }
}
