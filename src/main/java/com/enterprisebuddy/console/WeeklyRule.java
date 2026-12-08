package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;

import java.time.OffsetDateTime;

/** Orders once a week, on a fixed day and time. */
final class WeeklyRule extends ReorderRule {
    WeeklyRule(D rule) {
        super(rule);
    }

    @Override
    public Answer due(OffsetDateTime now) {
        String when = trigger.s("weekday") + " " + trigger.s("time"), today = Inbox.DAYS.get(now.getDayOfWeek().getValue() - 1);
        if (!today.equals(trigger.s("weekday", "Mon")) || now.isBefore(slot(now))) return new Answer(false, "next run " + when);
        return new Answer(lastFired() == null || lastFired().isBefore(slot(now)), "scheduled " + when);
    }
}
