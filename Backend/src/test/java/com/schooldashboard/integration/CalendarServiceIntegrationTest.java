package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = "spring.task.scheduling.enabled=false")
class CalendarServiceIntegrationTest {

	private static final String ICS_DATA = String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
			"PRODID:-//GGL//Calendar//EN", "BEGIN:VEVENT", "UID:future-event", "DTSTART:20990105T120000Z",
			"DTEND:20990105T130000Z", "SUMMARY:Termin", "END:VEVENT", "END:VCALENDAR") + "\r\n";

	private static HttpServer server;
	private static int port;

	@Autowired
	private IntegrationRefreshService integrations;

	@Autowired
	private PublishedIntegrationData publishedData;

	@Autowired
	private ObjectMapper objectMapper;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
		startServer();
		// Exercise the actual environment fallback normalization used by
		// IntegrationSources.
		registry.add("calendar.ics-url", () -> "\"http://localhost:" + port + "/redirect.ics\"");
	}

	@AfterAll
	static void stopServer() {
		if (server != null) {
			server.stop(0);
		}
	}

	@Test
	void quotedEnvironmentUrlFollowsRedirectAndPublishesCalendarEvents() throws Exception {
		integrations.refresh(Integration.CALENDAR);

		JsonNode events = objectMapper.readTree(publishedData.read(Integration.CALENDAR).orElseThrow());
		assertEquals(1, events.size());
		assertEquals("Termin", events.get(0).path("summary").asText());
		assertTrue(events.get(0).path("endDate").asLong() > events.get(0).path("startDate").asLong());
	}

	private static void startServer() throws IOException {
		if (server != null) {
			return;
		}
		server = HttpServer.create(new InetSocketAddress(0), 0);
		port = server.getAddress().getPort();
		server.createContext("/redirect.ics", exchange -> {
			exchange.getResponseHeaders().add("Location", "/calendar.ics");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/calendar.ics", exchange -> {
			byte[] data = ICS_DATA.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "text/calendar");
			exchange.sendResponseHeaders(200, data.length);
			try (var output = exchange.getResponseBody()) {
				output.write(data);
			}
			exchange.close();
		});
		server.start();
	}
}
