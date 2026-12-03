package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.schooldashboard.service.ApiResponseCacheService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

class PublishedIntegrationDataTest {
	@Test
	void keepsTheLastReadableSnapshotAcrossDatabaseOutages() {
		ApiResponseCacheService cache = mock(ApiResponseCacheService.class);
		PublishedIntegrationData published = new PublishedIntegrationData(cache);
		String key = Integration.DSB.cacheKey();
		when(cache.getRawJson(key)).thenReturn(Optional.of("[{}]"))
				.thenThrow(new DataAccessResourceFailureException("database offline"));

		assertEquals("[{}]", published.read(Integration.DSB).orElseThrow());
		assertEquals("[{}]", published.read(Integration.DSB).orElseThrow());
		assertTrue(published.read(Integration.CALENDAR).isEmpty());
	}
}
