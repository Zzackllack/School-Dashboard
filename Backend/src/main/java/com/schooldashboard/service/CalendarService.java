package com.schooldashboard.service;

import com.schooldashboard.integration.IntegrationFailure;
import com.schooldashboard.integration.IntegrationFailure.Code;
import com.schooldashboard.model.CalendarEvent;
import java.io.IOException;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.Temporal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fortuna.ical4j.data.CalendarBuilder;
import net.fortuna.ical4j.data.ParserException;
import net.fortuna.ical4j.model.Calendar;
import net.fortuna.ical4j.model.component.VEvent;
import net.fortuna.ical4j.model.property.Description;
import net.fortuna.ical4j.model.property.DtEnd;
import net.fortuna.ical4j.model.property.DtStart;
import net.fortuna.ical4j.model.property.Location;
import net.fortuna.ical4j.model.property.Summary;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

@Service
public class CalendarService {

	private static final int MAX_FEED_BYTES = 2 * 1024 * 1024;

	private final RestTemplate restTemplate;

	public CalendarService(RestTemplate restTemplate) {
		this.restTemplate = restTemplate;
	}

	/**
	 * The operator-provided environment URL also supports private feeds and local
	 * test servers.
	 */
	public String fetchEnvironment(String url) {
		try {
			return restTemplate.execute(URI.create(url), HttpMethod.GET, null, response -> {
				byte[] body = response.getBody().readNBytes(MAX_FEED_BYTES + 1);
				if (body.length > MAX_FEED_BYTES) {
					throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
				}
				return new String(body, StandardCharsets.UTF_8);
			});
		} catch (IntegrationFailure e) {
			throw e;
		} catch (RuntimeException e) {
			// RestTemplate exceptions may contain the full URL or an upstream response
			// body.
			throw new IntegrationFailure(Code.SOURCE_UNAVAILABLE);
		}
	}

	public List<CalendarEvent> parseFeed(String data) {
		if (data == null || data.isBlank()) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		try {
			return parseEvents(data, Instant.now());
		} catch (IOException | ParserException | RuntimeException e) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
	}

	private List<CalendarEvent> parseEvents(String icsData, Instant now) throws IOException, ParserException {
		List<CalendarEvent> parsed = new ArrayList<>();
		CalendarBuilder builder = new CalendarBuilder();
		Calendar calendar = builder.build(new StringReader(icsData));
		if (calendar.getVersion() == null) {
			throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
		}
		List<?> components = calendar.getComponents(net.fortuna.ical4j.model.Component.VEVENT);
		for (Object component : components) {
			if (!(component instanceof VEvent)) {
				continue;
			}
			VEvent event = (VEvent) component;
			DtStart<?> startProperty = event.getDateTimeStart();
			if (startProperty == null) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			Temporal startDate = startProperty.getDate();
			Temporal endDate = getEndDate(event, startDate);
			Instant startInstant = toInstant(startDate);
			Instant endInstant = toInstant(endDate);
			if (startInstant == null || endInstant == null || endInstant.isBefore(startInstant)) {
				throw new IntegrationFailure(Code.INVALID_SOURCE_DATA);
			}
			boolean allDay = isAllDay(startDate);
			if (endInstant.isBefore(now)) {
				continue;
			}

			parsed.add(new CalendarEvent(getValue(event.getSummary()), getValue(event.getDescription()),
					getValue(event.getLocation()), startInstant.toEpochMilli(), endInstant.toEpochMilli(), allDay));
		}

		parsed.sort(Comparator.comparingLong(event -> event.getStartDate()));
		return parsed;
	}

	private Temporal getEndDate(VEvent event, Temporal startDate) {
		DtEnd<?> endProperty = event.getDateTimeEnd();
		if (endProperty != null && endProperty.getDate() != null) {
			return endProperty.getDate();
		}
		return startDate;
	}

	private Instant toInstant(Temporal temporal) {
		if (temporal == null) {
			return null;
		}
		if (temporal instanceof Instant instant) {
			return instant;
		}
		if (temporal instanceof ZonedDateTime zonedDateTime) {
			return zonedDateTime.toInstant();
		}
		if (temporal instanceof OffsetDateTime offsetDateTime) {
			return offsetDateTime.toInstant();
		}
		if (temporal instanceof LocalDateTime localDateTime) {
			return localDateTime.atZone(ZoneId.systemDefault()).toInstant();
		}
		if (temporal instanceof LocalDate localDate) {
			return localDate.atStartOfDay(ZoneId.systemDefault()).toInstant();
		}
		try {
			return Instant.from(temporal);
		} catch (DateTimeException ex) {
			return null;
		}
	}

	private boolean isAllDay(Temporal startDate) {
		return startDate instanceof LocalDate;
	}

	private String getValue(Summary summary) {
		return summary == null ? "" : summary.getValue();
	}

	private String getValue(Description description) {
		return description == null ? "" : description.getValue();
	}

	private String getValue(Location location) {
		return location == null ? "" : location.getValue();
	}

}
