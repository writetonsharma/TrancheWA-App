package com.tranche.bakery.customer;

import java.util.Locale;

public final class Addresses {

    private Addresses() {}

    // Case, spacing and line breaks don't make a different address. Mirrored in CustomerDefaults SQL.
    public static boolean same(String a, String b) {
        return a != null && b != null && normalize(a).equals(normalize(b));
    }

    private static String normalize(String value) {
        return value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
}
