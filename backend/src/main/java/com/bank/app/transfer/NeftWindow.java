package com.bank.app.transfer;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/** NEFT settles in batch windows aligned to the clock, e.g. :00 and :30 of every hour. */
public final class NeftWindow {

    private NeftWindow() {}

    /**
     * The first window boundary strictly after {@code from}. A transfer submitted exactly on a boundary
     * waits for the next one. {@code windowMinutes} must divide 60 (validated at startup).
     */
    public static Instant nextWindow(Instant from, ZoneId zone, int windowMinutes) {
        ZonedDateTime z = from.atZone(zone);
        int nextMinute = (z.getMinute() / windowMinutes + 1) * windowMinutes;
        return z.truncatedTo(ChronoUnit.HOURS).plusMinutes(nextMinute).toInstant();
    }
}
