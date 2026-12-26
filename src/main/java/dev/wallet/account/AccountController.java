package dev.wallet.account;

import java.util.List;
import java.util.UUID;

import dev.wallet.ApiException;
import dev.wallet.account.Ledger.Receipt;
import dev.wallet.account.Ledger.StatementLine;
import dev.wallet.account.Ledger.Type;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Everything here works only on accounts of the user named in the token. */
@RestController
@RequestMapping("/api/accounts")
@SecurityRequirement(name = "token")
class AccountController {

	/** 1 crore rupees in one request. Also keeps sums far away from the limit of a long. */
	private static final long LARGEST_AMOUNT = 1_000_000_000;

	private static final String KEY = "Idempotency-Key";

	private final JdbcClient jdbc;

	private final Ledger ledger;

	AccountController(JdbcClient jdbc, Ledger ledger) {
		this.jdbc = jdbc;
		this.ledger = ledger;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	AccountView open(@AuthenticationPrincipal Jwt token, @Valid @RequestBody NewAccount request) {
		return AccountView.of(jdbc
			.sql("insert into accounts (owner_id, name, balance_paise) values (?, ?, 0) returning *")
			.params(user(token), request.name())
			.query(Account.class)
			.single());
	}

	@GetMapping
	List<AccountView> list(@AuthenticationPrincipal Jwt token) {
		return jdbc.sql("select * from accounts where owner_id = ? order by created_at, id")
			.param(user(token))
			.query(Account.class)
			.stream()
			.map(AccountView::of)
			.toList();
	}

	@GetMapping("/{id}")
	AccountView find(@AuthenticationPrincipal Jwt token, @PathVariable UUID id) {
		return jdbc.sql("select * from accounts where id = ? and owner_id = ?")
			.params(id, user(token))
			.query(Account.class)
			.optional()
			.map(AccountView::of)
			.orElseThrow(() -> ApiException.notFound("You have no account " + id));
	}

	@Operation(summary = "Entries, newest first. For the next page, send the last entryId as 'before'.")
	@GetMapping("/{id}/statement")
	List<StatementLine> statement(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
			@RequestParam(required = false) Long before, @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
		find(token, id);
		return ledger.statement(id, before, limit);
	}

	@PostMapping("/{id}/deposits")
	@ResponseStatus(HttpStatus.CREATED)
	Receipt deposit(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
			@RequestHeader(KEY) @NotBlank @Size(max = 80) String key, @Valid @RequestBody Amount request) {
		return ledger.move(user(token), key, Type.DEPOSIT, Ledger.OUTSIDE_WORLD, id, request.amountPaise());
	}

	@PostMapping("/{id}/withdrawals")
	@ResponseStatus(HttpStatus.CREATED)
	Receipt withdraw(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
			@RequestHeader(KEY) @NotBlank @Size(max = 80) String key, @Valid @RequestBody Amount request) {
		return ledger.move(user(token), key, Type.WITHDRAWAL, id, Ledger.OUTSIDE_WORLD, request.amountPaise());
	}

	@Operation(summary = "Moves money to any other account, also one of another user")
	@PostMapping("/{id}/transfers")
	@ResponseStatus(HttpStatus.CREATED)
	Receipt transfer(@AuthenticationPrincipal Jwt token, @PathVariable UUID id,
			@RequestHeader(KEY) @NotBlank @Size(max = 80) String key, @Valid @RequestBody Transfer request) {
		if (id.equals(request.toAccount())) {
			throw ApiException.badRequest("An account cannot transfer to itself");
		}
		return ledger.move(user(token), key, Type.TRANSFER, id, request.toAccount(), request.amountPaise());
	}

	private static UUID user(Jwt token) {
		return UUID.fromString(token.getSubject());
	}

	record NewAccount(@NotBlank @Size(max = 60) String name) {
	}

	record Amount(@NotNull @Min(1) @Max(LARGEST_AMOUNT) Long amountPaise) {
	}

	record Transfer(@NotNull UUID toAccount, @NotNull @Min(1) @Max(LARGEST_AMOUNT) Long amountPaise) {
	}

	record AccountView(UUID id, String name, long balancePaise) {

		static AccountView of(Account account) {
			return new AccountView(account.id(), account.name(), account.balancePaise());
		}

	}

}
