#!/bin/bash
# Fills MySQL with BOOKS books, one Solr document each. Every author, illustrator and narrator has
# about 20 books; their IDs start at 10000001, 20000001 and 30000001. The rows are the same on every run.
set -euo pipefail
sql() { mysql -N -hmysql -useeder shop --default-character-set=utf8mb4 "$@"; }

if [ -n "$(sql -e "SHOW TABLES LIKE 'seed_done'")" ]; then
  echo "Already loaded: $(sql -e 'SELECT books FROM seed_done') books"
  exit 0
fi
start=$(date +%s)
sql -e 'TRUNCATE book; TRUNCATE person'
step=10000
people=$((BOOKS / 20))
for ((from = 1; from <= BOOKS; from += step)); do
  to=$((from + step - 1 < BOOKS ? from + step - 1 : BOOKS))
  numbers="WITH RECURSIVE n (n) AS (SELECT $from UNION ALL SELECT n + 1 FROM n WHERE n < $to)"
  time="'2026-01-01' + INTERVAL n % 86400 SECOND"
  sql <<SQL
SET SESSION cte_max_recursion_depth = $step;
INSERT INTO book $numbers
  SELECT n, CONCAT(ELT(n % 4 + 1, 'Stories', 'कहानियाँ', 'Café tales', '物語'), ' ', n),
         CONCAT('book-', n), 1, n * 7919 % 100000,
         IF(n % 50 = 0, NULL, 10000001 + n % $people),
         IF(n % 20 = 0, NULL, 20000001 + n % $people),
         IF(n % 10 = 0, NULL, 30000001 + n % $people), $time FROM n;
INSERT INTO person $numbers -- some people are not listed, so their names are left out
  SELECT role * 10000000 + n, CONCAT(ELT(role, 'Author ', 'Illustrator ', 'Narrator '), n),
         n % ELT(role, 7, 5, 3) > 0, $time
    FROM n, (SELECT 1 AS role UNION SELECT 2 UNION SELECT 3) r WHERE n <= $people;
SQL
  ((to % 1000000)) || echo "$to of $BOOKS books"
done
# What sales.csv refers to: two editions of each of the first 25000 books, and 500 branches.
sql <<SQL
SET SESSION cte_max_recursion_depth = 25000;
TRUNCATE edition; TRUNCATE book_genre; TRUNCATE region; TRUNCATE branch;
INSERT INTO edition
  SELECT CONCAT('E', id, '-P'), id, 'paperback' FROM book WHERE id <= 25000
  UNION ALL SELECT CONCAT('E', id, '-H'), id, 'hardback' FROM book WHERE id <= 25000;
INSERT INTO book_genre -- one, two or three for each book
  SELECT b.id, ELT((b.id + g.n * 5) % 12 + 1, 'art', 'biography', 'comedy', 'cooking', 'fantasy',
                   'history', 'mystery', 'nature', 'poetry', 'romance', 'science', 'travel')
    FROM book b JOIN (SELECT 0 AS n UNION SELECT 1 UNION SELECT 2) g ON g.n <= b.id % 3
   WHERE b.id <= 25000;
INSERT INTO region VALUES (1, 'North'), (2, 'East'), (3, 'South'), (4, 'West'), (5, 'Islands');
INSERT INTO branch WITH RECURSIVE n (n) AS (SELECT 1 UNION ALL SELECT n + 1 FROM n WHERE n < 500)
  SELECT CONCAT('B', n), CONCAT('Bookshop ', n), CONCAT('City ', n % 80 + 1), n % 5 + 1 FROM n;
SQL
sql -e "ANALYZE TABLE book, person; CREATE TABLE seed_done AS
  SELECT $BOOKS AS books, $(($(date +%s) - start)) AS seconds"
echo "Loaded $BOOKS books and $((people * 3)) people in $(sql -e 'SELECT seconds FROM seed_done') seconds"
