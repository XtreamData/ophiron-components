-- One round of changes for a CDC run to read ("cdc-test.sh changes"), as the user cdc. Each round makes:
--   3 transactions: a new order with 2 lines (one transaction, 3 rows); the order shipped; a price raised
--   an order moved from NO to SE (INTO a filter region = 'SE'), one moved from SE to NO (OUT of it)
--   a cancelled order deleted with its lines (if one is left), a new customer, a note's title changed (body untouched)
-- It prints what it did, so the rows the job gives can be compared.

\set ON_ERROR_STOP on
DO $$
DECLARE
  o integer;
  moved_in integer;
  moved_out integer;
  gone integer;
  c integer;
BEGIN
  INSERT INTO sales.orders (customer_id, posting_date, region, status, total)
  VALUES (1 + floor(random() * 40)::integer, current_date, 'SE', 'NEW', 0) RETURNING order_id INTO o;
  INSERT INTO sales.order_lines SELECT o, 1, 3, 2, price FROM sales.products WHERE product_id = 3;
  INSERT INTO sales.order_lines SELECT o, 2, 9, 1, price FROM sales.products WHERE product_id = 9;
  UPDATE sales.orders SET total = (SELECT sum(quantity * unit_price) FROM sales.order_lines WHERE order_id = o) WHERE order_id = o;
  RAISE NOTICE 'INSERT  sales.orders %, sales.order_lines (%, 1) and (%, 2)', o, o, o;

  SELECT min(order_id) INTO moved_in FROM sales.orders WHERE region = 'NO' AND posting_date >= '2022-01-01';
  UPDATE sales.orders SET region = 'SE' WHERE order_id = moved_in;
  RAISE NOTICE 'UPDATE  sales.orders % region NO -> SE (into a filter on region = ''SE'': INSERT)', moved_in;

  SELECT max(order_id) INTO moved_out FROM sales.orders WHERE region = 'SE' AND order_id <> o;
  UPDATE sales.orders SET region = 'NO' WHERE order_id = moved_out;
  RAISE NOTICE 'UPDATE  sales.orders % region SE -> NO (out of a filter on region = ''SE'': DELETE)', moved_out;

  SELECT min(order_id) INTO gone FROM sales.orders WHERE status = 'CANCELLED';
  IF gone IS NOT NULL THEN
    DELETE FROM sales.order_lines WHERE order_id = gone;
    DELETE FROM sales.orders WHERE order_id = gone;
    RAISE NOTICE 'DELETE  sales.orders % and its lines', gone;
  END IF;

  SELECT coalesce(max(customer_id), 0) + 1 INTO c FROM sales.customers;
  INSERT INTO sales.customers VALUES (c, 'New Customer ' || c, 'Malmo', 'SE', 'Retail');
  RAISE NOTICE 'INSERT  sales.customers %', c;

  UPDATE sales.notes SET title = title || '*' WHERE note_id = 1 + c % 10;
  RAISE NOTICE 'UPDATE  sales.notes % (title only: the large body is not sent, the job reads it by the key)', 1 + c % 10;
END $$;

-- separate transactions
UPDATE sales.orders SET status = 'SHIPPED' WHERE order_id = (SELECT min(order_id) FROM sales.orders WHERE status = 'NEW');
UPDATE sales.products SET price = price + 0.10 WHERE product_id = 1 + (SELECT count(*) FROM sales.customers)::integer % 14;
SELECT 'one round of changes made' AS done;
