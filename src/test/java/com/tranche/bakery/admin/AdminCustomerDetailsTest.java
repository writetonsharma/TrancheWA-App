package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.order.FulfillmentType;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderRepository;
import com.tranche.bakery.order.OrderStatus;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminCustomerDetailsTest {

    private static final String PHONE = "919990001234";
    private static final String ADDRESS = "House 1, Sector 15";

    @Autowired MockMvc mvc;
    @Autowired CustomerRepository customers;
    @Autowired OrderRepository orders;
    @Autowired JdbcTemplate jdbc;

    private Long id;

    @BeforeEach
    void setUp() {
        cleanup();
        Customer c = new Customer();
        c.setPhone(PHONE);
        id = customers.save(c).getId();
    }

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE phone = ?)", PHONE);
        jdbc.update("DELETE FROM customers WHERE phone = ?", PHONE);
    }

    private ResultActions save(String lat, String lng, boolean applyToUpcoming) throws Exception {
        var request = post("/admin/customers/" + id).with(user("admin").roles("ADMIN")).with(csrf())
                .param("name", "Pin Test").param("phone", PHONE).param("deliveryArea", "Sector 15")
                .param("deliveryAddress", ADDRESS).param("locationLat", lat).param("locationLng", lng);
        if (applyToUpcoming) request.param("applyToUpcoming", "true");
        return mvc.perform(request);
    }

    private ResultActions save(String lat, String lng) throws Exception {
        return save(lat, lng, false);
    }

    private Customer customer() {
        return customers.findById(id).orElseThrow();
    }

    private Order order(String address, int daysAhead, String lat, String lng) {
        Order o = new Order();
        o.setCustomer(customer());
        o.setStatus(OrderStatus.CONFIRMED);
        o.setFulfillmentType(FulfillmentType.DELIVERY);
        o.setDeliveryAddress(address);
        o.setDeliveryDate(LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(daysAhead));
        if (lat != null) {
            o.setLocationLat(new BigDecimal(lat));
            o.setLocationLng(new BigDecimal(lng));
        }
        return orders.save(o);
    }

    @Test
    void savesPinTypedIntoBothBoxes() throws Exception {
        save(" 28.45949712 ", "77.026638").andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("flash", "Customer details updated."));
        assertThat(customer().getLocationLat()).isEqualByComparingTo("28.459497");
        assertThat(customer().getLocationLng()).isEqualByComparingTo("77.026638");
    }

    @Test
    void splitsAGoogleMapsPairPastedIntoOneBox() throws Exception {
        save("28.459497, 77.026638", "").andExpect(flash().attribute("flash", "Customer details updated."));
        assertThat(customer().getLocationLat()).isEqualByComparingTo("28.459497");
        assertThat(customer().getLocationLng()).isEqualByComparingTo("77.026638");
    }

    @Test
    void rejectsOutOfRangeOrUnreadablePinWithoutSavingOrCrashing() throws Exception {
        save("28.459497", "77.026638");
        save("282712.3", "770227.1").andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("error", Matchers.containsString("Couldn't read the map pin")));
        save("28°27'34\"N", "77.02").andExpect(flash().attribute("error", Matchers.containsString("Nothing was saved")));
        save("28.4", "").andExpect(flash().attribute("error", Matchers.containsString("both latitude and longitude")));
        assertThat(customer().getLocationLat()).isEqualByComparingTo("28.459497");
    }

    @Test
    void blankBoxesClearThePin() throws Exception {
        save("28.459497", "77.026638");
        save("", "").andExpect(flash().attribute("flash", "Customer details updated."));
        assertThat(customer().getLocationLat()).isNull();
        assertThat(customer().getLocationLng()).isNull();
    }

    @Test
    void appliesPinToUpcomingOrdersAtTheSavedAddressOnly() throws Exception {
        Order sameAddressOldPin = order(ADDRESS, 1, "28.000000", "77.000000");
        Order sameAddressNoPin = order("house 1,   SECTOR 15", 2, null, null);
        Order otherAddress = order("Office, Sector 44", 3, "28.100000", "77.100000");
        Order past = order(ADDRESS, -2, "28.000000", "77.000000");

        save("28.453417", "77.040861", true).andExpect(flash().attribute("flash",
                "Customer details updated. Pin applied to 2 upcoming orders."
                        + " 1 upcoming order goes to a different address and kept its own pin."));

        assertThat(orders.findById(sameAddressOldPin.getId()).orElseThrow().getLocationLat()).isEqualByComparingTo("28.453417");
        assertThat(orders.findById(sameAddressNoPin.getId()).orElseThrow().getLocationLng()).isEqualByComparingTo("77.040861");
        assertThat(orders.findById(otherAddress.getId()).orElseThrow().getLocationLat()).isEqualByComparingTo("28.100000");
        assertThat(orders.findById(past.getId()).orElseThrow().getLocationLat()).isEqualByComparingTo("28.000000");
    }

    @Test
    void leavesOrdersAloneWhenTheBoxIsUnticked() throws Exception {
        Order upcoming = order(ADDRESS, 1, "28.000000", "77.000000");
        save("28.453417", "77.040861").andExpect(flash().attribute("flash", "Customer details updated."));
        assertThat(orders.findById(upcoming.getId()).orElseThrow().getLocationLat()).isEqualByComparingTo("28.000000");
    }
}
