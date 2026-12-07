package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpRequest;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.message.BasicClassicHttpResponse;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ManagedCalendarFeedTest {

	private final List<ManagedCalendarFeed> feeds = new ArrayList<>();

	@AfterEach
	void closeFeeds() throws IOException {
		for (ManagedCalendarFeed feed : feeds) {
			feed.close();
		}
		feeds.clear();
	}

	@Test
	void fetchesFromAllowlistedHostWithRedirectsDisabled() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = response(200, "BEGIN:VCALENDAR");
		DnsResolver resolver = resolver(host -> new InetAddress[]{publicAddress(8, 8, 8, 8)});
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenAnswer(invocation -> {
					resolver.resolve(((HttpHost) invocation.getArgument(0)).getHostName());
					return response;
				});
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		assertEquals("BEGIN:VCALENDAR", feed.fetch("https://calendar.example/feed.ics"));

		ArgumentCaptor<HttpGet> request = ArgumentCaptor.forClass(HttpGet.class);
		verify(client).executeOpen(any(HttpHost.class), request.capture(), any(HttpClientContext.class));
		assertFalse(request.getValue().getConfig().isRedirectsEnabled());
		assertEquals("https://calendar.example/feed.ics", request.getValue().getUri().toString());
	}

	@Test
	void rejectsUrlsOutsideTheManagedFeedBoundaryBeforeNetworkAccess() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		assertRejected(feed, "http://calendar.example/feed.ics");
		assertRejected(feed, "https://other.example/feed.ics");
		assertRejected(feed, "https://user:secret@calendar.example/feed.ics");
		assertRejected(feed, "https://calendar.example:8443/feed.ics");
		assertRejected(feed, "https://calendar.example/feed.ics#fragment");
		assertRejected(feed, "https://127.0.0.1/feed.ics");
		verify(client, never()).executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class));
	}

	@Test
	void rejectsRedirectResponsesWithoutReadingTheirBodyOrFollowingThem() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = new BasicClassicHttpResponse(302) {
			@Override
			public HttpEntity getEntity() {
				throw new AssertionError("Redirect body should not be read");
			}
		};
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch("https://calendar.example/feed.ics"));

		assertEquals(ManagedCalendarFeed.Reason.UNAVAILABLE, exception.reason());
		verify(client).executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class));
	}

	@Test
	void rejectsPrivateDnsResultsInTheResolverUsedByTheConnectionManager() throws Exception {
		DnsResolver resolver = resolver(host -> new InetAddress[]{InetAddress.getLoopbackAddress()});

		assertThrows(UnknownHostException.class, () -> resolver.resolve("calendar.example"));
		assertThrows(UnknownHostException.class, () -> resolver.resolve("other.example"));
	}

	@Test
	void productionApacheConnectionManagerRejectsInjectedLoopbackDnsBeforeConnecting() throws Exception {
		var resolver = ManagedCalendarFeed.createDnsResolver(Set.of("calendar.example"),
				host -> new InetAddress[]{InetAddress.getLoopbackAddress()});
		CloseableHttpClient client = ManagedCalendarFeed.createHttpClient(resolver);
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(2));

		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch("https://calendar.example/feed.ics"));

		assertEquals(ManagedCalendarFeed.Reason.INVALID_OR_DISALLOWED, exception.reason());
	}

	@Test
	void allowsPublic198_51AddressesButStillBlocksTheDocumentationSubnet() throws Exception {
		DnsResolver resolver = resolver(host -> new InetAddress[]{publicAddress(198, 51, 1, 25)});
		assertEquals("198.51.1.25", resolver.resolve("calendar.example")[0].getHostAddress());

		DnsResolver documentationAddress = resolver(host -> new InetAddress[]{publicAddress(198, 51, 100, 25)});
		assertThrows(UnknownHostException.class, () -> documentationAddress.resolve("calendar.example"));
	}

	@Test
	void rejectsOversizedResponsesWithoutRetainingTheBodyInTheException() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = response(200, "x".repeat(1_048_577));
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch("https://calendar.example/feed.ics"));

		assertEquals(ManagedCalendarFeed.Reason.OVERSIZE, exception.reason());
		assertEquals("Calendar feed response is too large", exception.getMessage());
		assertNull(exception.getCause());
		assertEquals(0, exception.getSuppressed().length);
	}

	@Test
	void mapsTransportFailuresToSafeUnavailableError() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenThrow(new IOException("failed for https://calendar.example/feed.ics?token=secret"));
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch("https://calendar.example/feed.ics?token=secret"));

		assertEquals(ManagedCalendarFeed.Reason.UNAVAILABLE, exception.reason());
		assertEquals("Calendar feed is unavailable", exception.getMessage());
		assertNull(exception.getCause());
		assertEquals(0, exception.getSuppressed().length);
	}

	@Test
	void appliesTheDeadlineWhileWorkIsQueuedAndRemovesTheCancelledJob() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		CountDownLatch blockerStarted = new CountDownLatch(1);
		CountDownLatch releaseBlocker = new CountDownLatch(1);
		ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
				new ArrayBlockingQueue<>(1));
		try {
			executor.execute(() -> {
				blockerStarted.countDown();
				try {
					releaseBlocker.await();
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
				}
			});
			assertTrue(blockerStarted.await(2, TimeUnit.SECONDS));
			ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofMillis(50), executor);
			ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
					() -> feed.fetch("https://calendar.example/feed.ics"));

			assertEquals(ManagedCalendarFeed.Reason.UNAVAILABLE, exception.reason());
			assertEquals(0, executor.getQueue().size());
			verify(client, never()).executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class),
					any(HttpContext.class));
		} finally {
			releaseBlocker.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void allowlistParsingIsCaseInsensitiveAndIgnoresWhitespaceAndTrailingDot() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		ClassicHttpResponse response = response(200, "ok");
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenReturn(response);
		ManagedCalendarFeed feed = feed("  CALENDAR.EXAMPLE., second.example ", client, Duration.ofSeconds(1));

		assertEquals("ok", feed.fetch("https://calendar.example/feed.ics"));
	}

	@Test
	void mapsPrivateAddressRejectedByTheSocketResolverToDisallowed() throws Exception {
		CloseableHttpClient client = mock(CloseableHttpClient.class);
		DnsResolver resolver = resolver(host -> new InetAddress[]{InetAddress.getLoopbackAddress()});
		when(client.executeOpen(any(HttpHost.class), any(ClassicHttpRequest.class), any(HttpContext.class)))
				.thenAnswer(invocation -> {
					resolver.resolve(((HttpHost) invocation.getArgument(0)).getHostName());
					return response(200, "unreachable");
				});
		ManagedCalendarFeed feed = feed("calendar.example", client, Duration.ofSeconds(1));

		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch("https://calendar.example/feed.ics"));

		assertEquals(ManagedCalendarFeed.Reason.INVALID_OR_DISALLOWED, exception.reason());
	}

	@Test
	void rejectsIpv6TransitionBenchmarkAndDocumentationPrefixes() throws Exception {
		assertIpv6Rejected("2002:7f00:1::");
		assertIpv6Rejected("2001:0:4136:e378:8000:63bf:3fff:fdd2");
		assertIpv6Rejected("2001:2::1");
		assertIpv6Rejected("3fff::1");
	}

	@Test
	void acceptsNormalGlobalIpv6Address() throws Exception {
		InetAddress address = InetAddress.getByName("2606:4700:4700::1111");
		DnsResolver resolver = resolver(host -> new InetAddress[]{address});

		assertEquals(address, resolver.resolve("calendar.example")[0]);
	}

	private static void assertIpv6Rejected(String literal) throws Exception {
		DnsResolver resolver = resolver(host -> new InetAddress[]{InetAddress.getByName(literal)});
		assertThrows(UnknownHostException.class, () -> resolver.resolve("calendar.example"));
	}

	private ManagedCalendarFeed feed(String hosts, CloseableHttpClient client, Duration requestTimeout) {
		ManagedCalendarFeed feed = new ManagedCalendarFeed(hosts, client, requestTimeout);
		feeds.add(feed);
		return feed;
	}

	private ManagedCalendarFeed feed(String hosts, CloseableHttpClient client, Duration requestTimeout,
			ThreadPoolExecutor executor) {
		ManagedCalendarFeed feed = new ManagedCalendarFeed(hosts, client, requestTimeout, executor);
		feeds.add(feed);
		return feed;
	}

	private static DnsResolver resolver(ManagedCalendarFeed.HostLookup lookup) {
		return ManagedCalendarFeed.createDnsResolver(Set.of("calendar.example", "second.example"), lookup);
	}

	private static void assertRejected(ManagedCalendarFeed feed, String url) {
		ManagedCalendarFeed.FeedException exception = assertThrows(ManagedCalendarFeed.FeedException.class,
				() -> feed.fetch(url));
		assertEquals(ManagedCalendarFeed.Reason.INVALID_OR_DISALLOWED, exception.reason());
	}

	private static InetAddress publicAddress(int a, int b, int c, int d) {
		try {
			return InetAddress.getByAddress(new byte[]{(byte) a, (byte) b, (byte) c, (byte) d});
		} catch (IOException exception) {
			throw new AssertionError(exception);
		}
	}

	private static ClassicHttpResponse response(int status, String body) {
		BasicClassicHttpResponse response = new BasicClassicHttpResponse(status);
		HttpEntity entity = new StringEntity(body, StandardCharsets.UTF_8);
		response.setEntity(entity);
		return response;
	}
}
