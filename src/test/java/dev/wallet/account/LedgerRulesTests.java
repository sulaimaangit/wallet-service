package dev.wallet.account;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.UUID;

import dev.wallet.Client;
import dev.wallet.WalletTest;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Goes around the application, to show that the database itself refuses bad data. */
@WalletTest
class LedgerRulesTests {

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate transaction;

	@ParameterizedTest
	@ValueSource(strings = { "update entries set amount_paise = amount_paise * 2", "delete from entries",
			"truncate entries", "update transactions set type = 'DEPOSIT'", "delete from transactions" })
	void historyCannotBeChanged(String sql) {
		Client.newUser(port).openAccount(100);
		assertThatThrownBy(() -> jdbc.execute(sql)).rootCause().hasMessageContaining("append-only");
	}

	@Test
	void transactionMustAddUpToZero() {
		UUID account = Client.newUser(port).openAccount(100);
		assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
			UUID id = jdbc.queryForObject("insert into transactions (type) values ('TRANSFER') returning id",
					UUID.class);
			jdbc.update("insert into entries (transaction_id, account_id, amount_paise) values (?, ?, 100), (?, ?, -99)",
					id, account, id, Ledger.OUTSIDE_WORLD);
		})).rootCause().hasMessageContaining("add up to zero");
	}

	@Test
	void balanceCannotGoBelowZero() {
		UUID account = Client.newUser(port).openAccount(100);
		assertThatThrownBy(() -> jdbc.update("update accounts set balance_paise = -1 where id = ?", account))
			.rootCause()
			.hasMessageContaining("balance_not_negative");
	}

}
