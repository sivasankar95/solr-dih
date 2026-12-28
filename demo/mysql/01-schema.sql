-- A small book catalogue. A person can write, illustrate or narrate any number of books.
CREATE TABLE person (
  id         INT PRIMARY KEY,
  name       VARCHAR(255) NOT NULL,
  listed     TINYINT NOT NULL,
  updated_at DATETIME NOT NULL,
  KEY idx_updated (updated_at, id)
) CHARACTER SET utf8mb4;
CREATE TABLE book (
  id             INT PRIMARY KEY,
  title          VARCHAR(255) NOT NULL,
  slug           VARCHAR(255) NOT NULL,
  in_print       TINYINT NOT NULL,
  copies_sold    INT NOT NULL DEFAULT 0,
  author_id      INT NULL,
  illustrator_id INT NULL,
  narrator_id    INT NULL,
  updated_at     DATETIME NOT NULL,
  KEY idx_updated (updated_at, id),
  KEY idx_author (author_id),
  KEY idx_illustrator (illustrator_id),
  KEY idx_narrator (narrator_id)
) CHARACTER SET utf8mb4;
-- What the import of sales.csv looks up.
CREATE TABLE edition (
  code    VARCHAR(20) PRIMARY KEY,
  book_id INT NOT NULL,
  format  VARCHAR(20) NOT NULL
) CHARACTER SET utf8mb4;
CREATE TABLE book_genre (
  book_id INT NOT NULL,
  genre   VARCHAR(40) NOT NULL,
  PRIMARY KEY (book_id, genre)
) CHARACTER SET utf8mb4;
CREATE TABLE region (
  id   INT PRIMARY KEY,
  name VARCHAR(40) NOT NULL
) CHARACTER SET utf8mb4;
CREATE TABLE branch (
  code      VARCHAR(20) PRIMARY KEY,
  name      VARCHAR(80) NOT NULL,
  city      VARCHAR(40) NOT NULL,
  region_id INT NOT NULL
) CHARACTER SET utf8mb4;
