package com.bank.app.transfer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.app.config.BankProperties;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

/** NEFT batch windows (:00/:30 IST) round correctly, including day rollover, and bad config fails at startup. */
class NeftWindowTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static Instant next(String utc, ZoneId zone, int minutes) {
        return NeftWindow.nextWindow(Instant.parse(utc), zone, minutes);
    }

    @Test
    void justBeforeABoundaryWaitsForIt() {
        // 10:29:59 IST -> 10:30 IST
        assertThat(next("2026-11-28T04:59:59Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T05:00:00Z"));
    }

    @Test
    void exactlyOnABoundaryWaitsForTheNextOne() {
        // 10:30:00 IST -> 11:00 IST
        assertThat(next("2026-11-28T05:00:00Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T05:30:00Z"));
        assertThat(next("2026-11-28T05:00:01Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T05:30:00Z"));
    }

    @Test
    void rollsOverTheDayBoundary() {
        // 23:59:59 IST -> 00:00 IST next day
        assertThat(next("2026-11-28T18:29:59Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T18:30:00Z"));
        // 23:45 IST -> 00:00 IST
        assertThat(next("2026-11-28T18:15:00Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T18:30:00Z"));
    }

    @Test
    void windowsAreAlignedInTheConfiguredZone() {
        // 18:45:00Z is 00:15 IST on the 29th -> 00:30 IST = 19:00Z
        assertThat(next("2026-11-28T18:45:00Z", IST, 30)).isEqualTo(Instant.parse("2026-11-28T19:00:00Z"));
        assertThat(next("2026-11-28T10:29:59Z", ZoneId.of("UTC"), 30)).isEqualTo(Instant.parse("2026-11-28T10:30:00Z"));
    }

    @Test
    void otherWindowSizes() {
        assertThat(next("2026-11-28T05:07:00Z", IST, 15)).isEqualTo(Instant.parse("2026-11-28T05:15:00Z"));
        assertThat(next("2026-11-28T05:07:00Z", IST, 60)).isEqualTo(Instant.parse("2026-11-28T05:30:00Z"));
    }

    @Test
    void alwaysStrictlyAfterAndNeverMoreThanOneWindowAway() {
        Instant t = Instant.parse("2026-11-28T00:00:00Z");
        for (int i = 0; i < 24 * 3600 / 37; i++, t = t.plusSeconds(37)) {
            Instant n = NeftWindow.nextWindow(t, IST, 30);
            assertThat(n).isAfter(t);
            assertThat(Duration.between(t, n)).isLessThanOrEqualTo(Duration.ofMinutes(30));
            assertThat(n.atZone(IST).getMinute() % 30).isZero();
            assertThat(n.atZone(IST).getSecond()).isZero();
        }
    }

    @Test
    void badNeftConfigurationFailsFastAtStartup() {
        assertThatThrownBy(() -> neft(25, "Asia/Kolkata")).isInstanceOf(IllegalArgumentException.class);   // 25 does not divide 60
        assertThatThrownBy(() -> neft(30, "Mars/Olympus")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> neft(0, "Asia/Kolkata")).isInstanceOf(IllegalArgumentException.class);
    }

    private static BankProperties.Neft neft(int window, String zone) {
        return new BankProperties.Neft(window, zone, 4, 8, 100, 60000, false, 5000, 10000, 30, 900, 60, 1000);
    }
}
