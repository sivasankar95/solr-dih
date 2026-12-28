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
