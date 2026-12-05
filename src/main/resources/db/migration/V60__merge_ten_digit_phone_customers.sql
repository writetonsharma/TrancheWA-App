-- Website login on 26-28 Oct 2026 stored Indian numbers without the 91 prefix, creating a
-- second customer row next to the WhatsApp one. Fold each into its 91-prefixed twin.
CREATE TEMP TABLE phone_dups AS
SELECT d.id AS dup_id, k.id AS keep_id
FROM customers d
JOIN customers k ON k.phone = '91' || d.phone
WHERE d.phone ~ '^[6-9][0-9]{9}$';

-- One draft per customer: the duplicate's abandoned draft must not clash with the kept one.
UPDATE orders o SET status = 'CANCELLED'
FROM phone_dups p WHERE o.customer_id = p.dup_id AND o.status = 'DRAFT';

UPDATE orders o SET customer_id = p.keep_id, conversation_id = NULL
FROM phone_dups p WHERE o.customer_id = p.dup_id;
UPDATE subscriptions s SET customer_id = p.keep_id FROM phone_dups p WHERE s.customer_id = p.dup_id;
UPDATE admin_messages m SET customer_id = p.keep_id FROM phone_dups p WHERE m.customer_id = p.dup_id;
UPDATE feedback f SET customer_id = p.keep_id FROM phone_dups p WHERE f.customer_id = p.dup_id;
UPDATE web_checkout_attempts a SET customer_id = p.keep_id FROM phone_dups p WHERE a.customer_id = p.dup_id;

-- Website-saved details on the duplicate win only when newer than the kept row's.
UPDATE customers k SET
    name = COALESCE(NULLIF(TRIM(k.name), ''), d.name),
    delivery_address = CASE WHEN d.profile_version > k.profile_version THEN d.delivery_address ELSE k.delivery_address END,
    delivery_preference = CASE WHEN d.profile_version > k.profile_version THEN d.delivery_preference ELSE k.delivery_preference END,
    loaf_preference = CASE WHEN d.profile_version > k.profile_version THEN d.loaf_preference ELSE k.loaf_preference END,
    profile_version = GREATEST(k.profile_version, d.profile_version),
    credit_balance = k.credit_balance + d.credit_balance,
    last_web_activity_at = GREATEST(k.last_web_activity_at, d.last_web_activity_at)
FROM phone_dups p JOIN customers d ON d.id = p.dup_id
WHERE k.id = p.keep_id;

DELETE FROM whatsapp_conversations c USING phone_dups p WHERE c.customer_id = p.dup_id;
-- Sessions, carts, quotes and prices cascade.
DELETE FROM customers d USING phone_dups p WHERE d.id = p.dup_id;
DROP TABLE phone_dups;

-- A lone 10-digit row is the same person's only record: give it the canonical prefix.
UPDATE customers SET phone = '91' || phone WHERE phone ~ '^[6-9][0-9]{9}$';
