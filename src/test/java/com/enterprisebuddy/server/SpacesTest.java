package com.enterprisebuddy.server;

import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Inbox;
import com.enterprisebuddy.console.Money;
import com.enterprisebuddy.console.Workspace;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.toolkit.Toolkit;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Space;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Data must survive a restart, and people must not see each other's. */
class SpacesTest {
    private static Space space(Path home, boolean demo) {
        Space s = new Space(home.getFileName().toString(), home, demo);
        Spaces.ship(Disk.ROOT, s);
        return s;
    }

    @Test
    void keepsChangesAndTheShopAcrossRestarts(@TempDir Path tmp) {
        Space demo = space(tmp.resolve("a"), true), again = new Space("a", tmp.resolve("a"), true);
        demo.run(() -> {
            Sim.install(false);
            assertEquals(2, Toolkit.run(Seq.of("po", "mark-received", "PO-2026-09-30-03")).exit(), "an unpaid order cannot be received");
            assertEquals(0, Toolkit.run(Seq.of("po", "mark-paid", "PO-2026-09-30-03")).exit());
            assertEquals(2, Toolkit.run(Seq.of("po", "mark-paid", "PO-2026-09-30-03")).exit(), "an order is paid only once");
            Sim.close();
        });
        again.run(() -> {
            assertEquals("paid", Automations.po("PO-2026-09-30-03").s("status"));
            assertTrue(Sim.get("SELECT COUNT(*) n FROM orders").i("n") > 100);
            Sim.close();
        });
    }

    @Test
    void approvedReordersReachMoneyFlowAndInventory(@TempDir Path tmp) throws Exception {
        space(tmp.resolve("ua"), false).run(() -> {
            String bid = Workspace.addBusiness("Kuih Corner", "", "", "", "").s("id");
            // pack size known: the count goes up, so the rule stops; unknown: it waits for the owner's next count
            for (String pack : Seq.of("500 g", "pack")) {
                String mat = "Flour " + pack;
                Automations.setStock(bid, mat, D.of("qty", 1, "unit", "kg", "threshold", 2));
                D rule = Automations.createRule(bid, mat, D.of("supplier", "Mydin", "source_url", "https://example.com", "unit_price", "2.50", "pack", pack), "");
                Automations.updateRule(rule.s("id"), D.of("trigger", D.of("type", "low_stock")));
                Seq<D> made = Automations.check(null);
                assertEquals(1, made.size());
                double before = Money.ledger(bid).d("totals").f("out");
                assertEquals(0, Money.ledger(bid).ds("entries").stream().filter(r -> r.s("note").contains(mat)).count(), "nothing is spent before approval");
                Automations.decide(made.get(0).s("id"), true);
                boolean known = pack.equals("500 g");
                assertEquals(known ? 15 : 2.5, Money.ledger(bid).d("totals").f("out") - before, 0.001);
                assertEquals(known ? 4 : 1, Automations.stockOf(bid, mat).f("qty"), 0.001);
                assertTrue(Automations.check(null).isEmpty(), "a paid order is not drafted again");
            }
        });
    }

    @Test
    void accountsStartEmptyAndStaySeparate(@TempDir Path tmp) throws Exception {
        Space a = space(tmp.resolve("ua"), false), b = space(tmp.resolve("ub"), false), guest = space(tmp.resolve("g"), true);
        a.run(() -> {
            assertTrue(Workspace.businesses().isEmpty());
            assertTrue(Inbox.load().ds("threads").isEmpty() && Inbox.load().ds("candidates").isEmpty() && Automations.load().ds("rules").isEmpty());
            assertFalse(Disk.exists(Disk.path("data/sample")) || Disk.exists(Disk.path("data/output/purchase_orders.txt")), "no demo files");
            assertEquals("kuih-corner", Workspace.addBusiness("Kuih Corner", "", "", "", "").s("id"));
            assertEquals("campus-crumb-2", Workspace.addBusiness("Campus Crumb", "", "", "", "").s("id"), "the demo shop's id stays special");
        });
        b.run(() -> assertNull(Workspace.business("kuih-corner")));
        guest.run(() -> {
            assertNotNull(Workspace.business(Workspace.SAMPLE));
            assertNull(Workspace.business("kuih-corner"));
        });
    }
}
