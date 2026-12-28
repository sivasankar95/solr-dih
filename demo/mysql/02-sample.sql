SET NAMES utf8mb4;
INSERT INTO person VALUES
  (73, 'Mira Holt', 1, '2026-01-01 00:00:00'),
  (74, 'Jonas Reed', 0, '2026-01-01 00:00:00'),
  (75, 'Léa Fontaine', 1, '2026-01-01 00:00:00');
INSERT INTO book VALUES
  -- Book 42 has all three people; its illustrator is not listed.
  (42, 'The Quiet Harbour', 'the-quiet-harbour', 1, 950, 73, 74, 75, '2026-01-01 00:00:00'),
  -- No people, and a title outside ASCII.
  (43, '山の図書館', 'mountain-library', 1, 120, NULL, NULL, NULL, '2026-01-01 00:00:00'),
  -- Has the same author as book 42.
  (44, 'Harbour Lights', 'harbour-lights', 1, 300, 73, NULL, NULL, '2026-01-01 00:00:00'),
  -- Out of print, so it must not be indexed.
  (45, 'Old Maps', 'old-maps', 0, 10, 73, NULL, NULL, '2026-01-01 00:00:00');
