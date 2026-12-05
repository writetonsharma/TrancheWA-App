package com.tranche.bakery.customer;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;

import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderRepository;
import com.tranche.bakery.order.OrderStatus;

@SpringBootTest
@ActiveProfiles("test")
class TenDigitPhoneMergeMigrationTest {

    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerRepository customerRepository;
    @Autowired OrderRepository orderRepository;

    @BeforeEach
    void clean() {
        jdbc.execute("TRUNCATE TABLE customers RESTART IDENTITY CASCADE");
    }

    @Test
    void foldsTenDigitRowIntoPrefixedTwinAndPrefixesLoneRows() {
        Customer keep = customer("919811843373", "Naveen", "10");
        Customer dup = customer("9811843373", null, "5");
        Customer lone = customer("9876500000", null, "0");
        Order dupOrder = order(dup, OrderStatus.CANCELLED);
        Order dupDraft = order(dup, OrderStatus.DRAFT);
        Order keepDraft = order(keep, OrderStatus.DRAFT);
        jdbc.update("""
                UPDATE customers SET delivery_address='Web address',delivery_preference='DOOR',
                loaf_preference='WHOLE',profile_version=1 WHERE id=?""", dup.getId());

        new ResourceDatabasePopulator(new ClassPathResource(
                "db/migration/V60__merge_ten_digit_phone_customers.sql")).execute(dataSource);

        assertThat(customerRepository.findById(dup.getId())).isEmpty();
        assertThat(jdbc.queryForObject("SELECT customer_id FROM orders WHERE id=?", Long.class, dupOrder.getId()))
                .isEqualTo(keep.getId());
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, dupDraft.getId()))
                .isEqualTo("CANCELLED");
        assertThat(jdbc.queryForObject("SELECT status FROM orders WHERE id=?", String.class, keepDraft.getId()))
                .isEqualTo("DRAFT");
        assertThat(jdbc.queryForObject("SELECT delivery_address FROM customers WHERE id=?", String.class, keep.getId()))
                .isEqualTo("Web address");
        assertThat(jdbc.queryForObject("SELECT name FROM customers WHERE id=?", String.class, keep.getId()))
                .isEqualTo("Naveen");
        assertThat(jdbc.queryForObject("SELECT credit_balance FROM customers WHERE id=?", BigDecimal.class, keep.getId()))
                .isEqualByComparingTo("15");
        assertThat(jdbc.queryForObject("SELECT phone FROM customers WHERE id=?", String.class, lone.getId()))
                .isEqualTo("919876500000");
    }

    private Customer customer(String phone, String name, String credit) {
        Customer c = new Customer();
        c.setPhone(phone);
        c.setName(name);
        c.setCreditBalance(new BigDecimal(credit));
        return customerRepository.save(c);
    }

    private Order order(Customer c, OrderStatus status) {
        Order o = new Order();
        o.setCustomer(c);
        o.setStatus(status);
        return orderRepository.save(o);
    }
}
