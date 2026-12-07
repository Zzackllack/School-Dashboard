package com.schooldashboard.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class IntegrationCipherTest {

	@Test
	void authenticatesTheIntegrationAndRevisionAndRandomizesEachEnvelope() {
		IntegrationCipher cipher = new IntegrationCipher(key((byte) 1), "");
		String clear = "fixture payload";
		String encrypted = cipher.encrypt(Integration.DSB, 8, clear);

		assertFalse(encrypted.contains(clear));
		assertNotEquals(encrypted, cipher.encrypt(Integration.DSB, 8, clear));
		assertEquals(clear, cipher.decrypt(Integration.DSB, 8, encrypted));
		assertThrows(IntegrationFailure.class, () -> cipher.decrypt(Integration.CALENDAR, 8, encrypted));
		assertThrows(IntegrationFailure.class, () -> cipher.decrypt(Integration.DSB, 9, encrypted));

		byte[] tampered = Base64.getDecoder().decode(encrypted.substring(3));
		tampered[tampered.length - 1] ^= 1;
		assertThrows(IntegrationFailure.class,
				() -> cipher.decrypt(Integration.DSB, 8, "v1:" + Base64.getEncoder().encodeToString(tampered)));
	}

	@Test
	void readsPreviousEnvelopesDuringRotationAndWritesOnlyWithTheCurrentKey() {
		IntegrationCipher old = new IntegrationCipher(key((byte) 2), "");
		IntegrationCipher rotating = new IntegrationCipher(key((byte) 3), key((byte) 2));
		assertEquals("old", rotating.decrypt(Integration.CALENDAR, 1, old.encrypt(Integration.CALENDAR, 1, "old")));
		assertThrows(IntegrationFailure.class,
				() -> old.decrypt(Integration.CALENDAR, 2, rotating.encrypt(Integration.CALENDAR, 2, "new")));
		assertTrue(rotating.canEncrypt());
		assertFalse(new IntegrationCipher("bad-key", "").canEncrypt());
	}

	static String key(byte value) {
		byte[] bytes = new byte[32];
		Arrays.fill(bytes, value);
		return Base64.getEncoder().encodeToString(bytes);
	}
}
