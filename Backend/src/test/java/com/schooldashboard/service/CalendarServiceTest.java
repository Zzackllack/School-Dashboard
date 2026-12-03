package com.schooldashboard.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.model.CalendarEvent;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

class CalendarServiceTest {

	private static final String ICS_DATA = String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
			"PRODID:-//GGL//Calendar//EN", "BEGIN:VEVENT", "UID:future-event", "DTSTART;VALUE=DATE:20990101",
			"DTEND;VALUE=DATE:20990102", "SUMMARY:Neujahr", "DESCRIPTION:Ferien", "LOCATION:Berlin", "END:VEVENT",
			"BEGIN:VEVENT", "UID:past-event", "DTSTART;VALUE=DATE:20000101", "DTEND;VALUE=DATE:20000102", "SUMMARY:Alt",
			"END:VEVENT", "END:VCALENDAR") + "\r\n";

	private CalendarService service;
	private MockRestServiceServer server;

	@BeforeEach
	void setUp() {
		RestTemplate restTemplate = new RestTemplate();
		server = MockRestServiceServer.createServer(restTemplate);
		service = new CalendarService(restTemplate);
	}

	@Test
	void fetchesAndParsesEnvironmentFeed() {
		server.expect(requestTo("http://localhost/calendar.ics"))
				.andRespond(withSuccess(ICS_DATA, MediaType.TEXT_PLAIN));

		String feed = service.fetchEnvironment("http://localhost/calendar.ics");
		List<CalendarEvent> events = service.parseFeed(feed);

		assertEquals(1, events.size());
		assertEquals("Neujahr", events.getFirst().getSummary());
		server.verify();
	}

	@Test
	void malformedFeedIsReportedAsInvalidSourceData() {
		IntegrationFailure failure = assertThrows(IntegrationFailure.class, () -> service.parseFeed("not an ics feed"));
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, failure.code());
	}

	@Test
	void unavailableUrlDoesNotExposeTheSourceUrl() {
		server.expect(requestTo("http://localhost/private-calendar.ics"))
				.andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withServerError());

		IntegrationFailure failure = assertThrows(IntegrationFailure.class,
				() -> service.fetchEnvironment("http://localhost/private-calendar.ics"));

		assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, failure.code());
		org.junit.jupiter.api.Assertions.assertFalse(failure.getMessage().contains("private-calendar"));
		server.verify();
	}
}
