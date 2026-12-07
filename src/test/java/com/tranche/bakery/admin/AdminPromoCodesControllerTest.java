package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import com.tranche.bakery.offer.PromoCodeRepository;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AdminPromoCodesControllerTest {

    @Autowired MockMvc mvc;
    @Autowired PromoCodeRepository promoCodes;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void cleanup() {
        jdbc.update("DELETE FROM promo_codes WHERE code LIKE 'ZZA%'");
    }

    private String endsOn() {
        return LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(10).toString();
    }

    @Test
    void createListEditAndToggleACode() throws Exception {
        mvc.perform(post("/admin/promo-codes/create").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("code", " zza-insta ").param("percent", "12.5").param("endsOn", endsOn())
                        .param("note", "Instagram reel"))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/admin/promo-codes"))
                .andExpect(flash().attribute("flash", "Created ZZA-INSTA."));
        var promo = promoCodes.findByCode("ZZA-INSTA").orElseThrow();
        assertThat(promo.getPercent()).isEqualByComparingTo("12.5");
        assertThat(promo.isActive()).isTrue();
        assertThat(promo.isIncludesFullPrice()).isFalse();

        mvc.perform(get("/admin/promo-codes").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString("ZZA-INSTA")))
                .andExpect(content().string(Matchers.containsString("12.5% off, until")))
                .andExpect(content().string(Matchers.containsString("Instagram reel")));

        mvc.perform(post("/admin/promo-codes/update/" + promo.getId()).with(user("admin").roles("ADMIN")).with(csrf())
                        .param("percent", "30").param("endsOn", endsOn()).param("note", "")
                        .param("includesFullPrice", "true"))
                .andExpect(flash().attribute("flash", "Updated ZZA-INSTA."));
        mvc.perform(get("/admin/promo-codes").with(user("admin").roles("ADMIN")))
                .andExpect(content().string(Matchers.containsString("Includes full-price items")));
        mvc.perform(post("/admin/promo-codes/toggle/" + promo.getId()).with(user("admin").roles("ADMIN")).with(csrf()))
                .andExpect(flash().attribute("flash", "ZZA-INSTA is now OFF."));
        promo = promoCodes.findByCode("ZZA-INSTA").orElseThrow();
        assertThat(promo.getPercent()).isEqualByComparingTo("30");
        assertThat(promo.getNote()).isNull();
        assertThat(promo.isActive()).isFalse();
        assertThat(promo.isIncludesFullPrice()).isTrue();
    }

    @Test
    void rejectsBadCodesPercentsAndDuplicates() throws Exception {
        for (String[] bad : new String[][] {{"ZZ", "10"}, {"ZZA BAD", "10"}, {"ZZAOK", "0"}, {"ZZAOK", "100"},
                {"ZZAOK", "10.555"}}) {
            mvc.perform(post("/admin/promo-codes/create").with(user("admin").roles("ADMIN")).with(csrf())
                            .param("code", bad[0]).param("percent", bad[1]).param("endsOn", endsOn()))
                    .andExpect(flash().attributeExists("error"));
        }
        assertThat(promoCodes.findByCode("ZZAOK")).isEmpty();
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/admin/promo-codes/create").with(user("admin").roles("ADMIN")).with(csrf())
                    .param("code", "ZZADUP").param("percent", "10").param("endsOn", endsOn()));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM promo_codes WHERE code='ZZADUP'", Integer.class)).isEqualTo(1);
    }
}
