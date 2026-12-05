-- Commercial invoices: pay by Razorpay link (default) or by the UPI QR printed on the invoice.
ALTER TABLE orders ADD COLUMN payment_method VARCHAR(20) NOT NULL DEFAULT 'RAZORPAY';
-- Individual-seller invoices could only ever be paid by UPI QR (Razorpay settles to the Tranche account).
UPDATE orders SET payment_method = 'UPI_QR' WHERE seller_profile = 'INDIVIDUAL';
