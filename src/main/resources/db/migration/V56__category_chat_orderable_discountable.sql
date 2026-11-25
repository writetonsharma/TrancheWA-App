-- Website-only categories (e.g. Christmas Specials) are hidden from WhatsApp ordering,
-- and full-price categories are excluded from percent-off and batch discounts.
ALTER TABLE menu_categories ADD COLUMN chat_orderable BOOLEAN NOT NULL DEFAULT TRUE;
ALTER TABLE menu_categories ADD COLUMN discountable BOOLEAN NOT NULL DEFAULT TRUE;
