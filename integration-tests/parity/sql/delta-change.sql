UPDATE d_item SET title='one changed', updated=NOW() WHERE id=1;
UPDATE d_item SET active=0, updated=NOW() WHERE id=2;
INSERT INTO d_item VALUES (5,'five',10,1,NOW());
UPDATE d_owner SET name='Ravi changed', updated=NOW() WHERE id=20;
