package com.schooldashboard.service;

import static com.schooldashboard.integration.IntegrationFailure.Code.DSB_AUTH_REJECTED;
import static com.schooldashboard.integration.IntegrationFailure.Code.SOURCE_UNAVAILABLE;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationSources;
import com.schooldashboard.integration.IntegrationSources.DsbCredentials;
import com.schooldashboard.util.DSBMobile;
import com.schooldashboard.util.DSBMobile.TimeTable;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;

@Service
public class DsbMobileClient implements DsbClient {

	private final IntegrationSources sources;
	private final DsbDetailUrlPolicy detailUrls;

	DsbMobileClient(IntegrationSources sources, DsbDetailUrlPolicy detailUrls) {
		this.sources = sources;
		this.detailUrls = detailUrls;
	}

	@Override
	public List<TimeTable> getTimeTables() {
		return fetchTimeTables(sources.activeDsb());
	}

	@Override
	public List<TimeTable> fetchTimeTables(DsbCredentials credentials) {
		List<TimeTable> tables = fetch(() -> client(credentials).getTimeTables());
		tables.forEach(table -> detailUrls.requireProviderUrl(table.getDetail()));
		return tables;
	}

	@Override
	public Object getNews() {
		DsbCredentials credentials = sources.activeDsb();
		return fetch(() -> client(credentials).getNews());
	}

	private DSBMobile client(DsbCredentials credentials) {
		return new DSBMobile(credentials.username(), credentials.password());
	}

	private <T> T fetch(Supplier<T> request) {
		try {
			return request.get();
		} catch (DSBMobile.ResultException e) {
			throw new IntegrationFailure(e.resultCode() == 1 ? DSB_AUTH_REJECTED : SOURCE_UNAVAILABLE);
		} catch (RuntimeException e) {
			// Upstream response and exception text may contain secrets or token-bearing
			// URLs.
			throw new IntegrationFailure(SOURCE_UNAVAILABLE);
		}
	}
}
