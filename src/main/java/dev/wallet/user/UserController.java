package dev.wallet.user;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import dev.wallet.ApiException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class UserController {

	private final JdbcClient jdbc;

	private final PasswordEncoder passwords;

	private final JwtEncoder tokens;

	private final JwtProperties properties;

	/** Compared against when the user does not exist, so that takes as long as a wrong password. */
	private final String nobodysHash;

	UserController(JdbcClient jdbc, PasswordEncoder passwords, JwtEncoder tokens, JwtProperties properties) {
		this.jdbc = jdbc;
		this.passwords = passwords;
		this.tokens = tokens;
		this.properties = properties;
		this.nobodysHash = passwords.encode(UUID.randomUUID().toString());
	}

	@PostMapping("/api/users")
	@ResponseStatus(HttpStatus.CREATED)
	UserView register(@Valid @RequestBody Credentials request) {
		return jdbc
			.sql("insert into users (username, password_hash) values (?, ?) on conflict do nothing returning id")
			.params(request.username(), passwords.encode(request.password()))
			.query(UUID.class)
			.optional()
			.map(id -> new UserView(id, request.username()))
			.orElseThrow(() -> ApiException.conflict("This username is taken"));
	}

	@PostMapping("/api/tokens")
	TokenView logIn(@Valid @RequestBody Credentials request) {
		Optional<User> user = jdbc.sql("select id, password_hash from users where username = ?")
			.param(request.username())
			.query(User.class)
			.optional();
		boolean matches = passwords.matches(request.password(), user.map(User::passwordHash).orElse(nobodysHash));
		if (user.isEmpty() || !matches) {
			throw ApiException.unauthorized("Wrong username or password");
		}
		Instant now = Instant.now();
		var claims = JwtClaimsSet.builder()
			.subject(user.get().id().toString())
			.issuedAt(now)
			.expiresAt(now.plus(properties.lifetime()))
			.build();
		var header = JwsHeader.with(MacAlgorithm.HS256).build();
		return new TokenView(tokens.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(),
				properties.lifetime().toSeconds());
	}

	/**
	 * bcrypt only reads the first 72 bytes of a password, so longer ones are refused. Plain
	 * ASCII keeps one character to one byte.
	 */
	record Credentials(@NotNull @Pattern(regexp = "[a-z0-9._-]{3,40}") String username,
			@NotNull @Pattern(regexp = "[ -~]{10,72}",
					message = "must be 10 to 72 letters, digits or symbols") String password) {

		@Override
		public String toString() {
			return "Credentials[username=" + username + "]";
		}

	}

	record User(UUID id, String passwordHash) {
	}

	record UserView(UUID id, String username) {
	}

	record TokenView(String token, long expiresInSeconds) {
	}

}
