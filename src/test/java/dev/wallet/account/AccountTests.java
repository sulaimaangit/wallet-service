package dev.wallet.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import dev.wallet.Client;
import dev.wallet.Client.Answer;
import dev.wallet.WalletTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;

@WalletTest
class AccountTests {

	@LocalServerPort
	int port;

	Client user;

	@BeforeEach
	void logIn() {
		user = Client.newUser(port);
	}

	@Test
	void moneyGoesInAcrossAndOut() {
		UUID mine = user.openAccount(0);
		var friend = Client.newUser(port);
		UUID theirs = friend.openAccount(0);

		assertThat(user.move(mine + "/deposits", "a", 50_000).<Integer>read("$.balanceAfterPaise")).isEqualTo(50_000);
		assertThat(user.transfer(mine, theirs, "b", 20_000).<Integer>read("$.balanceAfterPaise")).isEqualTo(30_000);
		assertThat(user.move(mine + "/withdrawals", "c", 30_000).<Integer>read("$.balanceAfterPaise")).isZero();
		assertThat(friend.balance(theirs)).isEqualTo(20_000);
	}

	@Test
	void statementShowsBothSidesAndPages() {
		UUID mine = user.openAccount(1000);
		UUID other = user.openAccount(0);
		user.transfer(mine, other, "t", 400);
		user.move(mine + "/withdrawals", "w", 100);

		Answer all = user.get("/api/accounts/" + mine + "/statement");
		assertThat(all.<List<Integer>>read("$[*].amountPaise")).containsExactly(-100, -400, 1000);
		assertThat(all.<List<Integer>>read("$[*].balanceAfterPaise")).containsExactly(500, 600, 1000);
		assertThat(all.<List<String>>read("$[*].otherAccount")).containsExactly(null, other.toString(), null);
		assertThat(user.get("/api/accounts/" + other + "/statement").<List<Integer>>read("$[*].amountPaise"))
			.containsExactly(400);

		Answer first = user.get("/api/accounts/" + mine + "/statement?limit=2");
		assertThat(first.<List<Integer>>read("$[*].amountPaise")).containsExactly(-100, -400);
		Answer next = user
			.get("/api/accounts/" + mine + "/statement?limit=2&before=" + first.<Integer>read("$[1].entryId"));
		assertThat(next.<List<Integer>>read("$[*].amountPaise")).containsExactly(1000);
	}

	@Test
	void repeatGetsTheOriginalReceiptEvenAfterTheBalanceChanged() {
		UUID account = user.openAccount(0);
		Answer first = user.move(account + "/deposits", "salary", 1000);
		user.move(account + "/withdrawals", "rent", 900);

		Answer repeat = user.move(account + "/deposits", "salary", 1000);
		assertThat(repeat.status()).isEqualTo(201);
		assertThat(repeat.<String>read("$.transactionId")).isEqualTo(first.read("$.transactionId"));
		assertThat(repeat.<Integer>read("$.balanceAfterPaise")).isEqualTo(1000);
		assertThat(repeat.<Boolean>read("$.repeated")).isTrue();
		assertThat(user.balance(account)).isEqualTo(100);
	}

	@Test
	void keyCannotBeReusedForSomethingElse() {
		UUID account = user.openAccount(1000);
		assertThat(user.move(account + "/deposits", "k", 100).status()).isEqualTo(201);
		assertThat(user.move(account + "/deposits", "k", 101).status()).isEqualTo(422);
		assertThat(user.move(account + "/withdrawals", "k", 100).status()).isEqualTo(422);
		assertThat(user.balance(account)).isEqualTo(1100);
	}

	@Test
	void refusedRequestLeavesItsKeyFree() {
		UUID account = user.openAccount(0);
		assertThat(user.move(account + "/withdrawals", "k", 100).status()).isEqualTo(422);
		user.move(account + "/deposits", "d", 100);
		assertThat(user.move(account + "/withdrawals", "k", 100).status()).isEqualTo(201);
	}

	@Test
	void usersDoNotShareKeys() {
		var other = Client.newUser(port);
		UUID mine = user.openAccount(0);
		UUID theirs = other.openAccount(0);
		assertThat(user.move(mine + "/deposits", "1", 100).<Boolean>read("$.repeated")).isFalse();
		assertThat(other.move(theirs + "/deposits", "1", 100).<Boolean>read("$.repeated")).isFalse();
	}

	@Test
	void nobodyCanSeeOrUseSomeoneElsesAccount() {
		UUID theirs = Client.newUser(port).openAccount(1000);
		UUID mine = user.openAccount(0);
		assertThat(user.get("/api/accounts/" + theirs).status()).isEqualTo(404);
		assertThat(user.get("/api/accounts/" + theirs + "/statement").status()).isEqualTo(404);
		assertThat(user.move(theirs + "/deposits", "1", 100).status()).isEqualTo(404);
		assertThat(user.move(theirs + "/withdrawals", "2", 100).status()).isEqualTo(404);
		assertThat(user.transfer(theirs, mine, "3", 100).status()).isEqualTo(404);
		assertThat(user.get("/api/accounts").<List<String>>read("$[*].id")).containsExactly(mine.toString());
	}

	@Test
	void transferNeedsAnotherExistingAccount() {
		UUID mine = user.openAccount(1000);
		assertThat(user.transfer(mine, mine, "1", 100).status()).isEqualTo(400);
		assertThat(user.transfer(mine, UUID.randomUUID(), "2", 100).status()).isEqualTo(404);
		assertThat(user.transfer(mine, Ledger.OUTSIDE_WORLD, "3", 100).status()).isEqualTo(404);
		assertThat(user.balance(mine)).isEqualTo(1000);
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "-1", "10.75", "1e2", "\"100\"", "null", "1000000001", "99999999999999999999" })
	void amountMustBeWholePaiseAboveZero(String amount) {
		UUID account = user.openAccount(0);
		String body = """
				{"amountPaise": %s}""".formatted(amount);
		assertThat(user.post("/api/accounts/" + account + "/deposits", body, "k").status()).isEqualTo(400);
		assertThat(user.balance(account)).isZero();
	}

	@Test
	void keyIsRequired() {
		UUID account = user.openAccount(0);
		String body = """
				{"amountPaise": 100}""";
		assertThat(user.post("/api/accounts/" + account + "/deposits", body).status()).isEqualTo(400);
		assertThat(user.post("/api/accounts/" + account + "/deposits", body, " ").status()).isEqualTo(400);
		assertThat(user.post("/api/accounts/" + account + "/deposits", body, "k".repeat(81)).status()).isEqualTo(400);
	}

}
