package com.tranche.bakery.web.shop;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The customer's one saved set of delivery details, written from the account page and every checkout. */
@Component
public class CustomerDefaults {

    // SET expressions read the old row, so the pin survives only when the address is unchanged.
    private static final String SAVE = """
            UPDATE customers SET
              location_lat = CASE WHEN %1$s = %2$s THEN location_lat END,
              location_lng = CASE WHEN %1$s = %2$s THEN location_lng END,
              name = ?, delivery_address = ?, delivery_preference = ?, loaf_preference = ?,
              profile_version = profile_version + 1, updated_at = now()
            WHERE id = ?""".formatted(
            "btrim(regexp_replace(lower(coalesce(delivery_address, '')), '\\s+', ' ', 'g'))",
            "btrim(regexp_replace(lower(?), '\\s+', ' ', 'g'))");

    private final JdbcTemplate jdbc;

    public CustomerDefaults(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Returns false when expectedVersion no longer matches (edited elsewhere). */
    public boolean save(long customerId, long expectedVersion, String name, String address,
                        String deliveryPreference, String loafPreference) {
        return jdbc.update(SAVE + " AND profile_version = ?", address, address, name, address,
                deliveryPreference, loafPreference, customerId, expectedVersion) == 1;
    }

    public void save(long customerId, String name, String address, String deliveryPreference, String loafPreference) {
        jdbc.update(SAVE, address, address, name, address, deliveryPreference, loafPreference, customerId);
    }
}
