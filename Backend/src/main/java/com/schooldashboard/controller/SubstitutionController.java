package com.schooldashboard.controller;

import com.schooldashboard.integration.Integration;
import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationRefreshService;
import com.schooldashboard.integration.IntegrationRefreshService.Freshness;
import com.schooldashboard.integration.IntegrationRefreshService.Status;
import com.schooldashboard.integration.PublishedIntegrationData;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/substitution")
public class SubstitutionController {

	private final PublishedIntegrationData publishedData;
	private final IntegrationRefreshService integrations;

	public SubstitutionController(PublishedIntegrationData publishedData, IntegrationRefreshService integrations) {
		this.publishedData = publishedData;
		this.integrations = integrations;
	}

	@GetMapping("/plans")
	public ResponseEntity<String> getSubstitutionPlans() {
		return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON)
				.body(publishedData.read(Integration.DSB).orElse("[]"));
	}

	@GetMapping("/status")
	public ResponseEntity<Freshness> status() {
		Freshness result;
		try {
			Freshness current = integrations.freshness(Integration.DSB);
			// Public status contains operational state, not the reason a credential or
			// source failed.
			result = new Freshness(current.lastSuccessAt(), current.lastAttemptAt(), current.status(), null);
		} catch (RuntimeException e) {
			result = new Freshness(null, null, Status.FAILED, IntegrationFailure.Code.SETTINGS_UNAVAILABLE.name());
		}
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
	}
}
