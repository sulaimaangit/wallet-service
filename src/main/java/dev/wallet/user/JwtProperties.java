package dev.wallet.user;

import java.time.Duration;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** There is no default secret, so the service refuses to start until one is set. */
@Validated
@ConfigurationProperties("wallet.jwt")
record JwtProperties(
		@NotNull @Size(min = 32, message = "set JWT_SECRET to at least 32 random characters") String secret,
		@NotNull Duration lifetime) {

	@Override
	public String toString() {
		return "JwtProperties[lifetime=" + lifetime + "]";   // never print the secret
	}

}
