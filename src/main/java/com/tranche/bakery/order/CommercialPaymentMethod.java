package com.tranche.bakery.order;

/** How an unpaid commercial invoice asks to be paid: a Razorpay link (default) or the UPI QR printed on it. */
public enum CommercialPaymentMethod {
    RAZORPAY,
    UPI_QR
}
