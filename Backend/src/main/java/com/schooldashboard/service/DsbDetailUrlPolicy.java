package com.schooldashboard.service;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationFailure.Code;
import java.net.URI;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class DsbDetailUrlPolicy {

	private static final String PROVIDER_DOMAIN = "dsbmobile.de";
	private final Set<String> extraHosts;

	DsbDetailUrlPolicy(@Value("${dsb.detail-extra-hosts:}") String extraHosts) {
		this.extraHosts = Arrays.stream(extraHosts.split(",")).map(String::strip).filter(host -> !host.isEmpty())
				.map(host -> host.toLowerCase(Locale.ROOT)).collect(Collectors.toUnmodifiableSet());
	}

	void requireProviderUrl(String url) {
		if (url == null || url.length() > 4096) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		try {
			URI uri = URI.create(url);
			String host = uri.getHost();
			if ("https".equalsIgnoreCase(uri.getScheme()) && host != null && isProviderHost(host)
					&& (uri.getPort() == -1 || uri.getPort() == 443) && uri.getRawUserInfo() == null
					&& uri.getRawFragment() == null) {
				return;
			}
		} catch (IllegalArgumentException ex) {
			// Only the reason code may leave the provider boundary. The URL can contain a
			// share token.
		}
		throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
	}

	private boolean isProviderHost(String host) {
		String normalized = host.toLowerCase(Locale.ROOT);
		return normalized.equals(PROVIDER_DOMAIN) || normalized.endsWith("." + PROVIDER_DOMAIN)
				|| extraHosts.contains(normalized);
	}
}
