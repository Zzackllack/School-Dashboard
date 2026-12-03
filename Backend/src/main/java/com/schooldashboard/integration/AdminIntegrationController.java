package com.schooldashboard.integration;

import com.schooldashboard.integration.IntegrationFailure.Code;
import com.schooldashboard.integration.IntegrationRefreshService.Settings;
import com.schooldashboard.integration.IntegrationSources.DsbCredentials;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/integrations")
public class AdminIntegrationController {

	private static final Logger logger = LoggerFactory.getLogger(AdminIntegrationController.class);
	private final IntegrationRefreshService service;

	public AdminIntegrationController(IntegrationRefreshService service) {
		this.service = service;
	}

	@GetMapping
	ResponseEntity<Settings> settings() {
		return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.settings());
	}

	@PutMapping("/dsb")
	ResponseEntity<Settings> updateDsb(@Valid @RequestBody DsbUpdate request) {
		service.updateDsb(request.revision(), new DsbCredentials(request.username().trim(), request.password()));
		return settings();
	}

	@PutMapping("/calendar")
	ResponseEntity<Settings> updateCalendar(@Valid @RequestBody CalendarUpdate request) {
		service.updateCalendar(request.revision(), request.url().trim());
		return settings();
	}

	@PostMapping("/{source}/restore")
	ResponseEntity<Settings> restore(@PathVariable String source, @Valid @RequestBody Restore request) {
		service.restore(integration(source), request.revision());
		return settings();
	}

	@PostMapping("/{source}/refresh")
	ResponseEntity<Settings> refresh(@PathVariable String source) {
		service.refresh(integration(source));
		return settings();
	}

	@ExceptionHandler(IntegrationFailure.class)
	ResponseEntity<Problem> failure(IntegrationFailure e) {
		return problem(e.code());
	}

	@ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class})
	ResponseEntity<Problem> invalidRequest() {
		return problem(Code.INVALID_REQUEST);
	}

	@ExceptionHandler(RuntimeException.class)
	ResponseEntity<Problem> unexpectedFailure(RuntimeException e) {
		logger.error("Could not read integration settings ({})", e.getClass().getSimpleName());
		return problem(Code.SETTINGS_UNAVAILABLE);
	}

	private ResponseEntity<Problem> problem(Code code) {
		return ResponseEntity.status(code.httpStatus()).cacheControl(CacheControl.noStore())
				.body(new Problem(code.name(), code.message()));
	}

	private Integration integration(String source) {
		try {
			return Integration.valueOf(source.toUpperCase(Locale.ROOT));
		} catch (IllegalArgumentException ex) {
			throw new IntegrationFailure(Code.INVALID_REQUEST);
		}
	}

	private record Problem(String code, String message) {
	}

	record DsbUpdate(@NotNull @PositiveOrZero Long revision, @NotBlank @Size(max = 128) String username,
			@NotBlank @Size(max = 256) String password) {
		@Override
		public String toString() {
			return "[redacted DSB update]";
		}
	}

	record CalendarUpdate(@NotNull @PositiveOrZero Long revision, @NotBlank @Size(max = 4096) String url) {
		@Override
		public String toString() {
			return "[redacted calendar update]";
		}
	}

	record Restore(@NotNull @PositiveOrZero Long revision) {
	}
}
