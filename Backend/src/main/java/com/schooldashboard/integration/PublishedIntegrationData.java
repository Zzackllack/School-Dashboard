package com.schooldashboard.integration;

import com.schooldashboard.service.ApiResponseCacheService;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PublishedIntegrationData {

	private static final Logger logger = LoggerFactory.getLogger(PublishedIntegrationData.class);

	private final ApiResponseCacheService cache;
	private final Map<Integration, String> lastReadable = new ConcurrentHashMap<>();

	public PublishedIntegrationData(ApiResponseCacheService cache) {
		this.cache = cache;
	}

	public Optional<String> read(Integration integration) {
		try {
			Optional<String> data = cache.getRawJson(integration.cacheKey());
			data.ifPresentOrElse(value -> lastReadable.put(integration, value), () -> lastReadable.remove(integration));
			return data;
		} catch (RuntimeException e) {
			logger.debug("Published integration data store unavailable for {} ({})", integration,
					e.getClass().getSimpleName());
			return Optional.ofNullable(lastReadable.get(integration));
		}
	}
}
