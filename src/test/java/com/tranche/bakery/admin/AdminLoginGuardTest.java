package com.tranche.bakery.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.mock.web.MockHttpServletRequest;

import com.tranche.bakery.alert.TelegramNotifier;

class AdminLoginGuardTest {

    private static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-12-14T10:00:00Z");
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
        void advance(Duration d) { now = now.plus(d); }
    }

    private final TelegramNotifier telegram = mock(TelegramNotifier.class);
    private final MutableClock clock = new MutableClock();
    private final AdminLoginGuard guard = new AdminLoginGuard(telegram, clock);

    @Test
    void fifthWrongPasswordBlocksThatIpForFifteenMinutesAndAlertsOnce() {
        for (int i = 0; i < 4; i++) guard.recordFailure("1.2.3.4");
        assertThat(guard.isBlocked("1.2.3.4")).isFalse();
        verify(telegram, never()).send(ArgumentMatchers.anyString());

        guard.recordFailure("1.2.3.4");
        assertThat(guard.isBlocked("1.2.3.4")).isTrue();
        assertThat(guard.isBlocked("5.6.7.8")).isFalse();
        verify(telegram, times(1)).send(contains("1.2.3.4"));

        clock.advance(Duration.ofMinutes(14));
        assertThat(guard.isBlocked("1.2.3.4")).isTrue();
        clock.advance(Duration.ofMinutes(1));
        assertThat(guard.isBlocked("1.2.3.4")).isFalse();
    }

    @Test
    void failuresOlderThanTheWindowAndSuccessfulSignInsResetTheCount() {
        for (int i = 0; i < 4; i++) guard.recordFailure("1.2.3.4");
        clock.advance(Duration.ofMinutes(16));
        guard.recordFailure("1.2.3.4");
        assertThat(guard.isBlocked("1.2.3.4")).isFalse();

        for (int i = 0; i < 3; i++) guard.recordFailure("1.2.3.4");
        guard.recordSuccess("1.2.3.4");
        guard.recordFailure("1.2.3.4");
        assertThat(guard.isBlocked("1.2.3.4")).isFalse();
    }

    @Test
    void manyIpsTogetherPauseSignInForEveryone() {
        for (int i = 0; i < AdminLoginGuard.GLOBAL_LIMIT; i++) guard.recordFailure("10.0.0." + i);
        assertThat(guard.isBlocked("192.168.1.1")).isTrue();
        verify(telegram).send(contains("paused for everyone"));

        clock.advance(AdminLoginGuard.WINDOW);
        assertThat(guard.isBlocked("192.168.1.1")).isFalse();
    }

    @Test
    void clientIpPrefersRailwayRealIpHeader() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr("100.64.0.2");
        assertThat(AdminLoginGuard.clientIp(request)).isEqualTo("100.64.0.2");
        request.addHeader("X-Real-IP", " 203.0.113.9 ");
        assertThat(AdminLoginGuard.clientIp(request)).isEqualTo("203.0.113.9");
    }
}
