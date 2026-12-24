package com.schooldashboard.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.model.CalendarEvent;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class CalendarServiceTest {

	private static final String ICS_DATA = String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
			"PRODID:-//GGL//Calendar//EN", "BEGIN:VEVENT", "UID:future-event", "DTSTART;VALUE=DATE:20990101",
			"DTEND;VALUE=DATE:20990102", "SUMMARY:Neujahr", "DESCRIPTION:Ferien", "LOCATION:Berlin", "END:VEVENT",
			"BEGIN:VEVENT", "UID:past-event", "DTSTART;VALUE=DATE:20000101", "DTEND;VALUE=DATE:20000102", "SUMMARY:Alt",
			"END:VEVENT", "END:VCALENDAR") + "\r\n";

	private CalendarService service;

	@AfterEach
	void closeClient() throws IOException {
		if (service != null) {
			service.close();
		}
	}

	@Test
	void fetchesAndParsesEnvironmentFeed() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = response(200, new ByteArrayInputStream(ICS_DATA.getBytes()));
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		service = new CalendarService(client);

		String feed = service.fetchEnvironment("http://localhost/calendar.ics");
		List<CalendarEvent> events = service.parseFeed(feed);

		assertEquals(1, events.size());
		assertEquals("Neujahr", events.getFirst().getSummary());
		ArgumentCaptor<HttpHost> target = ArgumentCaptor.forClass(HttpHost.class);
		verify(client).executeOpen(target.capture(), any(ClassicHttpRequest.class), any(HttpClientContext.class));
		assertEquals("localhost", target.getValue().getHostName());
	}

	@Test
	void rejectsNonSuccessStatusBeforeAccessingResponseBody() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = new BasicClassicHttpResponse(503) {
			@Override
			public HttpEntity getEntity() {
				throw new AssertionError("Non-success response body must not be accessed");
			}
		};
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		service = new CalendarService(client);

		IntegrationFailure failure = assertThrows(IntegrationFailure.class,
				() -> service.fetchEnvironment("http://localhost/private-calendar.ics"));

		assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, failure.code());
		assertEquals(0, failure.getSuppressed().length);
	}

	@Test
	void readsOnlyOneBytePastTheTwoMibLimitAndCancelsOversizedResponse() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		byte[] oversized = new byte[2 * 1024 * 1024 + 128];
		CountingInputStream content = new CountingInputStream(oversized);
		HttpEntity entity = mock(HttpEntity.class);
		when(entity.getContent()).thenReturn(content);
		BasicClassicHttpResponse response = new BasicClassicHttpResponse(200);
		response.setEntity(entity);
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		service = new CalendarService(client);

		IntegrationFailure failure = assertThrows(IntegrationFailure.class,
				() -> service.fetchEnvironment("http://localhost/calendar.ics"));

		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, failure.code());
		assertEquals(2 * 1024 * 1024 + 1, content.bytesRead);
		ArgumentCaptor<ClassicHttpRequest> request = ArgumentCaptor.forClass(ClassicHttpRequest.class);
		verify(client).executeOpen(any(HttpHost.class), request.capture(), any(HttpClientContext.class));
		assertTrue(((HttpUriRequestBase) request.getValue()).isCancelled());
	}

	@Test
	void redirectPolicyStaysOnTheSameHostAndNeverDowngradesHttps() {
		assertTrue(CalendarService.allowsEnvironmentRedirect("http", "127.0.0.1", 8080,
				URI.create("http://127.0.0.1:8080/calendar.ics")));
		assertTrue(CalendarService.allowsEnvironmentRedirect("http", "calendar.example", 80,
				URI.create("https://calendar.example/calendar.ics")));
		assertFalse(CalendarService.allowsEnvironmentRedirect("http", "127.0.0.1", 8080,
				URI.create("http://169.254.169.254/latest/meta-data")));
		assertFalse(CalendarService.allowsEnvironmentRedirect("http", "127.0.0.1", 8080,
				URI.create("http://127.0.0.1:9090/calendar.ics")));
		assertFalse(CalendarService.allowsEnvironmentRedirect("https", "calendar.example", 443,
				URI.create("http://calendar.example/calendar.ics")));
	}

	@Test
	void malformedFeedIsReportedAsInvalidSourceData() {
		service = new CalendarService(mock(CloseableHttpClient.class));
		IntegrationFailure failure = assertThrows(IntegrationFailure.class, () -> service.parseFeed("not an ics feed"));
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, failure.code());
	}

	private static ClassicHttpResponse response(int status, java.io.InputStream body) throws IOException {
		BasicClassicHttpResponse response = new BasicClassicHttpResponse(status);
		HttpEntity entity = mock(HttpEntity.class);
		when(entity.getContent()).thenReturn(body);
		response.setEntity(entity);
		return response;
	}

	private static final class CountingInputStream extends ByteArrayInputStream {
		private int bytesRead;

		private CountingInputStream(byte[] content) {
			super(content);
		}

		@Override
		public synchronized int read(byte[] buffer, int offset, int length) {
			int read = super.read(buffer, offset, length);
			bytesRead += Math.max(read, 0);
			return read;
		}
	}
}
