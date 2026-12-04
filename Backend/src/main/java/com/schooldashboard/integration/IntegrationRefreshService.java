package com.schooldashboard.integration;

import static com.schooldashboard.integration.IntegrationFailure.Code.CALENDAR_URL_NOT_ALLOWED;
import static com.schooldashboard.integration.IntegrationFailure.Code.INVALID_SOURCE_DATA;
import static com.schooldashboard.integration.IntegrationFailure.Code.REFRESH_BUSY;
import static com.schooldashboard.integration.IntegrationFailure.Code.REVISION_CONFLICT;
import static com.schooldashboard.integration.IntegrationFailure.Code.SETTINGS_UNAVAILABLE;
import static com.schooldashboard.integration.IntegrationFailure.Code.SOURCE_UNAVAILABLE;

import com.schooldashboard.integration.IntegrationSources.CalendarSource;
import com.schooldashboard.integration.IntegrationSources.DsbCredentials;
import com.schooldashboard.integration.IntegrationStore.State;
import com.schooldashboard.service.CalendarService;
import com.schooldashboard.service.DsbClient;
import com.schooldashboard.service.SubstitutionPlanService;
import com.schooldashboard.service.SubstitutionPlanService.PreparedPlans;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class IntegrationRefreshService {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationRefreshService.class);
	private final Map<Integration, ReentrantLock> refreshLocks = new EnumMap<>(Integration.class);

	private final IntegrationStore store;
	private final IntegrationSources sources;
	private final IntegrationCipher cipher;
	private final DsbClient dsb;
	private final SubstitutionPlanService plans;
	private final ManagedCalendarFeed managedCalendar;
	private final CalendarService calendar;

	IntegrationRefreshService(IntegrationStore store, IntegrationSources sources, IntegrationCipher cipher,
			DsbClient dsb, SubstitutionPlanService plans, ManagedCalendarFeed managedCalendar,
			CalendarService calendar) {
		this.store = store;
		this.sources = sources;
		this.cipher = cipher;
		this.dsb = dsb;
		this.plans = plans;
		this.managedCalendar = managedCalendar;
		this.calendar = calendar;
		for (Integration integration : Integration.values()) {
			refreshLocks.put(integration, new ReentrantLock());
		}
	}

	public Settings settings() {
		return new Settings(settings(Integration.DSB), settings(Integration.CALENDAR), cipher.canEncrypt());
	}

	public Freshness freshness(Integration integration) {
		return freshness(store.read(integration));
	}

	void updateDsb(long revision, DsbCredentials candidate) {
		exclusive(Integration.DSB, () -> {
			checkRevision(Integration.DSB, revision);
			String envelope = sources.encrypt(Integration.DSB, revision + 1, candidate);
			publishCandidate(Integration.DSB, revision, envelope, prepareDsb(candidate));
		});
	}

	void updateCalendar(long revision, String url) {
		exclusive(Integration.CALENDAR, () -> {
			checkRevision(Integration.CALENDAR, revision);
			String envelope = sources.encrypt(Integration.CALENDAR, revision + 1, url);
			publishCandidate(Integration.CALENDAR, revision, envelope, prepareCalendar(new CalendarSource(url, true)));
		});
	}

	void restore(Integration integration, long revision) {
		exclusive(integration, () -> {
			checkRevision(integration, revision);
			Prepared prepared = switch (integration) {
				case DSB -> prepareDsb(sources.environmentDsb());
				case CALENDAR -> prepareCalendar(sources.environmentCalendarSource());
			};
			publishCandidate(integration, revision, null, prepared);
		});
	}

	void refresh(Integration integration) {
		refresh(integration, false);
	}

	void refreshScheduled(Integration integration) {
		refresh(integration, true);
	}

	private void refresh(Integration integration, boolean archive) {
		exclusive(integration, () -> {
			State state = store.read(integration);
			Prepared prepared;
			try {
				prepared = switch (integration) {
					case DSB -> prepareDsb(sources.dsb(state));
					case CALENDAR -> prepareCalendar(sources.calendar(state));
				};
			} catch (IntegrationFailure e) {
				store.failed(integration, state, e.code());
				throw e;
			}
			if (!store.publish(integration, state, prepared.data())) {
				throw new IntegrationFailure(REVISION_CONFLICT);
			}
			logger.info("Integration refresh published for {}", integration);
			if (archive && prepared.plans() != null) {
				plans.archive(prepared.plans());
			}
		});
	}

	private void publishCandidate(Integration integration, long revision, String envelope, Prepared prepared) {
		store.replace(integration, revision, envelope, prepared.data());
		logger.info("Integration settings published for {} at revision {}", integration, revision + 1);
	}

	private Prepared prepareDsb(DsbCredentials credentials) {
		PreparedPlans prepared = plans.prepare(dsb.fetchTimeTables(credentials));
		return new Prepared(prepared.plans(), prepared);
	}

	private Prepared prepareCalendar(CalendarSource source) {
		try {
			String feed = source.managed()
					? managedCalendar.fetch(source.url())
					: calendar.fetchEnvironment(source.url());
			return new Prepared(calendar.parseFeed(feed), null);
		} catch (ManagedCalendarFeed.FeedException e) {
			throw new IntegrationFailure(switch (e.reason()) {
				case INVALID_OR_DISALLOWED -> CALENDAR_URL_NOT_ALLOWED;
				case OVERSIZE -> INVALID_SOURCE_DATA;
				case UNAVAILABLE -> SOURCE_UNAVAILABLE;
			});
		}
	}

	private SettingsView settings(Integration integration) {
		State state = store.read(integration);
		Source source = state.envelope() != null
				? Source.MANAGED
				: sources.environmentConfigured(integration) ? Source.ENVIRONMENT : Source.UNCONFIGURED;
		Freshness freshness = freshness(state);
		return new SettingsView(source, state.revision(), freshness.lastSuccessAt(), freshness.lastAttemptAt(),
				freshness.status(), freshness.issue());
	}

	private Freshness freshness(State state) {
		Status status = state.issue() != null
				? Status.FAILED
				: state.lastSuccessAt() != null ? Status.HEALTHY : Status.UNKNOWN;
		return new Freshness(state.lastSuccessAt(), state.lastAttemptAt(), status, state.issue());
	}

	private void checkRevision(Integration integration, long expected) {
		if (store.read(integration).revision() != expected) {
			throw new IntegrationFailure(REVISION_CONFLICT);
		}
	}

	private void exclusive(Integration integration, Runnable action) {
		ReentrantLock lock = refreshLocks.get(integration);
		if (!lock.tryLock()) {
			throw new IntegrationFailure(REFRESH_BUSY);
		}
		try {
			action.run();
		} catch (IntegrationFailure e) {
			throw e;
		} catch (RuntimeException e) {
			logger.error("Integration operation failed for {} ({})", integration, e.getClass().getSimpleName());
			throw new IntegrationFailure(SETTINGS_UNAVAILABLE);
		} finally {
			lock.unlock();
		}
	}

	private record Prepared(Object data, PreparedPlans plans) {
	}

	enum Source {
		ENVIRONMENT, MANAGED, UNCONFIGURED
	}

	public enum Status {
		UNKNOWN, HEALTHY, FAILED
	}

	public record Freshness(Instant lastSuccessAt, Instant lastAttemptAt, Status status, String issue) {
	}

	record SettingsView(Source source, long revision, Instant lastSuccessAt, Instant lastAttemptAt, Status status,
			String issue) {
	}

	record Settings(SettingsView dsb, SettingsView calendar, boolean writesEnabled) {
	}
}
