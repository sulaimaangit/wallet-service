package dev.wallet.account;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import dev.wallet.Client;
import dev.wallet.Client.Answer;
import dev.wallet.WalletTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

/** Many requests at the same time. After every test the ledger is checked as a whole. */
@WalletTest
class ConcurrencyTests {

	private static final int THREADS = 32;

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	Client user;

	@BeforeEach
	void logIn() {
		user = Client.newUser(port);
	}

	@AfterEach
	void ledgerIsCorrect() {
		assertThat(jdbc.queryForList("select * from ledger_mismatches")).isEmpty();
		assertThat(jdbc.queryForObject("select sum(amount_paise) from entries", Long.class)).isZero();
		assertThat(jdbc.queryForObject("select count(*) from accounts where balance_paise < 0", Integer.class)).isZero();
		// Each entry must continue from the one before it, or two moves used the same balance.
		assertThat(jdbc.queryForObject("""
				select count(*) from (
				    select balance_after_paise - amount_paise as before,
				           lag(balance_after_paise, 1, 0) over (partition by account_id order by id) as previous
				    from entries where balance_after_paise is not null
				) as steps where before <> previous""", Integer.class)).isZero();
	}

	@Test
	void randomTransfersNeitherCreateNorLoseMoney() throws Exception {
		List<UUID> accounts = IntStream.range(0, 5).mapToObj(i -> user.openAccount(10_000)).toList();
		var random = new Random(42);
		List<Callable<Answer>> transfers = new ArrayList<>();
		for (int i = 0; i < 2000; i++) {
			int from = random.nextInt(5);
			int to = (from + 1 + random.nextInt(4)) % 5;
			long paise = 1 + random.nextInt(5000);
			transfers.add(() -> user.transfer(accounts.get(from), accounts.get(to), Client.newKey(), paise));
		}

		List<Answer> answers = atTheSameTime(transfers);

		assertThat(answers).extracting(Answer::status).containsOnly(201, 422);
		assertThat(accounts.stream().mapToLong(user::balance).sum()).isEqualTo(50_000);
		long moved = answers.stream().filter(answer -> answer.status() == 201).count();
		assertThat(jdbc.queryForObject("""
				select count(distinct t.id) from transactions t join entries e on e.transaction_id = t.id
				where t.type = 'TRANSFER' and e.account_id = any (?)""", Long.class,
				(Object) accounts.toArray(UUID[]::new))).isEqualTo(moved);
	}

	@Test
	void oppositeTransfersDoNotBlockEachOther() throws Exception {
		UUID one = user.openAccount(1_000_000);
		UUID two = user.openAccount(1_000_000);
		List<Callable<Answer>> transfers = new ArrayList<>();
		for (int i = 0; i < 400; i++) {
			boolean there = i % 2 == 0;
			transfers.add(() -> user.transfer(there ? one : two, there ? two : one, Client.newKey(), 100));
		}

		assertThat(atTheSameTime(transfers)).extracting(Answer::status).containsOnly(201);
		assertThat(user.balance(one)).isEqualTo(1_000_000);
	}

	@Test
	void theSameMoneyCannotBeSpentTwice() throws Exception {
		UUID account = user.openAccount(1000);
		Callable<Answer> withdrawal = () -> user.move(account + "/withdrawals", Client.newKey(), 100);

		List<Answer> answers = atTheSameTime(times(100, withdrawal));

		assertThat(answers).filteredOn(answer -> answer.status() == 201).hasSize(10);
		assertThat(answers).filteredOn(answer -> answer.status() == 422).hasSize(90);
		assertThat(user.balance(account)).isZero();
	}

	@Test
	void theSameRequestSentManyTimesAtOnceMovesMoneyOnce() throws Exception {
		UUID from = user.openAccount(1000);
		UUID to = user.openAccount(0);
		String key = Client.newKey();

		List<Answer> answers = atTheSameTime(times(100, () -> user.transfer(from, to, key, 300)));

		assertThat(answers).extracting(Answer::status).containsOnly(201);
		assertThat(answers).extracting(answer -> answer.<String>read("$.transactionId")).containsOnly(
				answers.getFirst().<String>read("$.transactionId"));
		assertThat(answers).filteredOn(answer -> !answer.<Boolean>read("$.repeated")).hasSize(1);
		assertThat(user.balance(from)).isEqualTo(700);
		assertThat(user.balance(to)).isEqualTo(300);
	}

	private static <T> List<T> times(int count, T value) {
		return IntStream.range(0, count).mapToObj(i -> value).toList();
	}

	private static List<Answer> atTheSameTime(List<Callable<Answer>> requests)
			throws InterruptedException, ExecutionException {
		try (var threads = Executors.newFixedThreadPool(THREADS)) {
			List<Answer> answers = new ArrayList<>();
			for (var answer : threads.invokeAll(requests)) {
				answers.add(answer.get());
			}
			return answers;
		}
	}

}
