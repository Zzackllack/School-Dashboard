package com.schooldashboard.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.schooldashboard.integration.IntegrationFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DsbDetailUrlPolicyTest {

	private final DsbDetailUrlPolicy policy = new DsbDetailUrlPolicy("school-cdn.test");

	@Test
	void acceptsProviderHttpsAndExplicitAdditionalHosts() {
		assertDoesNotThrow(() -> policy.requireProviderUrl("https://www.dsbmobile.de/plan.htm"));
		assertDoesNotThrow(() -> policy.requireProviderUrl("https://school-cdn.test:443/plan.htm?token=fixture"));
	}

	@Test
	void rejectsUserInfoOnOtherwiseApprovedHost() {
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, assertThrows(IntegrationFailure.class,
				() -> policy.requireProviderUrl("https://user:pass@www.dsbmobile.de/plan.htm")).code());
	}

	@Test
	void rejectsFragmentOnOtherwiseApprovedHost() {
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA, assertThrows(IntegrationFailure.class,
				() -> policy.requireProviderUrl("https://www.dsbmobile.de/plan.htm#section")).code());
	}

	@ParameterizedTest
	@ValueSource(strings = {"http://www.dsbmobile.de/plan.htm", "https://127.0.0.1/plan.htm",
			"https://www.dsbmobile.de.evil.test/plan.htm", "https://www.dsbmobile.de@evil.test/plan.htm",
			"https://www.dsbmobile.de:8443/plan.htm", "https://nested.school-cdn.test/plan.htm"})
	void rejectsUnexpectedTargets(String url) {
		assertEquals(IntegrationFailure.Code.INVALID_SOURCE_DATA,
				assertThrows(IntegrationFailure.class, () -> policy.requireProviderUrl(url)).code());
	}
}
