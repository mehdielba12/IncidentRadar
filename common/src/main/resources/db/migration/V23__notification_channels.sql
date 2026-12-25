-- Each channel of a notification is delivered and retried on its own: a broken webhook no longer holds back the
-- email, and a retry never repeats a channel that already succeeded.
ALTER TABLE notification_outbox ADD COLUMN webhook_sent_at TIMESTAMPTZ;
ALTER TABLE notification_outbox ADD COLUMN email_sent_at TIMESTAMPTZ;
