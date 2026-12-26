#!/usr/bin/env bash
# Measures transfers between many accounts and between two, then checks the whole ledger.
set -euo pipefail
cd "$(dirname "$0")/.."
export MSYS_NO_PATHCONV=1   # stops Git Bash on Windows from rewriting /scripts

k6() { docker compose run --rm -T -e ACCOUNTS="$1" k6 run --quiet /scripts/transfers.js 2>&1 | grep -E 'RESULT|level=error'; }

docker compose --progress quiet up -d --wait
k6 100 >/dev/null   # warm-up
k6 1000
k6 2
docker compose exec -T db psql -U wallet -At -F ' ' <<'SQL'
select 'LEDGER transactions=' || (select count(*) from transactions)
    || ' accounts_not_matching=' || (select count(*) from ledger_mismatches)
    || ' accounts_below_zero=' || (select count(*) from accounts where balance_paise < 0)
    || ' sum_of_all_entries=' || (select sum(amount_paise) from entries);
SQL
