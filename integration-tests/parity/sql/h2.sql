CREATE TABLE IF NOT EXISTS owner (id INT PRIMARY KEY, name VARCHAR(50), bio CLOB);
MERGE INTO owner VALUES (10,'Asha','bio of Asha'),(20,'Ravi','bio of Ravi'),(30,'Meera',NULL);
