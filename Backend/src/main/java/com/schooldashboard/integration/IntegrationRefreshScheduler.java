package com.schooldashboard.integration;

import java.util.concurrent.ThreadPoolExecutor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

@Configuration(proxyBeanMethods = false)
class IntegrationRefreshScheduler {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationRefreshScheduler.class);

	private final IntegrationRefreshService service;
	private final TaskExecutor executor;

	IntegrationRefreshScheduler(IntegrationRefreshService service,
			@Qualifier("integrationRefreshExecutor") TaskExecutor executor) {
		this.service = service;
		this.executor = executor;
	}

	@Bean(defaultCandidate = false)
	static ThreadPoolTaskExecutor integrationRefreshExecutor() {
		ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
		executor.setCorePoolSize(2);
		executor.setMaxPoolSize(2);
		executor.setQueueCapacity(0);
		executor.setThreadNamePrefix("integration-refresh-");
		executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
		return executor;
	}

	@Scheduled(initialDelayString = "${integrations.initial-delay-ms:10000}", fixedDelayString = "${integrations.refresh-delay-ms:300000}")
	void refresh() {
		for (Integration integration : Integration.values()) {
			try {
				executor.execute(() -> refresh(integration));
			} catch (TaskRejectedException e) {
				logger.warn("Scheduled integration refresh deferred because the workers are busy");
			}
		}
	}

	private void refresh(Integration integration) {
		try {
			service.refreshScheduled(integration);
		} catch (IntegrationFailure e) {
			switch (e.code()) {
				case SOURCE_NOT_CONFIGURED, REFRESH_BUSY, REVISION_CONFLICT -> {
					// Optional source, or another request has already handled this refresh.
				}
				default -> logger.warn("Integration refresh failed for {} ({})", integration, e.code());
			}
		}
	}
}
