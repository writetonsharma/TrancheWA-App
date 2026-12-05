-- One customer record. Website account details move onto customers; WhatsApp and admin read the same row.
ALTER TABLE customers
    ADD COLUMN delivery_preference varchar(20),
    ADD COLUMN loaf_preference varchar(20),
    ADD COLUMN profile_version bigint NOT NULL DEFAULT 0;

-- The website is now where customers edit their details, so its saved address and preferences win.
-- An existing name (often set by admin) is kept; pins are left untouched.
UPDATE customers c SET
    name = COALESCE(NULLIF(TRIM(c.name), ''), p.name),
    delivery_address = p.address,
    delivery_preference = p.delivery_preference,
    loaf_preference = p.loaf_preference,
    profile_version = p.version
FROM web_customer_profiles p
WHERE p.customer_id = c.id;

DROP TABLE web_customer_profiles;
