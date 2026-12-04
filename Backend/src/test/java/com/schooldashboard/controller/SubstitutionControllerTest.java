package com.schooldashboard.controller;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.schooldashboard.integration.Integration;
import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationRefreshService;
import com.schooldashboard.integration.IntegrationRefreshService.Freshness;
import com.schooldashboard.integration.IntegrationRefreshService.Status;
import com.schooldashboard.integration.PublishedIntegrationData;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(SubstitutionController.class)
@AutoConfigureMockMvc(addFilters = false)
class SubstitutionControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private PublishedIntegrationData publishedData;

	@MockitoBean
	private IntegrationRefreshService integrations;

	@MockitoBean
	@SuppressWarnings("unused")
	private CacheManager cacheManager;

	@Test
	void returnsOnlyPublishedPlans() throws Exception {
		when(publishedData.read(Integration.DSB)).thenReturn(Optional.of("""
				[{"date":"2026-12-03","entries":[{"classes":"10a","period":"2","comment":"Text"}]}]
				"""));

		mockMvc.perform(get("/api/substitution/plans"))
				.andExpect(status().isOk())
				.andExpect(content().contentType("application/json"))
				.andExpect(jsonPath("$[0].entries[0].classes").value("10a"));
	}

	@Test
	void fallsBackToEmptyPlansWhenNothingHasBeenPublished() throws Exception {
		when(publishedData.read(Integration.DSB)).thenReturn(Optional.empty());
		mockMvc.perform(get("/api/substitution/plans"))
				.andExpect(status().isOk())
				.andExpect(content().json("[]"));
	}

	@Test
	void publicStatusOmitsPrivateFailureDetailsAndDisablesCaching() throws Exception {
		when(integrations.freshness(Integration.DSB)).thenReturn(new Freshness(Instant.now(), Instant.now(),
				Status.FAILED, "credential rejected: secret-password"));

		mockMvc.perform(get("/api/substitution/status"))
				.andExpect(status().isOk())
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.status").value("FAILED"))
				.andExpect(jsonPath("$.issue").doesNotExist())
				.andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret-password"))));
	}

	@Test
	void statusFailureIsSafeAndGeneric() throws Exception {
		when(integrations.freshness(Integration.DSB)).thenThrow(new IntegrationFailure(
				IntegrationFailure.Code.SETTINGS_UNAVAILABLE));

		mockMvc.perform(get("/api/substitution/status"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("FAILED"))
				.andExpect(header().string("Cache-Control", "no-store"))
				.andExpect(jsonPath("$.issue").doesNotExist());
	}
}
