package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import java.math.BigDecimal;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.menu.MenuCategoryRepository;
import com.tranche.bakery.menu.MenuItemRepository;

@SpringBootTest
@ActiveProfiles("test")
class AdminPricingControllerTest {

    @Autowired AdminPricingController controller;
    @Autowired CustomerRepository customerRepository;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired MenuCategoryRepository menuCategoryRepository;
    @Autowired MenuItemRepository menuItemRepository;

    @BeforeEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE TABLE customers RESTART IDENTITY CASCADE");
    }

    @Test
    void applyPreset_createsAndNormalizesNewCustomer() {
        var ra = new RedirectAttributesModelMap();
        controller.applyPreset("98118 43373", "Ravi", false, null, null, ra);

        Customer c = customerRepository.findByPhone("919811843373").orElseThrow();
        assertThat(c.getName()).isEqualTo("Ravi");
        assertThat(c.isSubscriptionEligible()).isTrue();
        assertThat(c.hasActiveOverride()).isTrue();
        assertThat(ra.getFlashAttributes().get("flash").toString()).contains("Added Ravi");
    }

    @Test
    void applyPreset_newCustomerWithoutName_isRejected() {
        var ra = new RedirectAttributesModelMap();
        controller.applyPreset("9811843399", null, false, null, null, ra);

        assertThat(customerRepository.findByPhone("919811843399")).isEmpty();
        assertThat(ra.getFlashAttributes().get("error")).isNotNull();
    }

    @Test
    void syncPreset_addsMissingRateCardPrices_keepsCustomPrices() {
        // An existing itemised F&F customer with a custom Cinnamon price and no tea cakes yet.
        Customer c = new Customer();
        c.setPhone("919820000001");
        c.setName("Old FnF");
        c.getCategoryPrices().put("Loaves", new BigDecimal("190"));
        c.getItemPrices().put("Cinnamon Rolls", new BigDecimal("250")); // custom (rate card says 290)
        customerRepository.save(c);

        controller.syncPreset(false, new RedirectAttributesModelMap());

        Customer reloaded = customerRepository.findByPhone("919820000001").orElseThrow();
        assertThat(reloaded.getItemPrices().get("Lemon Tea Cake")).isEqualByComparingTo("320");
        assertThat(reloaded.getItemPrices().get("Vanilla Tea Cake")).isEqualByComparingTo("320");
        assertThat(reloaded.getItemPrices().get("Dark Chocolate Marble Tea Cake")).isEqualByComparingTo("390");
        assertThat(reloaded.getItemPrices().get("Date & Walnut Tea Cake")).isEqualByComparingTo("390");
        assertThat(reloaded.getItemPrices().get("Cinnamon Rolls")).isEqualByComparingTo("250"); // custom kept
    }

    @Test
    void syncPreset_overwrite_resetsRateCardItemsToTheCard() {
        // A customer whose Cinnamon price is below the current rate card (290).
        Customer c = new Customer();
        c.setPhone("919820000003");
        c.setName("Raise FnF");
        c.getItemPrices().put("Cinnamon Rolls", new BigDecimal("250"));
        c.getItemPrices().put("Sourdough Special", new BigDecimal("999")); // off-card custom item
        customerRepository.save(c);

        controller.syncPreset(true, new RedirectAttributesModelMap());

        Customer reloaded = customerRepository.findByPhone("919820000003").orElseThrow();
        assertThat(reloaded.getItemPrices().get("Cinnamon Rolls")).isEqualByComparingTo("290"); // reset to card
        assertThat(reloaded.getItemPrices().get("Sourdough Special")).isEqualByComparingTo("999"); // off-card kept
    }

    @Test
    void syncPreset_allItemsFlatCustomersGetOnlyFullPriceItems() {
        Customer c = new Customer();
        c.setPhone("919820000002");
        c.setName("Flat FnF");
        c.setPricingOverride(new BigDecimal("200")); // all-items flat rate, empty maps
        customerRepository.save(c);
        Customer subscriberOnly = new Customer();
        subscriberOnly.setPhone("919820000004");
        subscriberOnly.setName("Subscriber FnF");
        subscriberOnly.setSubscriptionEligible(true);
        customerRepository.save(subscriberOnly);

        controller.syncPreset(false, new RedirectAttributesModelMap());

        Customer reloaded = customerRepository.findByPhone("919820000002").orElseThrow();
        assertThat(reloaded.getCategoryPrices()).isEmpty();
        assertThat(reloaded.getItemPrices()).containsOnlyKeys(
                "Christmas Plum Cake (Rum-Soaked)", "Christmas Plum Cake (Rum-Soaked, Large)",
                "Christmas Plum Cake (Alcohol-Free)", "Christmas Plum Cake (Alcohol-Free, Large)",
                "Orange & Cranberry Tea Cake", "Dark Chocolate Babka Loaf",
                "Cranberry & White Chocolate Cookies", "Cranberry & Almond Biscotti");
        assertThat(reloaded.getPricingOverride()).isEqualByComparingTo("200");
        assertThat(customerRepository.findByPhone("919820000004").orElseThrow().hasActiveOverride()).isFalse();
    }

    @Test
    void presetCoversEveryChristmasItemAtTenPercentOff() {
        var ra = new RedirectAttributesModelMap();
        controller.applyPreset("9820000005", "Xmas FnF", false, null, null, ra);

        Customer c = customerRepository.findByPhone("919820000005").orElseThrow();
        var christmas = menuCategoryRepository.findAllByActiveTrueOrderByDisplayOrderAsc().stream()
                .filter(cat -> cat.getName().equals("Christmas Specials")).findFirst().orElseThrow();
        var items = menuItemRepository.findAllByCategoryAndActiveTrueOrderByDisplayOrderAsc(christmas);
        assertThat(items).hasSize(8);
        for (var item : items) {
            BigDecimal tenOff = item.getPrice().multiply(new BigDecimal("0.9"));
            assertThat(c.specificUnitPriceFor(item.getName(), christmas.getName()))
                    .as(item.getName()).isEqualByComparingTo(tenOff);
        }
    }
}
