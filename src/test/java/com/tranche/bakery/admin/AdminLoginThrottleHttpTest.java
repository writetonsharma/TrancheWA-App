package com.tranche.bakery.admin;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.tranche.bakery.FlowScenarioBase;

/** Through the real form-login chain: wrong passwords are counted per client IP and then refused. */
@AutoConfigureMockMvc
class AdminLoginThrottleHttpTest extends FlowScenarioBase {

    @Autowired MockMvc mvc;

    private static MockHttpServletRequestBuilder login(String ip, String password) {
        return post("/login").param("username", "admin").param("password", password)
                .header("X-Real-IP", ip).with(csrf());
    }

    @Test
    void fiveWrongPasswordsLockTheIpEvenAgainstTheRightPassword() throws Exception {
        String ip = "198.51.100.21";
        for (int i = 0; i < AdminLoginGuard.IP_LIMIT; i++) {
            mvc.perform(login(ip, "wrong-" + i)).andExpect(redirectedUrl("/login?error"));
        }
        mvc.perform(login(ip, "test-admin-pass"))
                .andExpect(status().isTooManyRequests())
                .andExpect(content().string(Matchers.containsString("Too many wrong passwords")));
        mvc.perform(login("198.51.100.22", "test-admin-pass")).andExpect(redirectedUrl("/"));
    }

    @Test
    void rightPasswordClearsEarlierMistakesAndErrorPageStillShows() throws Exception {
        String ip = "198.51.100.31";
        for (int i = 0; i < AdminLoginGuard.IP_LIMIT - 1; i++) {
            mvc.perform(login(ip, "wrong-" + i)).andExpect(redirectedUrl("/login?error"));
        }
        mvc.perform(login(ip, "test-admin-pass")).andExpect(redirectedUrl("/"));
        mvc.perform(login(ip, "wrong-again")).andExpect(redirectedUrl("/login?error"));
        mvc.perform(login(ip, "test-admin-pass")).andExpect(redirectedUrl("/"));
        mvc.perform(get("/login").param("error", "")).andExpect(status().isOk());
    }
}
