package com.tranche.bakery.admin;

import java.io.IOException;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    static final int MIN_PASSWORD_LENGTH = 12;

    @Bean
    @Order(2)
    public SecurityFilterChain filterChain(HttpSecurity http, AdminLoginGuard loginGuard) throws Exception {
        http
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/webhook", "/webhook/**").permitAll()
                .requestMatchers("/admin", "/admin/**").authenticated()
                .anyRequest().permitAll()
            )
            .formLogin(form -> form.authenticationDetailsSource(
                    request -> new WebAuthenticationDetails(AdminLoginGuard.clientIp(request), null)))
            .addFilterBefore(new LoginThrottle(loginGuard), UsernamePasswordAuthenticationFilter.class)
            .csrf(csrf -> csrf.ignoringRequestMatchers("/webhook", "/webhook/**"));
        return http.build();
    }

    // Blocked callers are refused before the password is even checked.
    private static final class LoginThrottle extends OncePerRequestFilter {
        private final AdminLoginGuard guard;
        LoginThrottle(AdminLoginGuard guard) { this.guard = guard; }

        @Override
        protected boolean shouldNotFilter(@NonNull HttpServletRequest request) {
            return !("POST".equals(request.getMethod())
                    && (request.getContextPath() + "/login").equals(request.getRequestURI()));
        }

        @Override
        protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
                                        @NonNull FilterChain chain) throws ServletException, IOException {
            if (guard.isBlocked(AdminLoginGuard.clientIp(request))) {
                response.setStatus(429);
                response.setContentType("text/plain;charset=UTF-8");
                response.getWriter().write("Too many wrong passwords. Sign-in is paused for up to 15 minutes.");
                return;
            }
            chain.doFilter(request, response);
        }
    }

    @Bean
    public UserDetailsService userDetailsService(
            @Value("${admin.username:admin}") String username,
            @Value("${admin.password}") String password) {
        if (password == null || password.isBlank() || password.length() < MIN_PASSWORD_LENGTH) {
            throw new IllegalStateException("ADMIN_PASSWORD must be set and at least " + MIN_PASSWORD_LENGTH + " characters");
        }
        var admin = User.withUsername(username)
                .password("{noop}" + password)
                .roles("ADMIN")
                .build();
        return new InMemoryUserDetailsManager(admin);
    }
}
