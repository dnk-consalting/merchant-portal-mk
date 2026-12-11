-- =====================================================================================================
-- Merchant Portal (MP) — acceptance test follow-up: ОП-01 (payer receipt) and ДН-01 (transaction card)
-- =====================================================================================================
--
-- WHERE TO RUN
--   The Merchant Portal PostgreSQL database on the TEST STAND where the acceptance tests were run
--   (the database the pbl service is connected to, DB_URL in mp.env).
--   NOT the MilliKart gateway Oracle database (schema TXPG): these tables do not exist there.
--
-- SAFETY
--   Every query below is a read-only SELECT. Nothing is written, locked or deleted.
--   The order password column (transactions.provider_password) is never selected.
--
-- WHAT WE NEED BACK
--   1. The output of each query (text or CSV), labelled with its number.
--   2. From the testers: a screenshot of the page they call the "receipt" (qəbz) for order 176604,
--      together with the FULL address (URL) shown in the browser's address bar.
--      The portal's own receipt page has an address of the form
--        https://<portal host>/api/v1/payment-links/redirect/<uuid>
--      Any other address means the payer was on a different page (for example the MilliKart page).
--
-- ORDERS IN QUESTION
--   176604 — ОП-01, paid on the MilliKart page
--   176606 — ОП-01, created via Postman (NON-PSP Ecom)
--   176615 — ДН-01, transaction card without an approval code
-- =====================================================================================================


-- -----------------------------------------------------------------------------------------------------
-- Query 0. Which database are we connected to?
-- Confirms the queries below ran against the portal database of the test stand.
-- -----------------------------------------------------------------------------------------------------
select current_database()  as database_name,
       current_user        as user_name,
       inet_server_addr()  as server_address,
       now()               as checked_at;


-- -----------------------------------------------------------------------------------------------------
-- Query 1. Do these orders exist in the portal at all?
-- No joins on purpose: a missing company or terminal link must not hide the order.
-- An order created outside the portal (Postman, MilliKart page) has no row here — that is expected.
-- -----------------------------------------------------------------------------------------------------
select provider_order_id,
       status,
       created_at,
       rid_by_merchant
  from transactions
 where provider_order_id in ('176604', '176606', '176615');


-- -----------------------------------------------------------------------------------------------------
-- Query 2. Control: the latest payments made through the portal.
-- If Query 1 is empty, this shows whether the table has data at all and which portal orders exist.
-- -----------------------------------------------------------------------------------------------------
select provider_order_id,
       status,
       created_at,
       rid_by_merchant
  from transactions
 order by created_at desc
 limit 20;


-- -----------------------------------------------------------------------------------------------------
-- Query 3. What the provider returned for these orders, and the merchant's tax ID (VÖEN).
-- These are the exact values the receipt and the transaction card are built from:
--   card_mask      -> last 4 digits on the receipt         (order.srcToken.displayName)
--   card_brand     -> payment system on the receipt        (order.srcToken.card.brand)
--   trans          -> RRN, approval code, operation time   (order.trans[])
--   last_tran      -> fallback source of RRN / approval     (order.lastTran)
--   company_tax_id -> merchant VÖEN on the receipt          (companies.tax_id)
-- Left joins: a broken terminal or company link shows up as empty columns instead of a missing row.
-- -----------------------------------------------------------------------------------------------------
select t.provider_order_id,
       t.status                                                   as portal_status,
       t.provider_response::jsonb ->> 'status'                    as provider_status,
       t.provider_response::jsonb #>> '{srcToken,displayName}'    as card_mask,
       t.provider_response::jsonb #>> '{srcToken,card,brand}'     as card_brand,
       t.provider_response::jsonb -> 'trans'                      as trans,
       t.provider_response::jsonb -> 'lastTran'                   as last_tran,
       r.id                                                       as terminal_id,
       r.terminal_rid,
       c.name                                                     as company_name,
       c.tax_id                                                   as company_tax_id
  from transactions t
  left join payment_links l on l.id = t.link_id
  left join terminals     r on r.id = l.terminal_id
  left join companies     c on c.id = r.company_id
 where t.provider_order_id in ('176604', '176606', '176615');


-- -----------------------------------------------------------------------------------------------------
-- Query 4. Merchant tax ID (VÖEN) of every company on the stand.
-- An empty tax_id means the receipt shows no merchant VÖEN line for that company's payments.
-- -----------------------------------------------------------------------------------------------------
select c.id,
       c.name,
       c.tax_id,
       count(r.id) as terminals
  from companies c
  left join terminals r on r.company_id = c.id
 group by c.id, c.name, c.tax_id
 order by c.name;
