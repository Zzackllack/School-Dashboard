package com.schooldashboard.integration;

import static com.schooldashboard.integration.IntegrationFailure.Code.REVISION_CONFLICT;

import com.schooldashboard.display.service.AdminAuditLogService;
import com.schooldashboard.service.ApiResponseCacheService;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class IntegrationStore {

	private final JdbcTemplate jdbc;
	private final ApiResponseCacheService cache;
	private final AdminAuditLogService audit;

	IntegrationStore(JdbcTemplate jdbc, ApiResponseCacheService cache, AdminAuditLogService audit) {
		this.jdbc = jdbc;
		this.cache = cache;
		this.audit = audit;
	}

	State read(Integration integration) {
		return jdbc.queryForObject("""
				SELECT revision, refresh_version, secret_payload, last_success_at, last_attempt_at, last_issue
				FROM integration_settings WHERE integration = ?
				""",
				(rs, row) -> new State(rs.getLong("revision"), rs.getLong("refresh_version"),
						rs.getString("secret_payload"), instant(rs.getObject("last_success_at", OffsetDateTime.class)),
						instant(rs.getObject("last_attempt_at", OffsetDateTime.class)), rs.getString("last_issue")),
				integration.name());
	}

	@Transactional
	public void replace(Integration integration, long revision, String envelope, Object snapshot) {
		OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
		int replaced = jdbc.update("""
				UPDATE integration_settings
				SET revision = revision + 1, refresh_version = refresh_version + 1, secret_payload = ?,
				    last_success_at = ?, last_attempt_at = ?, last_issue = NULL
				WHERE integration = ? AND revision = ?
				""", envelope, now, now, integration.name(), revision);
		if (replaced != 1) {
			throw new IntegrationFailure(REVISION_CONFLICT);
		}
		cache.storeRequired(integration.cacheKey(), snapshot);
		audit.logCurrentAdmin(envelope == null ? "INTEGRATION_ENVIRONMENT_RESTORED" : "INTEGRATION_UPDATED",
				"integration", integration.name(), Map.of("revision", revision + 1));
	}

	@Transactional
	public boolean publish(Integration integration, State expected, Object snapshot) {
		OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
		int updated = jdbc.update("""
				UPDATE integration_settings
				SET refresh_version = refresh_version + 1, last_success_at = ?, last_attempt_at = ?, last_issue = NULL
				WHERE integration = ? AND revision = ? AND refresh_version = ?
				""", now, now, integration.name(), expected.revision(), expected.refreshVersion());
		if (updated != 1) {
			return false;
		}
		cache.storeRequired(integration.cacheKey(), snapshot);
		return true;
	}

	void failed(Integration integration, State expected, IntegrationFailure.Code issue) {
		jdbc.update("""
				UPDATE integration_settings
				SET refresh_version = refresh_version + 1, last_attempt_at = ?, last_issue = ?
				WHERE integration = ? AND revision = ? AND refresh_version = ?
				""", OffsetDateTime.now(ZoneOffset.UTC), issue.name(), integration.name(), expected.revision(),
				expected.refreshVersion());
	}

	private static Instant instant(OffsetDateTime value) {
		return value == null ? null : value.toInstant();
	}

	record State(long revision, long refreshVersion, String envelope, Instant lastSuccessAt, Instant lastAttemptAt,
			String issue) {
		@Override
		public String toString() {
			return "Integration state at revision " + revision;
		}
	}
}
