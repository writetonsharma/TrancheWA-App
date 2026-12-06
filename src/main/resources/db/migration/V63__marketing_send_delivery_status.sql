-- Track what happened to each promotional send after WhatsApp accepted it, via the webhook status
-- updates matched on the message id (wamid). Older rows have no id and keep a NULL status ("Sent").
ALTER TABLE marketing_sends
    ADD COLUMN wa_message_id     VARCHAR(200),
    ADD COLUMN delivery_status   VARCHAR(20),
    ADD COLUMN failure_code      VARCHAR(20),
    ADD COLUMN status_updated_at TIMESTAMP;

CREATE INDEX idx_marketing_sends_wa_message_id ON marketing_sends (wa_message_id) WHERE wa_message_id IS NOT NULL;
