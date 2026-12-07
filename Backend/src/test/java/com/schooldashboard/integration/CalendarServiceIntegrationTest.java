package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schooldashboard.config.CalendarProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(properties = {"spring.task.scheduling.enabled=false",
		"integrations.calendar-environment-timeout-ms=1000"})
class CalendarServiceIntegrationTest {

	private static final String ICS_DATA = String.join("\r\n", "BEGIN:VCALENDAR", "VERSION:2.0",
			"PRODID:-//GGL//Calendar//EN", "BEGIN:VEVENT", "UID:future-event", "DTSTART:20990105T120000Z",
			"DTEND:20990105T130000Z", "SUMMARY:Termin", "END:VEVENT", "END:VCALENDAR") + "\r\n";

	private static final AtomicReference<Trickle> nextTrickle = new AtomicReference<>();
	private static HttpServer server;
	private static ExecutorService serverExecutor;
	private static int port;

	@Autowired
	private IntegrationRefreshService integrations;

	@Autowired
	private PublishedIntegrationData publishedData;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private CalendarProperties calendarProperties;

	@DynamicPropertySource
	static void registerProperties(DynamicPropertyRegistry registry) throws IOException {
		startServer();
		// Exercise the actual environment fallback normalization used by
		// IntegrationSources.
		registry.add("calendar.ics-url", () -> "\"http://127.0.0.1:" + port + "/redirect.ics\"");
	}

	@AfterAll
	static void stopServer() {
		if (server != null) {
			server.stop(0);
			serverExecutor.shutdownNow();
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

	@Test
	void redirectToAnotherHostIsNotFollowedAndRefreshFailsSafely() throws Exception {
		integrations.refresh(Integration.CALENDAR);
		String previous = publishedData.read(Integration.CALENDAR).orElseThrow();
		String originalUrl = calendarProperties.getIcsUrl();
		try {
			calendarProperties.setIcsUrl("http://127.0.0.1:" + port + "/redirect-to-internal.ics");

			IntegrationFailure failure = assertThrows(IntegrationFailure.class,
					() -> integrations.refresh(Integration.CALENDAR));

			assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, failure.code());
			assertEquals(previous, publishedData.read(Integration.CALENDAR).orElseThrow());
		} finally {
			calendarProperties.setIcsUrl(originalUrl);
		}
	}

	@Test
	void slowTrickleIsCancelledAndTheNextThreadCanRefresh() throws Exception {
		integrations.refresh(Integration.CALENDAR);
		String previous = publishedData.read(Integration.CALENDAR).orElseThrow();
		Trickle trickle = new Trickle(new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1));
		nextTrickle.set(trickle);
		try {
			IntegrationFailure failure = assertTimeoutPreemptively(Duration.ofSeconds(4),
					() -> assertThrows(IntegrationFailure.class, () -> integrations.refresh(Integration.CALENDAR)));

			assertEquals(IntegrationFailure.Code.SOURCE_UNAVAILABLE, failure.code());
			assertTrue(trickle.started().await(2, TimeUnit.SECONDS));
			assertTrue(trickle.disconnected().await(2, TimeUnit.SECONDS));
			assertEquals(previous, publishedData.read(Integration.CALENDAR).orElseThrow());

			FutureTask<Void> retry = new FutureTask<>(() -> {
				integrations.refresh(Integration.CALENDAR);
				return null;
			});
			Thread.ofPlatform().daemon().start(retry);
			retry.get(4, TimeUnit.SECONDS);
			assertEquals(IntegrationRefreshService.Status.HEALTHY,
					integrations.freshness(Integration.CALENDAR).status());
		} finally {
			nextTrickle.set(null);
			trickle.stop().countDown();
		}
	}

	private record Trickle(CountDownLatch started, CountDownLatch disconnected, CountDownLatch stop) {
		void writeTo(HttpExchange exchange) throws IOException {
			exchange.sendResponseHeaders(200, 0);
			try (var output = exchange.getResponseBody()) {
				do {
					output.write(' ');
					output.flush();
					started.countDown();
				} while (!stop.await(80, TimeUnit.MILLISECONDS));
			} catch (IOException e) {
				disconnected.countDown();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} finally {
				exchange.close();
			}
		}
	}

	private static void startServer() throws IOException {
		if (server != null) {
			return;
		}
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		serverExecutor = Executors.newVirtualThreadPerTaskExecutor();
		server.setExecutor(serverExecutor);
		port = server.getAddress().getPort();
		server.createContext("/redirect.ics", exchange -> {
			exchange.getResponseHeaders().add("Location", "/calendar.ics");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/redirect-to-internal.ics", exchange -> {
			// Same machine, different host name: only a same-host redirect may be followed.
			exchange.getResponseHeaders().add("Location", "http://localhost:" + port + "/calendar.ics");
			exchange.sendResponseHeaders(302, -1);
			exchange.close();
		});
		server.createContext("/calendar.ics", exchange -> {
			Trickle trickle = nextTrickle.getAndSet(null);
			if (trickle != null) {
				trickle.writeTo(exchange);
				return;
			}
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
