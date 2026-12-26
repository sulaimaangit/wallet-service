package dev.wallet.account;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import dev.wallet.ApiException;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only code that moves money. Each move is one database transaction: the idempotency key,
 * both ledger entries and both balances are saved together or not at all.
 */
@Service
class Ledger {

	enum Type {

		DEPOSIT, WITHDRAWAL, TRANSFER

	}

	static final UUID OUTSIDE_WORLD = new UUID(0, 0);

	private final JdbcClient jdbc;

	Ledger(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** @return the receipt, which is the same one when the request is a repeat */
	@Transactional
	public Receipt move(UUID userId, String key, Type type, UUID from, UUID to, long paise) {
		String request = "%s %s %s %d".formatted(type, from, to, paise);
		if (!claim(userId, key, request)) {
			return repeat(userId, key, request);
		}

		UUID own = type == Type.DEPOSIT ? to : from;
		Map<UUID, Account> accounts = lock(from, to);
		if (!accounts.containsKey(own) || !accounts.get(own).ownerId().equals(userId)) {
			// The same answer for "not yours" and "not there", so nobody can test account numbers.
			throw ApiException.notFound("You have no account " + own);
		}
		if (type == Type.TRANSFER && !accounts.containsKey(to)) {
			throw ApiException.notFound("There is no account " + to);
		}
		if (type != Type.DEPOSIT && accounts.get(from).balancePaise() < paise) {
			throw ApiException.unprocessable("The balance is too low");
		}

		UUID transaction = jdbc.sql("insert into transactions (type) values (?) returning id")
			.param(type.name())
			.query(UUID.class)
			.single();
		post(transaction, from, -paise);
		post(transaction, to, paise);
		jdbc.sql("update idempotency_keys set transaction_id = ? where user_id = ? and key = ?")
			.params(transaction, userId, key)
			.update();
		return receipt(transaction, own, false);
	}

	/**
	 * Saves the key, or returns false if it was used before. If the same request is still
	 * running, the database makes this insert wait until that one has finished. If it failed,
	 * its key is gone and this one takes over.
	 */
	private boolean claim(UUID userId, String key, String request) {
		return jdbc.sql("insert into idempotency_keys (user_id, key, request) values (?, ?, ?) on conflict do nothing")
			.params(userId, key, request)
			.update() == 1;
	}

	private Receipt repeat(UUID userId, String key, String request) {
		var earlier = jdbc.sql("select request, transaction_id from idempotency_keys where user_id = ? and key = ?")
			.params(userId, key)
			.query(EarlierRequest.class)
			.single();
		if (!earlier.request().equals(request)) {
			throw ApiException.unprocessable("This Idempotency-Key was used for a different request");
		}
		String[] parts = request.split(" ");
		UUID own = UUID.fromString(parts[0].equals(Type.DEPOSIT.name()) ? parts[2] : parts[1]);
		return receipt(earlier.transactionId(), own, true);
	}

	/**
	 * Holds the accounts until the transaction ends, so nobody else can spend the same balance.
	 * Always in the order of their ids. Two transfers in opposite directions would otherwise
	 * each hold one account and wait forever for the other.
	 */
	private Map<UUID, Account> lock(UUID first, UUID second) {
		return jdbc
			.sql("""
					select * from accounts where id in (?, ?) and owner_id is not null
					order by id for no key update""")
			.params(first, second)
			.query(Account.class)
			.stream()
			.collect(Collectors.toMap(Account::id, Function.identity()));
	}

	private void post(UUID transaction, UUID account, long paise) {
		// The outside world has no stored balance, so its "balance after" stays empty.
		jdbc.sql("""
				with updated as (
				    update accounts set balance_paise = balance_paise + :paise
				    where id = :account and owner_id is not null
				    returning balance_paise
				)
				insert into entries (transaction_id, account_id, amount_paise, balance_after_paise)
				values (:transaction, :account, :paise, (select balance_paise from updated))""")
			.param("transaction", transaction)
			.param("account", account)
			.param("paise", paise)
			.update();
	}

	private Receipt receipt(UUID transaction, UUID account, boolean repeated) {
		return jdbc.sql("""
				select t.id, t.type, abs(e.amount_paise) as amount_paise, e.balance_after_paise, t.created_at
				from transactions t join entries e on e.transaction_id = t.id
				where t.id = ? and e.account_id = ?""")
			.params(transaction, account)
			.query((row, number) -> new Receipt(row.getObject("id", UUID.class), Type.valueOf(row.getString("type")),
					row.getLong("amount_paise"), row.getLong("balance_after_paise"),
					row.getTimestamp("created_at").toInstant(), repeated))
			.single();
	}

	/** Newest first. Pages start after an entry, not at a row number, so new entries cannot shift them. */
	List<StatementLine> statement(UUID account, Long before, int limit) {
		return jdbc.sql("""
				select e.id, e.transaction_id, t.type, e.amount_paise, e.balance_after_paise,
				       other.account_id as other_account, t.created_at
				from entries e
				join transactions t on t.id = e.transaction_id
				join entries other on other.transaction_id = e.transaction_id and other.id <> e.id
				where e.account_id = :account and e.id < :before
				order by e.id desc limit :limit""")
			.param("account", account)
			.param("before", Optional.ofNullable(before).orElse(Long.MAX_VALUE))
			.param("limit", limit)
			.query((row, number) -> {
				UUID other = row.getObject("other_account", UUID.class);
				return new StatementLine(row.getLong("id"), row.getObject("transaction_id", UUID.class),
						Type.valueOf(row.getString("type")), row.getLong("amount_paise"),
						row.getLong("balance_after_paise"), other.equals(OUTSIDE_WORLD) ? null : other,
						row.getTimestamp("created_at").toInstant());
			})
			.list();
	}

	/** @param repeated true when the money had already moved and nothing was done this time */
	record Receipt(UUID transactionId, Type type, long amountPaise, long balanceAfterPaise, Instant createdAt,
			boolean repeated) {
	}

	/** @param otherAccount the other side of a transfer, or null for deposits and withdrawals */
	record StatementLine(long entryId, UUID transactionId, Type type, long amountPaise, long balanceAfterPaise,
			UUID otherAccount, Instant createdAt) {
	}

	private record EarlierRequest(String request, UUID transactionId) {
	}

}
