package com.schooldashboard.controller;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.mockito.Mockito.when;

import com.schooldashboard.integration.Integration;
import com.schooldashboard.integration.PublishedIntegrationData;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.cache.CacheManager;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(CalendarController.class)
@AutoConfigureMockMvc(addFilters = false)
class CalendarControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private PublishedIntegrationData publishedData;

	@MockitoBean
	@SuppressWarnings("unused")
	private CacheManager cacheManager;

	@Autowired
	@SuppressWarnings("unused")
	private ObjectMapper objectMapper;

	@Test
	void filtersExpiredEventsAndAppliesRequestedLimit() throws Exception {
		long past = Instant.now().minusSeconds(60).toEpochMilli();
		long future = Instant.now().plusSeconds(3600).toEpochMilli();
		when(publishedData.read(Integration.CALENDAR)).thenReturn(java.util.Optional.of("""
				[{"summary":"Expired","endDate":%d},{"summary":"First","endDate":%d},{"summary":"Second","endDate":%d}]
				""".formatted(past, future, future + 1000)));

		mockMvc.perform(get("/api/calendar/events").param("limit", "1")).andExpect(status().isOk())
				.andExpect(content().contentType("application/json")).andExpect(jsonPath("$", hasSize(1)))
				.andExpect(jsonPath("$[0].summary").value("First"));
	}

	@Test
	void rejectsLimitsOutsideThePublicRange() throws Exception {
		mockMvc.perform(get("/api/calendar/events").param("limit", "101")).andExpect(status().isBadRequest())
				.andExpect(content().string("Limit must be between 1 and 100"));
	}

	@Test
	void returnsUnavailableForMissingOrMalformedPublishedData() throws Exception {
		when(publishedData.read(Integration.CALENDAR)).thenReturn(java.util.Optional.empty());
		mockMvc.perform(get("/api/calendar/events"))
				.andExpect(status().isServiceUnavailable());

		when(publishedData.read(Integration.CALENDAR)).thenReturn(java.util.Optional.of("{}"));
		mockMvc.perform(get("/api/calendar/events"))
				.andExpect(status().isServiceUnavailable());
	}
}
