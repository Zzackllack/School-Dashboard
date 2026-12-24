package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.schooldashboard.display.service.AdminAuditLogService;
import com.schooldashboard.integration.IntegrationSources.DsbCredentials;
import com.schooldashboard.model.ParsedPlanDocument;
import com.schooldashboard.model.SubstitutionEntry;
import com.schooldashboard.model.SubstitutionPlan;
import com.schooldashboard.security.auth.dto.AdminLoginRequest;
import com.schooldashboard.security.entity.AppUserEntity;
import com.schooldashboard.security.repository.AppRoleRepository;
import com.schooldashboard.security.repository.AppUserRepository;
import com.schooldashboard.service.CalendarService;
import com.schooldashboard.service.DsbClient;
import com.schooldashboard.service.SubstitutionPlanParserService;
import com.schooldashboard.util.DSBMobile;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@SpringBootTest(properties = {"integrations.initial-delay-ms=3600000", "dsb.username=fixture-environment",
		"dsb.password=fixture-environment-password", "calendar.ics-url=\"http://locally-configured.test/feed\""})
@AutoConfigureMockMvc
class AdminIntegrationFlowTest {

	private static final String SETTINGS = "/api/admin/integrations";
	private static final String DSB = SETTINGS + "/dsb";
	private static final String CALENDAR = SETTINGS + "/calendar";
	private static final String ICS = "BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Test//EN\r\nEND:VCALENDAR\r\n";
	private static final String OPERATOR_PASSWORD = "fixture-local-account-password";
	private static final String DSB_PASSWORD = "fixture-external-account-password";
	private static final DsbCredentials ENVIRONMENT = new DsbCredentials("fixture-environment",
			"fixture-environment-password");
	private static final DsbCredentials CANDIDATE = new DsbCredentials("fixture-managed", DSB_PASSWORD);

	@Autowired
	MockMvc web;
	@Autowired
	ObjectMapper json;
	@Autowired
	JdbcTemplate jdbc;
	@Autowired
	IntegrationStore store;
	@Autowired
	IntegrationRefreshService refreshes;
	@Autowired
	PublishedIntegrationData published;
	@Autowired
	AppUserRepository users;
	@Autowired
	AppRoleRepository roles;
	@Autowired
	PasswordEncoder passwords;
	@MockitoBean
	DsbClient dsb;
	@MockitoBean
	SubstitutionPlanParserService parser;
	@MockitoBean
	ManagedCalendarFeed managedCalendar;
	@MockitoSpyBean
	CalendarService calendar;
	@MockitoSpyBean
	AdminAuditLogService audit;

	@DynamicPropertySource
	static void settingsKey(DynamicPropertyRegistry registry) {
		registry.add("integrations.encryption-key", () -> IntegrationCipherTest.key((byte) 7));
	}

	@BeforeEach
	void resetState() {
		jdbc.update("""
				UPDATE integration_settings SET revision = 0, refresh_version = 0, secret_payload = NULL,
					last_success_at = NULL, last_attempt_at = NULL, last_issue = NULL
				""");
		jdbc.update(
				"DELETE FROM api_response_cache WHERE cache_key IN ('api/substitution/plans', 'api/calendar/events')");
		jdbc.update("DELETE FROM admin_audit_log WHERE target_type = 'integration'");
		createUserIfMissing("integration-operator", "ROLE_INTEGRATIONS_ADMIN");
		createUserIfMissing("integration-full-admin", "ROLE_ADMIN");
	}

	@Test
	void limitsDelegatedAccessAndRequiresCsrfBeforeContactingAnyProvider() throws Exception {
		web.perform(get(SETTINGS)).andExpect(status().isUnauthorized());
		MockHttpSession session = login("integration-operator");
		web.perform(get(SETTINGS).session(session)).andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.dsb.source").value("ENVIRONMENT"))
				.andExpect(jsonPath("$.calendar.source").value("ENVIRONMENT"));
		web.perform(get("/api/admin/displays").session(session)).andExpect(status().isForbidden());
		web.perform(get("/api/admin/surveys").session(session)).andExpect(status().isForbidden());
		web.perform(put(DSB).session(session).contentType(MediaType.APPLICATION_JSON).content("{}"))
				.andExpect(status().isForbidden());
		changeDsb(session, 0, " ").andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
		verifyNoInteractions(dsb);
		web.perform(get(SETTINGS).session(login("integration-full-admin"))).andExpect(status().isOk());
	}

	@Test
	void disablingAnOperatorRevokesTheirExistingSessionForSettings() throws Exception {
		MockHttpSession session = login("integration-operator");
		try {
			jdbc.update("UPDATE app_user SET enabled = FALSE WHERE username = 'integration-operator'");
			web.perform(get(SETTINGS).session(session)).andExpect(status().isForbidden());
		} finally {
			jdbc.update("UPDATE app_user SET enabled = TRUE WHERE username = 'integration-operator'");
		}
	}

