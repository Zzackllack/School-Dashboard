package com.schooldashboard.migration;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;

class IntegrationSettingsMigrationTest {

	private static final String URL = "jdbc:h2:mem:integration-settings-migration-" + UUID.randomUUID()
			+ ";DB_CLOSE_DELAY=-1";
	private static final String USER = "sa";
	private static final String PASSWORD = "";

	@Test
	void v15RoleSeedIsIdempotentWhenTheRoleAlreadyExists() throws Exception {
		// Stop before V15 so the role can be provisioned by hand first.
		Flyway.configure().dataSource(URL, USER, PASSWORD).locations("classpath:db/migration/h2")
				.target(MigrationVersion.fromVersion("13")).load().migrate();
		try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
				Statement statement = connection.createStatement()) {
			statement.executeUpdate("INSERT INTO app_role (name) VALUES ('ROLE_INTEGRATIONS_ADMIN')");
		}

		assertDoesNotThrow(() -> Flyway.configure().dataSource(URL, USER, PASSWORD)
				.locations("classpath:db/migration/h2").load().migrate());

		try (Connection connection = DriverManager.getConnection(URL, USER, PASSWORD);
				Statement statement = connection.createStatement();
				ResultSet result = statement
						.executeQuery("SELECT COUNT(*) FROM app_role WHERE name = 'ROLE_INTEGRATIONS_ADMIN'")) {
			result.next();
			assertEquals(1, result.getInt(1));
		}
	}
}
