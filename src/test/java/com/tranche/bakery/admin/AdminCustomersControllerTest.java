package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.servlet.mvc.support.RedirectAttributesModelMap;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;

@SpringBootTest
@ActiveProfiles("test")
class AdminCustomersControllerTest {

    @Autowired AdminCustomersController controller;
    @Autowired CustomerRepository customerRepository;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE customers RESTART IDENTITY CASCADE");
    }

    @Test
    void detailShowsWhatsappPin() {
        Customer c = new Customer();
        c.setPhone("919810000001");
        c.setName("Web Only");
        c.setLocationLat(new BigDecimal("28.450000"));
        c.setLocationLng(new BigDecimal("77.100000"));
        c = customerRepository.save(c);

        var model = new ExtendedModelMap();
        assertThat(controller.detail(c.getId(), model, new RedirectAttributesModelMap())).isEqualTo("admin/customer-detail");

        assertThat(model.get("pinUrl")).isEqualTo("https://maps.google.com/?q=28.450000,77.100000");
    }

    @Test
    void detailWithoutPinLeavesItEmpty() {
        Customer c = new Customer();
        c.setPhone("919810000002");
        c = customerRepository.save(c);

        var model = new ExtendedModelMap();
        controller.detail(c.getId(), model, new RedirectAttributesModelMap());

        assertThat(model.get("pinUrl")).isNull();
    }

    @Test
    void phoneEditIsNormalizedToCountryCodeForm() {
        Customer c = new Customer();
        c.setPhone("919810000003");
        c = customerRepository.save(c);

        controller.update(c.getId(), "Typo Fix", "98100 00004", null, null, null, null, false, new RedirectAttributesModelMap());

        assertThat(customerRepository.findById(c.getId()).orElseThrow().getPhone()).isEqualTo("919810000004");
    }
}
