package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class SecurityConfigPasswordTest {

    @Test
    void blankOrShortAdminPasswordStopsStartup() {
        SecurityConfig config = new SecurityConfig();
        assertThatThrownBy(() -> config.userDetailsService("admin", "")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> config.userDetailsService("admin", "short-pass1")).isInstanceOf(IllegalStateException.class);
        assertThat(config.userDetailsService("admin", "twelve-chars").loadUserByUsername("admin")).isNotNull();
    }
}
