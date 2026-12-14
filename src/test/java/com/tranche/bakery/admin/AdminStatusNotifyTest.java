package com.tranche.bakery.admin;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;

import java.time.LocalDate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.customer.Customer;
import com.tranche.bakery.customer.CustomerRepository;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.OrderRepository;
import com.tranche.bakery.order.OrderStatus;
import com.tranche.bakery.whatsapp.CustomerNotifier;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminStatusNotifyTest {

    private static final String PHONE = "919990005678";

    @Autowired MockMvc mvc;
    @Autowired CustomerRepository customers;
    @Autowired OrderRepository orders;
    @Autowired JdbcTemplate jdbc;
    @MockBean CustomerNotifier notifier;

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM orders WHERE customer_id IN (SELECT id FROM customers WHERE phone = ?)", PHONE);
        jdbc.update("DELETE FROM customers WHERE phone = ?", PHONE);
    }

    private Order order(boolean notify) {
        Customer c = customers.findByPhone(PHONE).orElseGet(() -> {
            Customer n = new Customer();
            n.setPhone(PHONE);
            return customers.save(n);
        });
        Order o = new Order();
        o.setCustomer(c);
        o.setStatus(OrderStatus.CONFIRMED);
        o.setDeliveryDate(LocalDate.now().plusDays(1));
        o.setNotifyCustomer(notify);
        return orders.save(o);
    }

    @Test
    void mutedOrderSaysNoMessageWasSent() throws Exception {
        Order o = order(false);
        mvc.perform(post("/admin/orders/" + o.getId() + "/mark-baking").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attribute("flash", "Order marked as In Baking \u2014 updates are muted, so no message was sent."));
        verify(notifier, never()).orderInBaking(any());
    }

    @Test
    void unmutedOrderSaysCustomerNotified() throws Exception {
        Order o = order(true);
        mvc.perform(post("/admin/orders/" + o.getId() + "/out-for-delivery").with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attribute("flash", "Order marked as Out for Delivery \u2014 customer notified."));
        verify(notifier).orderOutForDelivery(any());
    }
}
