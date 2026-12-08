package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Space;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.time.OffsetDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** Each kind of auto-reorder rule decides in its own way when it is due. */
class ReorderRuleTest {
    private static final OffsetDateTime MONDAY = OffsetDateTime.parse("2026-12-07T10:00:00+08:00");

    private static ReorderRule rule(String lastFired, Object... trigger) {
        return ReorderRule.of(D.of("business_id", "b", "material", "Flour", "last_fired", lastFired, "trigger", D.of(trigger)));
    }

    @Test
    void weeklyRuleOrdersOnceOnItsDay() {
        Object[] t = {"type", "schedule", "weekday", "Mon", "time", "09:00"};
        assertInstanceOf(WeeklyRule.class, rule(null, t));
        assertTrue(rule(null, t).due(MONDAY).yes());
        assertFalse(rule(null, t).due(MONDAY.withHour(8)).yes(), "too early");
        assertFalse(rule(null, t).due(MONDAY.plusDays(1)).yes(), "wrong day");
        assertFalse(rule("2026-12-07T09:30:00+08:00", t).due(MONDAY).yes(), "already ordered today");
        assertTrue(rule("2026-11-30T09:30:00+08:00", t).due(MONDAY).yes());
    }

    @Test
    void intervalRuleWaitsTheGivenDays() {
        Object[] t = {"type", "every_days", "days", 14, "time", "09:00"};
        assertInstanceOf(IntervalRule.class, rule(null, t));
        assertTrue(rule(null, t).due(MONDAY).yes());
        assertFalse(rule("2026-11-24T10:00:00+08:00", t).due(MONDAY).yes(), "13 days");
        assertTrue(rule("2026-11-23T10:00:00+08:00", t).due(MONDAY).yes(), "14 days");
    }

    @Test
    void lowStockRuleFollowsTheCount(@TempDir Path tmp) {
        new Space("ua", tmp, false).run(() -> {
            ReorderRule r = rule(null, "type", "low_stock");
            assertInstanceOf(LowStockRule.class, r);
            assertEquals("no stock data", r.due(MONDAY).why());
            Automations.setStock("b", "Flour", D.of("qty", 5, "unit", "kg", "threshold", 2));
            assertFalse(r.due(MONDAY).yes());
            Automations.setStock("b", "Flour", D.of("qty", 1));
            assertTrue(r.due(MONDAY).yes());
            assertEquals(6, r.amount(Automations.stockOf("b", "Flour"), "500 g").packs());
        });
    }

    @Test
    void unknownRuleNeverOrders() {
        assertFalse(rule(null, "type", "moon_phase").due(MONDAY).yes());
    }
}
