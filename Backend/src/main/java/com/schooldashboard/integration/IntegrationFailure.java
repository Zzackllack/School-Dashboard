package com.schooldashboard.integration;

import org.springframework.http.HttpStatus;

public final class IntegrationFailure extends RuntimeException {
	private final Code code;

	public IntegrationFailure(Code code) {
		super(code.message());
		this.code = code;
	}

	public Code code() {
		return code;
	}

	public enum Code {
		// @formatter:off
		INVALID_REQUEST(HttpStatus.BAD_REQUEST, "Check the supplied settings."),
		REVISION_CONFLICT(HttpStatus.CONFLICT, "The settings changed. Reload before trying again."),
		REFRESH_BUSY(HttpStatus.CONFLICT, "This integration is already being checked. Try again shortly."),
		SETTINGS_DISABLED(HttpStatus.SERVICE_UNAVAILABLE, "Web-managed settings require an encryption key."),
		SETTINGS_UNAVAILABLE(HttpStatus.SERVICE_UNAVAILABLE, "Integration settings are temporarily unavailable."),
		SOURCE_NOT_CONFIGURED(HttpStatus.UNPROCESSABLE_CONTENT, "The integration source is not configured."),
		DSB_AUTH_REJECTED(HttpStatus.UNPROCESSABLE_CONTENT, "DSB rejected the credentials."),
		CALENDAR_URL_NOT_ALLOWED(HttpStatus.UNPROCESSABLE_CONTENT, "The calendar URL is not permitted."),
		INVALID_SOURCE_DATA(HttpStatus.UNPROCESSABLE_CONTENT, "The provider did not return usable data."),
		SOURCE_UNAVAILABLE(HttpStatus.BAD_GATEWAY, "The provider could not be reached or did not respond in time.");
		// @formatter:on

		private final HttpStatus httpStatus;
		private final String message;

		Code(HttpStatus httpStatus, String message) {
			this.httpStatus = httpStatus;
			this.message = message;
		}

		public HttpStatus httpStatus() {
			return httpStatus;
		}

		public String message() {
			return message;
		}
	}
}