	@Test
	void rejectsBadCandidatesAndRefreshFailuresWithoutLosingThePublishedPlan() throws Exception {
		MockHttpSession session = login("integration-operator");
		stubPlan(CANDIDATE, "managed");
		changeDsb(session, 0, DSB_PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.dsb.revision").value(1))
				.andExpect(jsonPath("$.dsb.source").value("MANAGED"))
				.andExpect(jsonPath("$.dsb.status").value("HEALTHY"))
				.andExpect(jsonPath("$.dsb.lastSuccessAt").isString());
		assertPublishedPlan("managed");

		String envelope = store.read(Integration.DSB).envelope();
		assertNotNull(envelope);
		assertFalse(envelope.contains(DSB_PASSWORD));
		assertFalse(envelope.contains(CANDIDATE.username()));
		assertEquals(1,
				audit.listRecent(20).stream().filter(log -> "INTEGRATION_UPDATED".equals(log.action())).count());
		String status = web.perform(get(SETTINGS).session(session)).andReturn().getResponse().getContentAsString();
		assertFalse(
				status.contains(DSB_PASSWORD) || status.contains(CANDIDATE.username()) || status.contains(envelope));

		when(dsb.fetchTimeTables(new DsbCredentials(CANDIDATE.username(), "fixture-rejected")))
				.thenThrow(new IntegrationFailure(IntegrationFailure.Code.DSB_AUTH_REJECTED));
		changeDsb(session, 1, "fixture-rejected").andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("DSB_AUTH_REJECTED"));
		changeDsb(session, 0, DSB_PASSWORD).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("REVISION_CONFLICT"));
		assertEquals(envelope, store.read(Integration.DSB).envelope());

		when(dsb.fetchTimeTables(CANDIDATE))
				.thenThrow(new IntegrationFailure(IntegrationFailure.Code.DSB_AUTH_REJECTED));
		web.perform(post(DSB + "/refresh").session(session).with(csrf())).andExpect(status().isUnprocessableContent());
		web.perform(get("/api/substitution/status")).andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.lastSuccessAt").isString())
				.andExpect(jsonPath("$.issue").doesNotExist());
		assertPublishedPlan("managed");

