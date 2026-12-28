#!/bin/bash
# For each book n: the book itself, and an author, an illustrator and a narrator at
# 10000000 + n, 20000000 + n and 30000000 + n. The rows are the same on every run.
set -euo pipefail
sql() { mysql -N -hmysql -useeder shop --default-character-set=utf8mb4 "$@"; }

if [ -n "$(sql -e "SHOW TABLES LIKE 'seed_done'")" ]; then
  echo "Already loaded: $(sql -e 'SELECT books FROM seed_done') books"
  exit 0
fi
start=$(date +%s)
sql -e 'TRUNCATE book; TRUNCATE person'
step=10000
for ((from = 1; from <= BOOKS; from += step)); do
  to=$((from + step - 1 < BOOKS ? from + step - 1 : BOOKS))
  numbers="WITH RECURSIVE n (n) AS (SELECT $from UNION ALL SELECT n + 1 FROM n WHERE n < $to)"
  time="'2026-01-01' + INTERVAL n % 86400 SECOND"
  sql <<SQL
SET SESSION cte_max_recursion_depth = $step;
INSERT INTO book $numbers
  SELECT n, CONCAT(ELT(n % 4 + 1, 'Stories', 'कहानियाँ', 'Café tales', '物語'), ' ', n),
         CONCAT('book-', n), 1, n * 7919 % 100000,
         IF(n % 50 = 0, NULL, 10000000 + n - (n % 1000 = 1)), -- a few books share an author
         IF(n % 20 = 0, NULL, 20000000 + n),
         IF(n % 10 = 0, NULL, 30000000 + n), $time FROM n;
INSERT INTO person $numbers
  SELECT 10000000 + n, CONCAT('Author ', n), n % 7 > 0, $time FROM n;
INSERT INTO person $numbers
  SELECT 20000000 + n, CONCAT('Illustrator ', n), n % 5 > 0, $time FROM n;
INSERT INTO person $numbers
  SELECT 30000000 + n, CONCAT('Narrator ', n), n % 3 > 0, $time FROM n;
SQL
done
sql -e "ANALYZE TABLE book, person; CREATE TABLE seed_done AS
  SELECT $BOOKS AS books, $(($(date +%s) - start)) AS seconds"
echo "Loaded $((BOOKS * 4)) rows in $(sql -e 'SELECT seconds FROM seed_done') seconds"
