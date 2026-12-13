package com.schooldashboard.integration;

import static com.schooldashboard.integration.IntegrationFailure.Code.SETTINGS_DISABLED;
import static com.schooldashboard.integration.IntegrationFailure.Code.SETTINGS_UNAVAILABLE;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class IntegrationCipher {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationCipher.class);
	private static final String VERSION = "v1:";
	private static final int NONCE_BYTES = 12;
	private static final int TAG_BITS = 128;

	private final SecretKey currentKey;
	private final SecretKey previousKey;
	private final SecureRandom random = new SecureRandom();

	IntegrationCipher(@Value("${integrations.encryption-key:}") String key,
			@Value("${integrations.previous-encryption-key:}") String previousKey) {
		this.currentKey = loadKey(key, "INTEGRATIONS_ENCRYPTION_KEY");
		this.previousKey = loadKey(previousKey, "INTEGRATIONS_PREVIOUS_ENCRYPTION_KEY");
	}

	boolean canEncrypt() {
		return currentKey != null;
	}

	String encrypt(Integration integration, long revision, String payload) {
		if (!canEncrypt()) {
			throw new IntegrationFailure(SETTINGS_DISABLED);
		}
		try {
			byte[] nonce = new byte[NONCE_BYTES];
			random.nextBytes(nonce);
			Cipher cipher = cipher(Cipher.ENCRYPT_MODE, currentKey, nonce, integration, revision);
			byte[] encrypted = cipher.doFinal(payload.getBytes(StandardCharsets.UTF_8));
			return VERSION + Base64.getEncoder().encodeToString(
					ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array());
		} catch (GeneralSecurityException ex) {
			throw new IntegrationFailure(SETTINGS_UNAVAILABLE);
		}
	}

	String decrypt(Integration integration, long revision, String encoded) {
		try {
			if (!encoded.startsWith(VERSION)) {
				throw new IllegalArgumentException();
			}
			byte[] bytes = Base64.getDecoder().decode(encoded.substring(VERSION.length()));
			if (bytes.length < NONCE_BYTES + TAG_BITS / Byte.SIZE) {
				throw new IllegalArgumentException();
			}
			ByteBuffer buffer = ByteBuffer.wrap(bytes);
			byte[] nonce = new byte[NONCE_BYTES];
			buffer.get(nonce);
			byte[] encrypted = new byte[buffer.remaining()];
			buffer.get(encrypted);
			for (SecretKey key : new SecretKey[]{currentKey, previousKey}) {
				if (key != null) {
					try {
						byte[] clear = cipher(Cipher.DECRYPT_MODE, key, nonce, integration, revision)
								.doFinal(encrypted);
						return new String(clear, StandardCharsets.UTF_8);
					} catch (GeneralSecurityException ex) {
						// During key rotation the previous key may still own this row.
					}
				}
			}
		} catch (IllegalArgumentException ex) {
			// Old or damaged envelopes must preserve the last published dashboard data.
		}
		throw new IntegrationFailure(SETTINGS_UNAVAILABLE);
	}

	private Cipher cipher(int operation, SecretKey key, byte[] nonce, Integration integration, long revision)
			throws GeneralSecurityException {
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(operation, key, new GCMParameterSpec(TAG_BITS, nonce));
		cipher.updateAAD((VERSION + integration.name() + ":" + revision).getBytes(StandardCharsets.UTF_8));
		return cipher;
	}

	private SecretKey loadKey(String encoded, String variable) {
		if (encoded.isBlank()) {
			return null;
		}
		try {
			byte[] key = Base64.getDecoder().decode(encoded.trim());
			if (key.length == 32) {
				return new SecretKeySpec(key, "AES");
			}
		} catch (IllegalArgumentException ex) {
			// A configuration error should leave existing snapshots available.
		}
		logger.error("Ignoring {}; expected a Base64-encoded 32-byte key", variable);
		return null;
	}
}
