package com.schooldashboard.integration;

import com.schooldashboard.service.ApiResponseCacheKeys;

public enum Integration {
	DSB(ApiResponseCacheKeys.SUBSTITUTION_PLANS), CALENDAR(ApiResponseCacheKeys.CALENDAR_EVENTS);

	private final String cacheKey;

	Integration(String cacheKey) {
		this.cacheKey = cacheKey;
	}

	public String cacheKey() {
		return cacheKey;
	}
}
