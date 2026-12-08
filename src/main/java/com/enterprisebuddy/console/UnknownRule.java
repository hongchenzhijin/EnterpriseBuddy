package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;

import java.time.OffsetDateTime;

/** A saved rule of a kind this version does not know. It never orders. */
final class UnknownRule extends ReorderRule {
    UnknownRule(D rule) {
        super(rule);
    }

    @Override
    public Answer due(OffsetDateTime now) {
        return new Answer(false, "unknown trigger");
    }
}
