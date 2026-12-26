# Wallet service

Accounts, deposits, withdrawals, transfers and statements, in rupees. Built around one promise: money is never created, lost, or moved twice, no matter how many requests arrive at once or how often they are repeated. There is no real payment provider behind it.

```mermaid
flowchart LR
    client[Client] -->|"JWT + Idempotency-Key"| api[API]
    api --> ledger[Ledger]

    subgraph tx[One database transaction]
        direction TB
        k[1. Claim the key] --> l[2. Lock both accounts, lowest id first]
        l --> c[3. Check owner and balance]
        c --> e[4. Write two entries that add up to zero]
        e --> b[5. Update both balances]
    end

    ledger --> tx --> db[(PostgreSQL)]
```

## Run it

You need Docker with about 1 GB of free memory. Copy `.env.example` to `.env`, set both values, then:

```
docker compose up -d --build --wait
```

The API description, where you can also try requests, is at http://localhost:8090/docs.

A first transfer, in Git Bash. It needs [jq](https://jqlang.org) to pick values out of the answers.

```
API=http://localhost:8090/api
JSON="Content-Type: application/json"
LOGIN='{"username": "asha", "password": "correct horse battery"}'

curl -X POST $API/users -H "$JSON" -d "$LOGIN"
AUTH="Authorization: Bearer $(curl -s -X POST $API/tokens -H "$JSON" -d "$LOGIN" | jq -r .token)"

MAIN=$(curl -s -X POST $API/accounts -H "$AUTH" -H "$JSON" -d '{"name": "Main"}' | jq -r .id)
SAVINGS=$(curl -s -X POST $API/accounts -H "$AUTH" -H "$JSON" -d '{"name": "Savings"}' | jq -r .id)

curl -X POST $API/accounts/$MAIN/deposits -H "$AUTH" -H "$JSON" -H "Idempotency-Key: 1" -d '{"amountPaise": 50000}'
curl -X POST $API/accounts/$MAIN/transfers -H "$AUTH" -H "$JSON" -H "Idempotency-Key: 2" \
  -d "{\"toAccount\": \"$SAVINGS\", \"amountPaise\": 20000}"
curl $API/accounts/$MAIN/statement -H "$AUTH"
```

Run the transfer again: the answer is the same receipt with `"repeated": true`, and no money moves.

## API

| Request | What it does |
|---|---|
| `POST /api/users`, `POST /api/tokens` | Register, and log in for a token that lasts 15 minutes |
| `POST /api/accounts`, `GET /api/accounts`, `GET /api/accounts/{id}` | Open and see your own accounts |
| `POST /api/accounts/{id}/deposits` and `/withdrawals` | Money in and out |
| `POST /api/accounts/{id}/transfers` | To any other account |
| `GET /api/accounts/{id}/statement` | Entries with the balance after each, newest first |

The three that move money need an `Idempotency-Key` header, a new value for each new action.

## How it keeps its promise

| Risk | What prevents it |
|---|---|
| A balance that differs from the history | Entries and balances are saved in one transaction. The view `ledger_mismatches` lists differences and must stay empty. |
| Money from nowhere | Each transaction has two entries that add up to zero. The database checks this at commit. |
| Two requests spending the same money | Both accounts are locked before the balance is read. |
| Two opposite transfers blocking each other | Locks are always taken in the order of the account ids. |
| A request applied twice | The key is a primary key, saved in the same transaction as the money. A copy that arrives meanwhile waits, then gets the first receipt. |
| A balance below zero | The service checks, and a database constraint refuses it even if the service has a bug. |
| Changed history | Database triggers refuse to update or delete ledger rows. Mistakes are corrected with a new transaction. |

## Design decisions

- **Whole paise, never decimals.** A `double` cannot hold 0.10 exactly. `10.75` and `"100"` are refused, because JSON readers would otherwise turn 10.75 into 10 without a word.
- **Locks instead of "try again on conflict".** With optimistic locking, transfers on a busy account would mostly fail and repeat. With locks they wait for their turn.
- **The balance is stored, not added up each time.** A sum over the history gets slower every year. The ledger stays the truth, and the stored balance can always be checked against it.
- **The outside world is an account too.** Deposits come from it and withdrawals go to it, so every transaction has two sides. It has no stored balance, because every deposit would have to wait for that one row.
- **A refused request frees its key.** Nothing moved, so the same key works once there is enough money. Using a key again for a *different* request gets a 422.
- **"Not yours" looks like "not there".** Both are 404, so nobody can test which account numbers exist.
- **Plain SQL instead of JPA.** The locks and their order are the heart of this service, so they should be visible in the code.

## Tests

```
./mvnw test      # needs Docker, starts a real PostgreSQL
```

After each concurrency test the whole ledger is checked:

- 2,000 random transfers between 5 accounts from 32 threads
- 400 transfers in opposite directions between 2 accounts
- 100 withdrawals at once with money for 10: exactly 10 succeed
- The same transfer sent 100 times at once: it applies once, and all 100 get the same receipt

Others cover ownership, forged and expired tokens, amounts, paging, and changing the ledger directly in the database.

## Measured

On a Windows 11 PC with Docker limited to 10 GB and 14 CPUs. The load generator runs on the same machine, so treat these as a comparison, not as a capacity figure. 50 users send transfers as fast as they can for 20 seconds, and one request in ten is sent twice.

| | Transfers a second | Median | 95% under | 99% under |
|---|---|---|---|---|
| Between 1,000 accounts | 1,234 | 35 ms | 70 ms | 98 ms |
| Between 2 accounts, so everyone waits for the same rows | 343 | 129 ms | 185 ms | 224 ms |

Every repeated request got the original receipt. Afterwards the ledger held 67,406 transactions, **no account differed from it, none was below zero, and all entries added up to exactly 0**.

`bash load/run.sh` repeats this in about a minute and a half.

## Limits

- One database. That is what makes the guarantees simple, and also the limit on growth.
- A very busy account is a queue: its transfers happen one after another.
- Tokens cannot be withdrawn. A stolen one works until it expires, at most 15 minutes. All tokens are signed with one shared secret.
- There is no limit on login attempts.
- Keys are kept forever. A real service would delete them after some days.
- Deposits and withdrawals are only bookkeeping. A real payment provider would need steps for "pending" and "failed".
