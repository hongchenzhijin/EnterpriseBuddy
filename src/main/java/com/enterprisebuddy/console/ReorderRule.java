package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.time.OffsetDateTime;

/**
 * An auto-reorder rule. Each kind of rule is a subclass that decides for itself when it is time to order; the code that runs the
 * rules only knows this parent class.
 */
public abstract class ReorderRule {
    /** Whether to order now, and the reason the owner sees. */
    public record Answer(boolean yes, String why) {}

    protected final D rule;
    protected final D trigger;

    protected ReorderRule(D rule) {
        this.rule = rule;
        this.trigger = rule.d("trigger");
    }

    /** The right subclass for a saved rule. */
    public static ReorderRule of(D rule) {
        return switch (rule.d("trigger").s("type")) {
            case "low_stock" -> new LowStockRule(rule);
            case "schedule" -> new WeeklyRule(rule);
            case "every_days" -> new IntervalRule(rule);
            default -> new UnknownRule(rule);
        };
    }

    /** Is it time to order? Every kind of rule answers this in its own way. */
    public abstract Answer due(OffsetDateTime now);

    /** Packs to order for this stock, or null to keep the amount saved in the rule. Only a low-stock rule works it out. */
    Automations.Topup amount(D stock, String pack) {
        return null;
    }

    protected OffsetDateTime lastFired() {
        return Py.when(rule.get("last_fired"));
    }

    /** Today at the rule's time. */
    protected OffsetDateTime slot(OffsetDateTime now) {
        return Automations.at(now, trigger.s("time"), "09:00");
    }
}
