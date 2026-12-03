package com.schooldashboard.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.schooldashboard.integration.Integration;
import com.schooldashboard.integration.PublishedIntegrationData;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/calendar")
public class CalendarController {

	private final PublishedIntegrationData publishedData;
	private final ObjectMapper objectMapper;

	public CalendarController(PublishedIntegrationData publishedData, ObjectMapper objectMapper) {
		this.publishedData = publishedData;
		this.objectMapper = objectMapper;
	}

	@GetMapping("/events")
	public ResponseEntity<String> getEvents(@RequestParam(defaultValue = "5") int limit) {
		if (limit < 1 || limit > 100) {
			return ResponseEntity.badRequest().body("Limit must be between 1 and 100");
		}
		return publishedData.read(Integration.CALENDAR).map(data -> readEvents(data, limit))
				.orElseGet(this::unavailable);
	}

	private ResponseEntity<String> readEvents(String data, int limit) {
		try {
			JsonNode events = objectMapper.readTree(data);
			if (events == null || !events.isArray()) {
				return unavailable();
			}
			long now = Instant.now().toEpochMilli();
			ArrayNode result = objectMapper.createArrayNode();
			for (JsonNode event : events) {
				if (event.path("endDate").asLong(0) >= now) {
					result.add(event);
					if (result.size() == limit) {
						break;
					}
				}
			}
			return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(result.toString());
		} catch (JsonProcessingException e) {
			return unavailable();
		}
	}

	private ResponseEntity<String> unavailable() {
		return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
				.body("Calendar events are temporarily unavailable");
	}
}
