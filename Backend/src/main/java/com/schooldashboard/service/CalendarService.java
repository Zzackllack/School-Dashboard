package com.schooldashboard.service;

import com.schooldashboard.integration.CalendarFetchExecutor;
import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationFailure.Code;
import com.schooldashboard.model.CalendarEvent;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.data.ParserException;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.property.Description;
import net.fortuna.ical4j.model.property.DtEnd;
import net.fortuna.ical4j.model.property.DtStart;
import net.fortuna.ical4j.model.property.Location;
import net.fortuna.ical4j.model.property.Summary;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.RouteInfo;
import org.apache.hc.client5.http.impl.DefaultRedirectStrategy;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpException;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.http.HttpRequest;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.http.ProtocolException;
import org.apache.hc.core5.http.protocol.HttpContext;
import org.apache.hc.core5.util.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CalendarService {

	private static final int MAX_FEED_BYTES = 2 * 1024 * 1024;
	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(5);

	private final CloseableHttpClient httpClient;
	private final Duration fetchTimeout;
	private final CalendarFetchExecutor requestExecutor = new CalendarFetchExecutor("environment-calendar-fetch");

	@Autowired
	public CalendarService(@Value("${integrations.calendar-environment-timeout-ms:15000}") long fetchTimeoutMs) {
		this(createHttpClient(), Duration.ofMillis(fetchTimeoutMs));
	}

	CalendarService(CloseableHttpClient httpClient) {
		this(httpClient, Duration.ofSeconds(15));
	}

	private CalendarService(CloseableHttpClient httpClient, Duration fetchTimeout) {
		this.httpClient = httpClient;
		this.fetchTimeout = fetchTimeout;
	}

	/**
	 * The operator-provided environment URL also supports private feeds and local
	 * test servers.
	 */
	public String fetchEnvironment(String url) {
		try {
			URI uri = URI.create(url);
			HttpGet request = new HttpGet(uri);
			request.setConfig(requestConfig());
			return requestExecutor.execute(request, () -> readEnvironmentFeed(uri, request), fetchTimeout);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
		} catch (ExecutionException e) {
			if (e.getCause() instanceof IntegrationFailure failure) {
				throw new IntegrationFailure(failure.code());
			}
			throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
		} catch (TimeoutException | RuntimeException e) {
			throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
		}
	}

	private String readEnvironmentFeed(URI uri, HttpGet request) throws IOException {
		HttpHost target = new HttpHost(uri.getScheme(), uri.getHost(), uri.getPort());
		try (ClassicHttpResponse response = httpClient.executeOpen(target, request, HttpClientContext.create())) {
			if (response.getCode() < 200 || response.getCode() >= 300) {
				request.cancel();
				throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
			}
			var entity = response.getEntity();
			if (entity == null) {
				return "";
			}
			try (InputStream body = entity.getContent()) {
				byte[] bytes;
				try {
					bytes = body.readNBytes(MAX_FEED_BYTES + 1);
				} catch (IOException e) {
					request.cancel();
					throw e;
				}
				if (bytes.length > MAX_FEED_BYTES) {
					request.cancel();
					throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
				}
				return new String(bytes, StandardCharsets.UTF_8);
			}
		}
	}

	private static CloseableHttpClient createHttpClient() {
		ConnectionConfig connectionConfig = ConnectionConfig.custom()
				.setConnectTimeout(Timeout.ofMilliseconds(CONNECT_TIMEOUT.toMillis()))
				.setSocketTimeout(Timeout.ofMilliseconds(RESPONSE_TIMEOUT.toMillis())).build();
		var connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
				.setDefaultConnectionConfig(connectionConfig).setMaxConnTotal(2).setMaxConnPerRoute(1).build();
		return HttpClients.custom().setConnectionManager(connectionManager).setDefaultRequestConfig(requestConfig())
				.setRedirectStrategy(new EnvironmentRedirectStrategy()).disableAutomaticRetries().build();
	}

	private static RequestConfig requestConfig() {
		return RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofSeconds(2))
				.setResponseTimeout(Timeout.ofMilliseconds(RESPONSE_TIMEOUT.toMillis())).setRedirectsEnabled(true)
				.setHardCancellationEnabled(true).build();
	}

	@PreDestroy
	void close() throws IOException {
		requestExecutor.close();
		httpClient.close();
	}

	private static final class EnvironmentRedirectStrategy extends DefaultRedirectStrategy {
		@Override
		public boolean isRedirected(HttpRequest request, HttpResponse response, HttpContext context)
				throws ProtocolException {
			if (!super.isRedirected(request, response, context)) {
				return false;
			}
			URI location;
			try {
				location = getLocationURI(request, response, context);
			} catch (HttpException exception) {
				return false;
			}
			RouteInfo route = HttpClientContext.adapt(context).getHttpRoute();
			URI requestUri = requestUri(request);
			String currentScheme = route == null
					? requestUri == null ? null : requestUri.getScheme()
					: route.getTargetHost().getSchemeName();
			String currentHost = route == null
					? requestUri == null ? null : requestUri.getHost()
					: route.getTargetHost().getHostName();
			int currentPort = route == null || route.getTargetHost().getPort() < 0
					? defaultPort(currentScheme)
					: route.getTargetHost().getPort();
			return allowsEnvironmentRedirect(currentScheme, currentHost, currentPort, location);
		}
	}

	/**
	 * Environment feeds may live on private hosts, so a redirect must not be a way
	 * to reach a different one. Only the same host is followed, and an encrypted
	 * request never downgrades to plain HTTP.
	 */
	static boolean allowsEnvironmentRedirect(String currentScheme, String currentHost, int currentPort, URI location) {
		if (currentScheme == null || currentHost == null || location == null) {
			return false;
		}
		String destinationScheme = location.getScheme() == null ? currentScheme : location.getScheme();
		if ("https".equalsIgnoreCase(currentScheme) && "http".equalsIgnoreCase(destinationScheme)) {
			return false;
		}
		if (location.getHost() == null || !location.getHost().equalsIgnoreCase(currentHost)) {
			return false;
		}
		if ("http".equalsIgnoreCase(currentScheme) && "https".equalsIgnoreCase(destinationScheme)) {
			return true; // upgrade on the same host, e.g. a local feed behind a proxy
		}
		int destinationPort = location.getPort() < 0 ? defaultPort(destinationScheme) : location.getPort();
		return destinationPort == currentPort;
	}

	private static URI requestUri(HttpRequest request) {
		try {
			return URI.create(request.getRequestUri());
		} catch (RuntimeException exception) {
			return null;
		}
	}

	private static int defaultPort(String scheme) {
		if ("https".equalsIgnoreCase(scheme)) {
			return 443;
		}
		if ("http".equalsIgnoreCase(scheme)) {
			return 80;
		}
		return -1;
	}

	public List<CalendarEvent> parseFeed(String data) {
		if (data == null || data.isBlank()) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		try {
			return parseEvents(data, Instant.now());
		} catch (IOException | ParserException | RuntimeException e) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
	}

	private List<CalendarEvent> parseEvents(String icsData, Instant now) throws IOException, ParserException {
		List<CalendarEvent> parsed = new ArrayList<>();
		CalendarBuilder builder = new CalendarBuilder();
		Calendar calendar = builder.build(new StringReader(icsData));
		if (calendar.getVersion() == null) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		List<?> components = calendar.getComponents(net.fortuna.ical4j.model.Component.VEVENT);
		for (Object component : components) {
			if (!(component instanceof VEvent)) {
				continue;
			}
			VEvent event = (VEvent) component;
			DtStart<?> startProperty = event.getDateTimeStart();
			if (startProperty == null) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			Temporal startDate = startProperty.getDate();
			Temporal endDate = getEndDate(event, startDate);
			Instant startInstant = toInstant(startDate);
			Instant endInstant = toInstant(endDate);
			if (startInstant == null || endInstant == null || endInstant.isBefore(startInstant)) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			boolean allDay = isAllDay(startDate);
			if (endInstant.isBefore(now)) {
				continue;
			}

			parsed.add(new CalendarEvent(getValue(event.getSummary()), getValue(event.getDescription()),
					getValue(event.getLocation()), startInstant.toEpochMilli(), endInstant.toEpochMilli(), allDay));
		}

		parsed.sort(Comparator.comparingLong(event -> event.getStartDate()));
		return parsed;
	}

	private Temporal getEndDate(VEvent event, Temporal startDate) {
		DtEnd<?> endProperty = event.getDateTimeEnd();
		if (endProperty != null && endProperty.getDate() != null) {
			return endProperty.getDate();
		}
		return startDate;
	}

	private Instant toInstant(Temporal temporal) {
		if (temporal == null) {
			return null;
		}
		if (temporal instanceof Instant instant) {
			return instant;
		}
		if (temporal instanceof ZonedDateTime zonedDateTime) {
			return zonedDateTime.toInstant();
		}
		if (temporal instanceof OffsetDateTime offsetDateTime) {
			return offsetDateTime.toInstant();
		}
		if (temporal instanceof LocalDateTime localDateTime) {
			return localDateTime.atZone(ZoneId.systemDefault()).toInstant();
		}
		if (temporal instanceof LocalDate localDate) {
			return localDate.atStartOfDay(ZoneId.systemDefault()).toInstant();
		}
		try {
			return Instant.from(temporal);
		} catch (DateTimeException ex) {
			return null;
		}
	}

	private boolean isAllDay(Temporal startDate) {
		return startDate instanceof LocalDate;
	}

	private String getValue(Summary summary) {
		return summary == null ? "" : summary.getValue();
	}

	private String getValue(Description description) {
		return description == null ? "" : description.getValue();
	}

	private String getValue(Location location) {
		return location == null ? "" : location.getValue();
	}

}
