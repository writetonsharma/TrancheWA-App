-- When a Razorpay payment link stops accepting payment, so an invoice can print "valid until".
ALTER TABLE payments ADD COLUMN gateway_link_expires_at TIMESTAMP;