		stubPlan(ENVIRONMENT, "restored");
		web.perform(post(DSB + "/restore").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"revision\":1}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.dsb.source").value("ENVIRONMENT"))
				.andExpect(jsonPath("$.dsb.revision").value(2));
		assertPublishedPlan("restored");
	}

	@Test
	void preservesTheSnapshotWhenTheProviderReturnsAnUnusablePlan() throws Exception {
		MockHttpSession session = login("integration-operator");
		stubPlan(CANDIDATE, "previous-good");
		changeDsb(session, 0, DSB_PASSWORD).andExpect(status().isOk());
		DSBMobile.TimeTable unusable = new DSBMobile("", "").new TimeTable(UUID.randomUUID(), "heute", "", "",
				"https://dsb-fixture.test/unusable");
		when(dsb.fetchTimeTables(CANDIDATE)).thenReturn(List.of(unusable));
		when(parser.parsePlanDocumentFromUrl(eq(unusable.getDetail()), anyInt()))
				.thenReturn(new ParsedPlanDocument(new SubstitutionPlan(), "<html></html>"));

		web.perform(post(DSB + "/refresh").session(session).with(csrf())).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("INVALID_SOURCE_DATA"));
		assertPublishedPlan("previous-good");
	}

	@Test
	void releasesTheRealRefreshLockAfterADetailTimeoutAndAllowsAHealthyRefresh() throws Exception {
		String detail = "https://dsb-fixture.test/timeout-then-healthy";
		DSBMobile.TimeTable table = new DSBMobile("", "").new TimeTable(UUID.randomUUID(), "heute", "", "", detail);
		when(dsb.fetchTimeTables(ENVIRONMENT)).thenReturn(List.of(table));
		SubstitutionPlan healthyPlan = new SubstitutionPlan("02.01.2099", "healthy-after-timeout");
		SubstitutionEntry entry = new SubstitutionEntry();
		entry.setClasses("10a");
		entry.setPeriod("1");
		healthyPlan.addEntry(entry);
		when(parser.parsePlanDocumentFromUrl(eq(detail), anyInt()))
				.thenThrow(new RuntimeException("fixture detail timeout"))
				.thenReturn(new ParsedPlanDocument(healthyPlan, "<html></html>"));

		IntegrationFailure timeout = assertThrows(IntegrationFailure.class, () -> refreshes.refresh(Integration.DSB));

		assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, timeout.code());
		FutureTask<Void> retry = new FutureTask<>(() -> {
			refreshes.refresh(Integration.DSB);
			return null;
		});
		Thread retryThread = new Thread(retry, "dsb-refresh-lock-retry-test");
		retryThread.start();
		retry.get(3, TimeUnit.SECONDS);
		assertEquals(IntegrationRefreshService.Status.HEALTHY, refreshes.freshness(Integration.DSB).status());
		assertPublishedPlan("healthy-after-timeout");
	}

	@Test
	void rollsBackBothSettingsAndSnapshotIfAuditCannotCommit() throws Exception {
		MockHttpSession session = login("integration-operator");
		stubPlan(ENVIRONMENT, "original");
		web.perform(post(DSB + "/refresh").session(session).with(csrf())).andExpect(status().isOk());
		IntegrationStore.State original = store.read(Integration.DSB);
		stubPlan(CANDIDATE, "candidate");
		doThrow(new IllegalStateException("fixture audit failure")).when(audit)
				.logCurrentAdmin(eq("INTEGRATION_UPDATED"), eq("integration"), eq("DSB"), anyMap());

		changeDsb(session, 0, DSB_PASSWORD).andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("SETTINGS_UNAVAILABLE"));
		assertPublishedPlan("original");
		assertEquals(0, store.read(Integration.DSB).revision());
		assertEquals(original.lastSuccessAt(), store.read(Integration.DSB).lastSuccessAt());
	}

	@Test
	void validatesCalendarBeforeSwitchingAndRejectsAnInFlightOldRevision() throws Exception {
		MockHttpSession session = login("integration-operator");
		String url = "https://calendar-fixture.test/private.ics?token=fixture-only";
		IntegrationStore.State before = store.read(Integration.CALENDAR);
		when(managedCalendar.fetch(url)).thenReturn("<html>sign in</html>");
		changeCalendar(session, 0, url).andExpect(status().isUnprocessableContent())
				.andExpect(jsonPath("$.code").value("INVALID_SOURCE_DATA"));
		assertEquals(0, store.read(Integration.CALENDAR).revision());
		when(managedCalendar.fetch(url)).thenReturn(ICS);
		changeCalendar(session, 0, url).andExpect(status().isOk())
				.andExpect(jsonPath("$.calendar.source").value("MANAGED"));
		assertFalse(store.publish(Integration.CALENDAR, before, List.of("obsolete")));
		assertEquals("[]", published.read(Integration.CALENDAR).orElseThrow());

		org.mockito.Mockito.doReturn(ICS).when(calendar).fetchEnvironment("http://locally-configured.test/feed");
		web.perform(post(CALENDAR + "/restore").session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content("{\"revision\":1}")).andExpect(status().isOk())
				.andExpect(jsonPath("$.calendar.source").value("ENVIRONMENT"));
	}

	private void createUserIfMissing(String username, String role) {
		if (users.findByUsername(username).isEmpty()) {
			AppUserEntity user = new AppUserEntity(username, passwords.encode(OPERATOR_PASSWORD));
			user.addRole(roles.findByName(role).orElseThrow());
			users.save(user);
		}
	}

	private MockHttpSession login(String username) throws Exception {
		return (MockHttpSession) web
				.perform(post("/api/admin/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
						.content(json.writeValueAsString(new AdminLoginRequest(username, OPERATOR_PASSWORD))))
				.andExpect(status().isOk()).andReturn().getRequest().getSession(false);
	}

	private ResultActions changeDsb(MockHttpSession session, long revision, String password) throws Exception {
		return web.perform(put(DSB).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(
						new AdminIntegrationController.DsbUpdate(revision, CANDIDATE.username(), password))));
	}

	private ResultActions changeCalendar(MockHttpSession session, long revision, String url) throws Exception {
		return web.perform(put(CALENDAR).session(session).with(csrf()).contentType(MediaType.APPLICATION_JSON)
				.content(json.writeValueAsString(new AdminIntegrationController.CalendarUpdate(revision, url))));
	}

	private void assertPublishedPlan(String title) throws Exception {
		web.perform(get("/api/substitution/plans")).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].title").value(title));
	}

	private void stubPlan(DsbCredentials credentials, String title) {
		String detail = "https://dsb-fixture.test/" + title;
		DSBMobile.TimeTable table = new DSBMobile("", "").new TimeTable(UUID.randomUUID(), "heute", "", "", detail);
		when(dsb.fetchTimeTables(credentials)).thenReturn(List.of(table));
		SubstitutionPlan plan = new SubstitutionPlan("02.01.2099", title);
		SubstitutionEntry entry = new SubstitutionEntry();
		entry.setClasses("10a");
		entry.setPeriod("1");
		plan.addEntry(entry);
		when(parser.parsePlanDocumentFromUrl(eq(detail), anyInt()))
				.thenReturn(new ParsedPlanDocument(plan, "<html></html>"));
	}
}
