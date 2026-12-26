package dev.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;

@WalletTest
class SecurityTests {

	@LocalServerPort
	int port;

	@LocalManagementPort
	int managementPort;

	@Test
	void accountsNeedAValidToken() throws JOSEException {
		Instant now = Instant.now();
		assertThat(statusWith(token(WalletTest.SECRET, now.plusSeconds(60)))).isEqualTo(200);

		assertThat(statusWith(null)).isEqualTo(401);
		assertThat(statusWith("nonsense")).isEqualTo(401);
		assertThat(statusWith(token("another-secret-0123456789-abcdefghijklmn", now.plusSeconds(60)))).isEqualTo(401);
		// Clocks may differ by a minute, so go well past that.
		assertThat(statusWith(token(WalletTest.SECRET, now.minusSeconds(120)))).isEqualTo(401);
		assertThat(statusWith(unsigned())).isEqualTo(401);
	}

	@Test
	void wrongPasswordAndUnknownUserLookTheSame() {
		var visitor = new Client(port, null);
		visitor.post("/api/users", """
				{"username": "asha", "password": "correct horse"}""");
		var wrong = visitor.post("/api/tokens", """
				{"username": "asha", "password": "wrong password"}""");
		var unknown = visitor.post("/api/tokens", """
				{"username": "nobody", "password": "wrong password"}""");
		assertThat(wrong.status()).isEqualTo(401);
		assertThat(unknown).isEqualTo(wrong);
	}

	@Test
	void usernameCanBeTakenOnceAndMustBeSensible() {
		var visitor = new Client(port, null);
		String ravi = """
				{"username": "ravi", "password": "correct horse"}""";
		assertThat(visitor.post("/api/users", ravi).status()).isEqualTo(201);
		assertThat(visitor.post("/api/users", ravi).status()).isEqualTo(409);
		assertThat(visitor.post("/api/users", """
				{"username": "ravi2", "password": "short"}""").status()).isEqualTo(400);
		assertThat(visitor.post("/api/users", """
				{"username": "r", "password": "correct horse"}""").status()).isEqualTo(400);
	}

	@Test
	void apiDescriptionIsPublic() {
		var visitor = new Client(port, null);
		var description = visitor.get("/v3/api-docs");
		assertThat(description.status()).isEqualTo(200);
		assertThat(description.body()).contains("/api/accounts/{id}/transfers", "Idempotency-Key", "bearer");
		assertThat(visitor.get("/swagger-ui/index.html").status()).isEqualTo(200);
	}

	@Test
	void healthCheckNeedsNoTokenAndIsNotPublic() {
		assertThat(new Client(managementPort, null).get("/actuator/health/readiness").status()).isEqualTo(200);
		assertThat(new Client(port, null).get("/actuator/health/readiness").status()).isEqualTo(404);
		assertThat(new Client(managementPort, null).get("/actuator/env").status()).isIn(401, 404);
	}

	@Test
	void serviceDoesNotStartWithoutAGoodSecret() {
		assertThatThrownBy(() -> new SpringApplicationBuilder(WalletServiceApplication.class)
			.run("--wallet.jwt.secret=short", "--server.port=0", "--spring.flyway.enabled=false"))
			.hasStackTraceContaining("set JWT_SECRET to at least 32 random characters");
	}

	private int statusWith(String token) {
		return new Client(port, token).get("/api/accounts").status();
	}

	private static String token(String secret, Instant expiry) throws JOSEException {
		var claims = new JWTClaimsSet.Builder().subject(UUID.randomUUID().toString())
			.expirationTime(Date.from(expiry))
			.build();
		var token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
		token.sign(new MACSigner(secret.getBytes(StandardCharsets.UTF_8)));
		return token.serialize();
	}

	/** The classic attack: a token that says it needs no signature. */
	private static String unsigned() {
		var encoder = Base64.getUrlEncoder().withoutPadding();
		return encoder.encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8)) + "."
				+ encoder.encodeToString(("{\"sub\":\"" + UUID.randomUUID() + "\"}").getBytes(StandardCharsets.UTF_8))
				+ ".";
	}

}
