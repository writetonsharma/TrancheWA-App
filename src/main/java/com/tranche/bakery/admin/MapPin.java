package com.tranche.bakery.admin;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Parses an admin-typed map pin; customers.location_lat/lng are DECIMAL(9,6). */
final class MapPin {

    private MapPin() { }

    /** Returns {lat, lng}, both null when both boxes are blank. Throws with an admin-facing message. */
    static BigDecimal[] parse(String locationLat, String locationLng) {
        String lat = blankToNull(locationLat), lng = blankToNull(locationLng);
        // Google Maps copies a pin as one "lat, lng" string.
        String pasted = lat != null && lng == null ? lat : lng != null && lat == null ? lng : null;
        if (pasted != null && pasted.split(",").length == 2) {
            lat = pasted.split(",")[0].trim();
            lng = pasted.split(",")[1].trim();
        }
        if (lat == null && lng == null) return new BigDecimal[2];
        if (lat == null || lng == null) {
            throw new IllegalArgumentException("Enter both latitude and longitude, or leave both blank. Nothing was saved.");
        }
        return new BigDecimal[] { coordinate(lat, 90), coordinate(lng, 180) };
    }

    private static BigDecimal coordinate(String value, int limit) {
        try {
            BigDecimal parsed = new BigDecimal(value).setScale(6, RoundingMode.HALF_UP);
            if (parsed.abs().compareTo(BigDecimal.valueOf(limit)) <= 0) return parsed;
        } catch (NumberFormatException ignored) {
            // fall through to the message below
        }
        throw new IllegalArgumentException("Couldn't read the map pin \"" + value
                + "\". Use decimal numbers like 28.459497 and 77.026638 (in Google Maps, long-press the spot and copy them). Nothing was saved.");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
