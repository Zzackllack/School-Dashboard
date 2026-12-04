package com.schooldashboard.integration;

import java.io.IOException;
import java.io.InputStream;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;

import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.client5.http.protocol.HttpClientContext;
import org.apache.hc.core5.util.Timeout;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.AAAARecord;
import org.xbill.DNS.DClass;
import org.xbill.DNS.ExtendedResolver;
import org.xbill.DNS.Lookup;
import org.xbill.DNS.Name;
import org.xbill.DNS.Record;
import org.xbill.DNS.Resolver;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.Type;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Fetches administrator-managed calendar feeds across a deliberately narrow
 * egress boundary.
 */
@Component
public class ManagedCalendarFeed {

	private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration RESPONSE_TIMEOUT = Duration.ofSeconds(5);
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(15);
	private static final int MAX_BODY_BYTES = 1_048_576;

	private final Set<String> allowedHosts;
	private final CloseableHttpClient httpClient;
	private final Duration requestTimeout;
	private final ThreadPoolExecutor requestExecutor;

	@Autowired
	public ManagedCalendarFeed(@Value("${integrations.calendar-allowed-hosts:}") String allowedHosts) {
		this.allowedHosts = parseAllowedHosts(allowedHosts);
		DnsResolver resolver = createDnsResolver(this.allowedHosts);
		this.httpClient = createHttpClient(resolver);
		this.requestTimeout = REQUEST_TIMEOUT;
		this.requestExecutor = newRequestExecutor();
	}

	ManagedCalendarFeed(String allowedHosts, CloseableHttpClient httpClient, Duration requestTimeout) {
		this(allowedHosts, httpClient, requestTimeout, newRequestExecutor());
	}

	ManagedCalendarFeed(String allowedHosts, CloseableHttpClient httpClient, Duration requestTimeout,
			ThreadPoolExecutor requestExecutor) {
		this.allowedHosts = parseAllowedHosts(allowedHosts);
		this.httpClient = httpClient;
		this.requestTimeout = requestTimeout;
		this.requestExecutor = requestExecutor;
	}

