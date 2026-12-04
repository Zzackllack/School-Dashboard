package com.schooldashboard.integration;

import com.schooldashboard.service.ApiResponseCacheService;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PublishedIntegrationData {

	private static final Logger logger = LoggerFactory.getLogger(PublishedIntegrationData.class);

	private final ApiResponseCacheService cache;
	private final Map<Integration, LastRead> lastReads = new EnumMap<>(Integration.class);

	public PublishedIntegrationData(ApiResponseCacheService cache) {
		this.cache = cache;
		for (Integration integration : Integration.values()) {
			lastReads.put(integration, new LastRead());
		}
	}

	public Optional<String> read(Integration integration) {
		LastRead lastRead = lastReads.get(integration);
		// A lookup and its update must stay ordered with other reads of this
		// integration.
		synchronized (lastRead) {
			try {
				lastRead.snapshot = cache.getRawJson(integration.cacheKey());
			} catch (RuntimeException e) {
				logger.debug("Published integration data store unavailable for {} ({})", integration,
						e.getClass().getSimpleName());
			}
			return lastRead.snapshot;
		}
	}

	private static final class LastRead {
		private Optional<String> snapshot = Optional.empty();
	}
}
