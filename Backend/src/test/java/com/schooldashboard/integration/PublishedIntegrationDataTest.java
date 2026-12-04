package com.schooldashboard.integration;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.schooldashboard.service.ApiResponseCacheService;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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

	@Test
	void anOlderEmptyLookupCannotDiscardANewerSnapshot() throws Exception {
		ApiResponseCacheService cache = mock(ApiResponseCacheService.class);
		PublishedIntegrationData published = new PublishedIntegrationData(cache);
		CountDownLatch firstLookup = new CountDownLatch(1);
		CountDownLatch releaseFirstLookup = new CountDownLatch(1);
		AtomicInteger lookups = new AtomicInteger();
		String key = Integration.DSB.cacheKey();
		when(cache.getRawJson(key)).thenAnswer(invocation -> {
			return switch (lookups.getAndIncrement()) {
				case 0 -> {
					firstLookup.countDown();
					assertTrue(releaseFirstLookup.await(5, TimeUnit.SECONDS));
					yield Optional.empty();
				}
				case 1 -> Optional.of("[{}]");
				default -> throw new DataAccessResourceFailureException("database offline");
			};
		});
		FutureTask<Optional<String>> firstRead = new FutureTask<>(() -> published.read(Integration.DSB));
		Thread.ofVirtual().start(firstRead);
		try {
			assertTrue(firstLookup.await(5, TimeUnit.SECONDS));
			FutureTask<Optional<String>> secondRead = new FutureTask<>(() -> published.read(Integration.DSB));
			Thread secondReader = Thread.ofPlatform().daemon().start(secondRead);
			// A concurrent read either waits for the first lookup or races ahead of it.
			await().atMost(Duration.ofSeconds(5))
					.until(() -> secondReader.getState() == Thread.State.BLOCKED || secondRead.isDone());

			releaseFirstLookup.countDown();

			assertTrue(firstRead.get(5, TimeUnit.SECONDS).isEmpty());
			assertEquals("[{}]", secondRead.get(5, TimeUnit.SECONDS).orElseThrow());
			assertEquals("[{}]", published.read(Integration.DSB).orElseThrow());
		} finally {
			releaseFirstLookup.countDown();
		}
	}
}
