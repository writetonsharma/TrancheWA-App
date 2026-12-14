package com.tranche.bakery.admin;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.event.AbstractAuthenticationFailureEvent;
import org.springframework.security.authentication.event.AuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.WebAuthenticationDetails;
import org.springframework.stereotype.Component;

import com.tranche.bakery.alert.TelegramNotifier;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;

/** Throttles admin password guessing per client IP and across all IPs, and tells the owner on Telegram. */
@Component
@Slf4j
public class AdminLoginGuard {

    static final int IP_LIMIT = 5;
    static final int GLOBAL_LIMIT = 50;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final TelegramNotifier telegram;
    private final Clock clock;
    private final Map<String, Deque<Instant>> failures = new HashMap<>();
    private final Map<String, Instant> blockedUntil = new HashMap<>();
    private final Deque<Instant> allFailures = new ArrayDeque<>();
    private Instant globalBlockedUntil = Instant.MIN;

    @Autowired
    public AdminLoginGuard(TelegramNotifier telegram) {
        this(telegram, Clock.systemUTC());
    }

    AdminLoginGuard(TelegramNotifier telegram, Clock clock) {
        this.telegram = telegram;
        this.clock = clock;
    }

    // Railway's edge sets X-Real-IP to the caller's address; the global limit still holds if it were forged.
    public static String clientIp(HttpServletRequest request) {
        String real = request.getHeader("X-Real-IP");
        return real != null && !real.isBlank() ? real.trim() : request.getRemoteAddr();
    }

    public synchronized boolean isBlocked(String ip) {
        Instant now = clock.instant();
        if (now.isBefore(globalBlockedUntil)) return true;
        Instant until = blockedUntil.get(ip);
        if (until == null) return false;
        if (now.isBefore(until)) return true;
        blockedUntil.remove(ip);
        return false;
    }

    public void recordFailure(String ip) {
        String alert = null;
        synchronized (this) {
            Instant now = clock.instant();
            Instant cutoff = now.minus(WINDOW);
            Deque<Instant> mine = failures.computeIfAbsent(ip, k -> new ArrayDeque<>());
            prune(mine, cutoff);
            mine.addLast(now);
            prune(allFailures, cutoff);
            allFailures.addLast(now);
            if (mine.size() >= IP_LIMIT) {
                failures.remove(ip);
                blockedUntil.put(ip, now.plus(WINDOW));
                alert = "Admin login: " + IP_LIMIT + " wrong passwords from IP " + ip
                        + ". That IP is blocked from signing in for 15 minutes.";
            }
            if (allFailures.size() >= GLOBAL_LIMIT) {
                allFailures.clear();
                globalBlockedUntil = now.plus(WINDOW);
                alert = "Admin login: " + GLOBAL_LIMIT + " wrong passwords within 15 minutes (last from IP " + ip
                        + "). Admin sign-in is paused for everyone for 15 minutes; anyone already signed in stays in.";
            }
            if (failures.size() > 1000) {
                failures.values().removeIf(d -> { prune(d, cutoff); return d.isEmpty(); });
                blockedUntil.values().removeIf(until -> !now.isBefore(until));
            }
        }
        if (alert != null) {
            log.warn(alert);
            telegram.send(alert);
        }
    }

    public synchronized void recordSuccess(String ip) {
        failures.remove(ip);
    }

    @EventListener
    public void onFailure(AbstractAuthenticationFailureEvent event) {
        String ip = ip(event.getAuthentication());
        if (ip != null) recordFailure(ip);
    }

    @EventListener
    public void onSuccess(AuthenticationSuccessEvent event) {
        String ip = ip(event.getAuthentication());
        if (ip != null) recordSuccess(ip);
    }

    private static String ip(Authentication auth) {
        return auth instanceof UsernamePasswordAuthenticationToken
                && auth.getDetails() instanceof WebAuthenticationDetails details ? details.getRemoteAddress() : null;
    }

    private static void prune(Deque<Instant> times, Instant cutoff) {
        while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) times.removeFirst();
    }
}
