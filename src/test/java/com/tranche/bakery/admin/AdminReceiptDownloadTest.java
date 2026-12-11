package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.FlowScenarioBase;
import com.tranche.bakery.order.CommercialOrderService;
import com.tranche.bakery.order.Order;
import com.tranche.bakery.order.SellerProfileType;

@AutoConfigureMockMvc
class AdminReceiptDownloadTest extends FlowScenarioBase {

    @Autowired MockMvc mvc;
    @Autowired CommercialOrderService commercial;

    private Order paidOrder(String phone) {
        var lemon = itemRepository.findFirstByNameAndActiveTrue("Lemon Tea Cake").orElseThrow();
        Order order = commercial.createInvoice("Ravi", phone, "Cafe Aroma", LocalDate.now().plusDays(3), "12 MG Road", null,
                BigDecimal.ZERO, SellerProfileType.COMPANY, false,
                List.of(new CommercialOrderService.Line(lemon.getId(), null, new BigDecimal("350"), 1, false)));
        commercial.markPaid(order.getId());
        return order;
    }

    @Test
    void paidOrdersLinkToTheRightReceiptAndRetailReceiptDownloads() throws Exception {
        Order retail = paidOrder("9876543212");
        jdbcTemplate.update("UPDATE orders SET source='RETAIL' WHERE id=?", retail.getId());
        Order business = paidOrder("9876543213");

        mvc.perform(get("/admin/orders").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("/admin/orders/" + retail.getId() + "/receipt")))
                .andExpect(content().string(Matchers.containsString("/admin/commercial/" + business.getId() + "/receipt")));
        mvc.perform(get("/admin/conversation/919876543212").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("/admin/orders/" + retail.getId() + "/receipt")));

        byte[] pdf = mvc.perform(get("/admin/orders/" + retail.getId() + "/receipt").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(pdf, 0, 5)).isEqualTo("%PDF-");
        mvc.perform(get("/admin/orders/" + business.getId() + "/receipt").with(user("admin").roles("ADMIN")))
                .andExpect(status().isNotFound());
    }

    @Test
    void customerPageOffersThePinRequest() throws Exception {
        mvc.perform(get("/admin/customers/" + customer.getId()).with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("/admin/customers/" + customer.getId() + "/request-pin")))
                .andExpect(content().string(Matchers.containsString("Ask for a new pin on WhatsApp")));
    }
}
