package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;

import java.time.OffsetDateTime;

/** Orders again after a number of days. */
final class IntervalRule extends ReorderRule {
    IntervalRule(D rule) {
        super(rule);
    }

    @Override
    public Answer due(OffsetDateTime now) {
        String each = "every " + trigger.s("days") + " days";
        if (lastFired() == null) return new Answer(!now.isBefore(slot(now)), each + " at " + trigger.s("time"));
        return new Answer(!now.isBefore(lastFired().plusDays(trigger.i("days", 7))), each);
    }
}