	private static ThreadPoolExecutor newRequestExecutor() {
		return new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), runnable -> {
			Thread thread = new Thread(runnable, "managed-calendar-fetch");
			thread.setDaemon(true);
			return thread;
		}, new ThreadPoolExecutor.AbortPolicy());
	}

	/**
	 * Fetches one feed body. Failures are intentionally sanitized: neither
	 * exception messages nor causes contain the configured URL, response body, or
	 * transport exception details.
	 */
	public String fetch(String url) {
		URI uri = parseAllowedUri(url);
		HttpGet request = new HttpGet(uri);
		request.setConfig(requestConfig());

		Future<String> response = null;
		try {
			response = requestExecutor.submit(() -> executeRequest(uri, request));
			return response.get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
		} catch (TimeoutException exception) {
			request.cancel();
			if (response != null) {
				response.cancel(true);
				requestExecutor.remove((Runnable) response);
			}
			throw failure(Reason.UNAVAILABLE);
		} catch (InterruptedException exception) {
			request.cancel();
			if (response != null) {
				response.cancel(true);
				requestExecutor.remove((Runnable) response);
			}
			Thread.currentThread().interrupt();
			throw failure(Reason.UNAVAILABLE);
		} catch (ExecutionException exception) {
			FeedException feedException = findCause(exception, FeedException.class);
			if (feedException != null) {
				throw failure(feedException.reason());
			}
			if (hasCause(exception, DisallowedAddressException.class)) {
				throw failure(Reason.INVALID_OR_DISALLOWED);
			}
			throw failure(Reason.UNAVAILABLE);
		} catch (RuntimeException exception) {
			throw failure(Reason.UNAVAILABLE);
		}
	}

	private String executeRequest(URI uri, HttpGet request) throws IOException {
		HttpHost target = new HttpHost(uri.getScheme(), uri.getHost(), uri.getPort());
		try (ClassicHttpResponse response = httpClient.executeOpen(target, request, HttpClientContext.create())) {
			if (response.getCode() < 200 || response.getCode() >= 300) {
				request.cancel();
				throw failure(Reason.UNAVAILABLE);
			}
			byte[] body = readBoundedBody(response, request);
			return new String(body, StandardCharsets.UTF_8);
		}
	}

	private byte[] readBoundedBody(ClassicHttpResponse response, HttpGet request) throws IOException {
		if (response.getEntity() == null) {
			return new byte[0];
		}
		try (InputStream content = response.getEntity().getContent()) {
			byte[] body = content.readNBytes(MAX_BODY_BYTES + 1);
			if (body.length > MAX_BODY_BYTES) {
				request.cancel();
				throw failure(Reason.OVERSIZE);
			}
			return body;
		}
	}

	@PreDestroy
	void close() throws IOException {
		requestExecutor.shutdownNow();
		httpClient.close();
	}

	private URI parseAllowedUri(String url) {
		if (url == null || url.isBlank() || url.length() > 4096) {
			throw failure(Reason.INVALID_OR_DISALLOWED);
		}
		try {
			URI uri = new URI(url);
			String scheme = uri.getScheme();
			String host = uri.getHost();
			if (!uri.isAbsolute() || scheme == null || !"https".equalsIgnoreCase(scheme) || host == null
					|| host.isBlank() || uri.getRawUserInfo() != null || uri.getRawFragment() != null
					|| (uri.getPort() != -1 && uri.getPort() != 443) || !allowedHosts.contains(normalizeHost(host))
					|| isIpLiteral(host)) {
				throw failure(Reason.INVALID_OR_DISALLOWED);
			}
			return uri;
		} catch (URISyntaxException exception) {
			throw failure(Reason.INVALID_OR_DISALLOWED);
		}
	}

	static CloseableHttpClient createHttpClient(DnsResolver resolver) {
		ConnectionConfig connectionConfig = ConnectionConfig.custom()
				.setConnectTimeout(Timeout.ofMilliseconds(CONNECT_TIMEOUT.toMillis()))
				.setSocketTimeout(Timeout.ofMilliseconds(RESPONSE_TIMEOUT.toMillis())).build();
		PoolingHttpClientConnectionManager connectionManager = PoolingHttpClientConnectionManagerBuilder.create()
				.setDnsResolver(resolver).setMaxConnTotal(2).setMaxConnPerRoute(1)
				.setDefaultConnectionConfig(connectionConfig).build();
		RequestConfig requestConfig = requestConfig();
		// No system properties or proxy are used. DNS addresses returned by this
		// resolver are the ones
		// the connection manager uses for the socket, so they cannot change between
		// validation and connect.
		return HttpClients.custom().setConnectionManager(connectionManager).setDefaultRequestConfig(requestConfig)
				.disableRedirectHandling().disableAutomaticRetries().build();
	}

	private static RequestConfig requestConfig() {
		return RequestConfig.custom().setConnectionRequestTimeout(Timeout.ofSeconds(2))
				.setResponseTimeout(Timeout.ofMilliseconds(RESPONSE_TIMEOUT.toMillis())).setRedirectsEnabled(false)
				.setHardCancellationEnabled(true).build();
	}

	static DnsResolver createDnsResolver(Set<String> allowedHosts, HostLookup lookup) {
		return new DnsResolver() {
			@Override
			public InetAddress[] resolve(String host) throws UnknownHostException {
				String normalizedHost = normalizeHost(host);
				if (!allowedHosts.contains(normalizedHost) || isIpLiteral(normalizedHost)) {
					throw new DisallowedAddressException();
				}
				try {
					InetAddress[] addresses = lookup.resolve(normalizedHost);
					if (addresses == null || addresses.length == 0
							|| Arrays.stream(addresses).anyMatch(address -> !isPublicAddress(address))) {
						throw new DisallowedAddressException();
					}
					return addresses;
				} catch (DisallowedAddressException exception) {
					throw exception;
				} catch (RuntimeException exception) {
					UnknownHostException unavailable = new UnknownHostException("DNS lookup failed");
					unavailable.initCause(exception);
					throw unavailable;
				}
			}

			@Override
			public String resolveCanonicalHostname(String host) throws UnknownHostException {
				String normalizedHost = normalizeHost(host);
				if (!allowedHosts.contains(normalizedHost) || isIpLiteral(normalizedHost)) {
					throw new DisallowedAddressException();
				}
				return normalizedHost;
			}
		};
	}

	private static DnsResolver createDnsResolver(Set<String> allowedHosts) {
		return createDnsResolver(allowedHosts, ManagedCalendarFeed::resolveWithBoundedSystemDns);
	}

	/**
	 * JVM name resolution has no timeout and can pin the only fetch worker even
	 * after its caller gives up. dnsjava reads the configured system DNS servers
	 * and bounds each A/AAAA query before Apache uses those exact returned IPs.
	 */
	private static InetAddress[] resolveWithBoundedSystemDns(String host) throws UnknownHostException {
		try {
			ExtendedResolver resolver = new ExtendedResolver();
			resolver.setRetries(1);
			resolver.setTimeout(Duration.ofSeconds(2));
			for (Resolver configuredResolver : resolver.getResolvers()) {
				if (configuredResolver instanceof SimpleResolver simpleResolver) {
					simpleResolver.setTimeout(Duration.ofSeconds(1));
				}
			}
			Name name = Name.fromString(normalizeHost(host) + ".", Name.root);
			List<InetAddress> addresses = new ArrayList<>();
			lookupAddresses(name, Type.A, resolver, addresses);
			lookupAddresses(name, Type.AAAA, resolver, addresses);
			if (addresses.isEmpty()) {
				throw new UnknownHostException("Calendar feed host has no addresses");
			}
			return addresses.toArray(InetAddress[]::new);
		} catch (UnknownHostException exception) {
			throw exception;
		} catch (Exception exception) {
			UnknownHostException unavailable = new UnknownHostException("Calendar feed DNS lookup failed");
			unavailable.initCause(exception);
			throw unavailable;
		}
	}

	private static void lookupAddresses(Name name, int type, Resolver resolver, List<InetAddress> addresses) {
		Lookup lookup = new Lookup(name, type, DClass.IN);
		lookup.setResolver(resolver);
		Record[] records = lookup.run();
		if (records == null) {
			return;
		}
		for (Record record : records) {
			if (record instanceof ARecord aRecord) {
				addresses.add(aRecord.getAddress());
			} else if (record instanceof AAAARecord aaaaRecord) {
				addresses.add(aaaaRecord.getAddress());
			}
		}
	}

	private static Set<String> parseAllowedHosts(String allowedHosts) {
		return Arrays.stream(allowedHosts == null ? new String[0] : allowedHosts.split(",")).map(String::trim)
				.filter(host -> !host.isEmpty()).map(ManagedCalendarFeed::normalizeHost)
				.collect(Collectors.toUnmodifiableSet());
	}

	private static boolean isPublicAddress(InetAddress address) {
		if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
				|| address.isSiteLocalAddress() || address.isMulticastAddress()) {
			return false;
		}
		byte[] bytes = address.getAddress();
		if (address instanceof Inet4Address) {
			int first = bytes[0] & 0xff;
			int second = bytes[1] & 0xff;
			int third = bytes[2] & 0xff;
			return first != 0 && first != 10 && first != 127 && !(first == 169 && second == 254)
					&& !(first == 172 && second >= 16 && second <= 31) && !(first == 192 && second == 0)
					&& !(first == 192 && second == 168) && !(first == 198 && second == 51 && third == 100)
					&& !(first == 100 && second >= 64 && second <= 127)
					&& !(first == 198 && (second == 18 || second == 19))
					&& !(first == 192 && second == 88 && third == 99) && !(first == 203 && second == 0 && third == 113)
					&& first < 224;
		}
		if (address instanceof Inet6Address) {
			// Only global-unicast 2000::/3 is routable for this use; this also excludes ULA
			// and mapped forms.
			return (bytes[0] & 0xe0) == 0x20 && !(bytes[0] == 0x20 && bytes[1] == 0x01 && (bytes[2] & 0xff) == 0x0d
					&& (bytes[3] & 0xff) == 0xb8);
		}
		return false;
	}

	private static boolean isIpLiteral(String host) {
		return host.indexOf(':') >= 0 || host.matches("[0-9.]+");
	}

	private static String normalizeHost(String host) {
		String normalized = host.toLowerCase(Locale.ROOT);
		return normalized.endsWith(".") ? normalized.substring(0, normalized.length() - 1) : normalized;
	}

	private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
		for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
			if (type.isInstance(cause)) {
				return true;
			}
		}
		return false;
	}

	private static <T extends Throwable> T findCause(Throwable throwable, Class<T> type) {
		for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
			if (type.isInstance(cause)) {
				return type.cast(cause);
			}
		}
		return null;
	}

	private static FeedException failure(Reason reason) {
		return new FeedException(reason);
	}

	@FunctionalInterface
	interface HostLookup {
		InetAddress[] resolve(String host) throws UnknownHostException;
	}

	private static final class DisallowedAddressException extends UnknownHostException {
		private static final long serialVersionUID = 1L;

		private DisallowedAddressException() {
			super("Calendar feed address is disallowed");
		}
	}

	public enum Reason {
		INVALID_OR_DISALLOWED, UNAVAILABLE, OVERSIZE
	}

	public static final class FeedException extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final Reason reason;

		private FeedException(Reason reason) {
			super(safeMessage(reason));
			this.reason = reason;
		}

		public Reason reason() {
			return reason;
		}

		private static String safeMessage(Reason reason) {
			return switch (reason) {
				case INVALID_OR_DISALLOWED -> "Calendar feed URL is invalid or not allowed";
				case UNAVAILABLE -> "Calendar feed is unavailable";
				case OVERSIZE -> "Calendar feed response is too large";
			};
		}
	}
}
