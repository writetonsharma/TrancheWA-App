package com.tranche.bakery.whatsapp;

/** A send outcome plus the WhatsApp message id (wamid) Meta returned when it accepted the message. */
public record SendResult(SendOutcome outcome, String messageId) {

    public static SendResult sent(String messageId) {
        return new SendResult(SendOutcome.SENT, messageId);
    }

    public static SendResult of(SendOutcome outcome) {
        return new SendResult(outcome, null);
    }
}
