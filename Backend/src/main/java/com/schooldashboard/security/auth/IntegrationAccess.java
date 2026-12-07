package com.schooldashboard.security.auth;

import com.schooldashboard.security.repository.AppUserRepository;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.stereotype.Component;

@Component
public class IntegrationAccess implements AuthorizationManager<RequestAuthorizationContext> {

	private static final Logger logger = LoggerFactory.getLogger(IntegrationAccess.class);
	private static final Set<String> ALLOWED_ROLES = Set.of("ROLE_ADMIN", "ROLE_INTEGRATIONS_ADMIN");
	private final AppUserRepository users;

	public IntegrationAccess(AppUserRepository users) {
		this.users = users;
	}

	@Override
	public AuthorizationDecision authorize(Supplier<? extends Authentication> authentication,
			RequestAuthorizationContext context) {
		Authentication session = authentication.get();
		if (session == null || !session.isAuthenticated() || !(session.getPrincipal() instanceof AppUserPrincipal user)
				|| session.getAuthorities().stream().noneMatch(role -> ALLOWED_ROLES.contains(role.getAuthority()))) {
			return new AuthorizationDecision(false);
		}
		// Revoking a school operator or removing the role takes effect even in an
		// existing session.
		try {
			boolean active = users.findById(user.getUserId())
					.filter(account -> account.isEnabled() && !account.isLocked()).filter(account -> account.getRoles()
							.stream().anyMatch(role -> ALLOWED_ROLES.contains(role.getName())))
					.isPresent();
			return new AuthorizationDecision(active);
		} catch (DataAccessException e) {
			logger.warn("Could not verify integration administration access ({})", e.getClass().getSimpleName());
			return new AuthorizationDecision(false);
		}
	}
}
