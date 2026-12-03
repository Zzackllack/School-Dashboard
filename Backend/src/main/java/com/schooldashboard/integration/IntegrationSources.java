package com.schooldashboard.integration;

import static com.schooldashboard.integration.IntegrationFailure.Code.SETTINGS_UNAVAILABLE;
import static com.schooldashboard.integration.IntegrationFailure.Code.SOURCE_NOT_CONFIGURED;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.schooldashboard.config.CalendarProperties;
import com.schooldashboard.integration.IntegrationStore.State;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class IntegrationSources {

	private final IntegrationStore store;
	private final IntegrationCipher cipher;
	private final ObjectMapper json;
	private final CalendarProperties calendar;
	private final DsbCredentials environmentCredentials;

	IntegrationSources(IntegrationStore store, IntegrationCipher cipher, ObjectMapper json, CalendarProperties calendar,
			@Value("${dsb.username}") String username, @Value("${dsb.password}") String password) {
		this.store = store;
		this.cipher = cipher;
		this.json = json;
		this.calendar = calendar;
		this.environmentCredentials = new DsbCredentials(username, password);
	}

	public DsbCredentials activeDsb() {
		return dsb(store.read(Integration.DSB));
	}

	DsbCredentials dsb(State state) {
		return state.envelope() == null
				? environmentDsb()
				: configuredDsb(decode(Integration.DSB, state, DsbCredentials.class));
	}

	CalendarSource calendar(State state) {
		return state.envelope() == null
				? environmentCalendarSource()
				: new CalendarSource(decode(Integration.CALENDAR, state, String.class), true);
	}

	boolean environmentConfigured(Integration integration) {
		return switch (integration) {
			case DSB -> environmentCredentials.configured();
			case CALENDAR -> !environmentCalendar().isBlank();
		};
	}

	String encrypt(Integration integration, long revision, Object payload) {
		try {
			return cipher.encrypt(integration, revision, json.writeValueAsString(payload));
		} catch (JsonProcessingException e) {
			throw new IntegrationFailure(SETTINGS_UNAVAILABLE);
		}
	}

	DsbCredentials environmentDsb() {
		return configuredDsb(environmentCredentials);
	}

	CalendarSource environmentCalendarSource() {
		String url = environmentCalendar();
		if (url.isBlank()) {
			throw new IntegrationFailure(SOURCE_NOT_CONFIGURED);
		}
		return new CalendarSource(url, false);
	}

	private DsbCredentials configuredDsb(DsbCredentials credentials) {
		if (!credentials.configured()) {
			throw new IntegrationFailure(SOURCE_NOT_CONFIGURED);
		}
		return credentials;
	}

	private String environmentCalendar() {
		String url = calendar.getIcsUrl();
		if (url == null) {
			return "";
		}
		String trimmed = url.trim();
		if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
			return trimmed.substring(1, trimmed.length() - 1).trim();
		}
		return trimmed;
	}

	private <T> T decode(Integration integration, State state, Class<T> type) {
		try {
			T source = json.readValue(cipher.decrypt(integration, state.revision(), state.envelope()), type);
			if (source != null) {
				return source;
			}
		} catch (JsonProcessingException e) {
			// A damaged secret must never fall back to a different source implicitly.
		}
		throw new IntegrationFailure(SETTINGS_UNAVAILABLE);
	}

	public record DsbCredentials(String username, String password) {
		boolean configured() {
			return username != null && !username.isBlank() && password != null && !password.isBlank();
		}

		@Override
		public String toString() {
			return "[redacted DSB credentials]";
		}
	}

	record CalendarSource(String url, boolean managed) {
		@Override
		public String toString() {
			return "[redacted calendar source]";
		}
	}
}
