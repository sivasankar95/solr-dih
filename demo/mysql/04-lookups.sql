SET NAMES utf8mb4;
INSERT INTO edition VALUES ('E42-P', 42, 'paperback'), ('E42-H', 42, 'hardback'),
  ('E43-P', 43, 'paperback'), ('E44-P', 44, 'paperback');
INSERT INTO book_genre VALUES (42, 'mystery'), (42, 'sea'), (43, 'travel'), (44, 'romance'), (44, 'sea');
INSERT INTO region VALUES (1, 'North'), (2, 'South West');
INSERT INTO branch VALUES ('LEEDS', 'Leeds Arcade', 'Leeds', 1), ('YORK', 'York Minster Yard', 'York', 1),
  ('BATH', 'Bath Riverside', 'Bath', 2);
