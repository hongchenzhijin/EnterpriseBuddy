package com.enterprisebuddy.server;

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

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Data must survive a Cloud Run restart, which always starts from an empty disk, and people must not see each other's. */
class StateSyncTest {
    private static Space space(Path home, boolean demo) throws Exception {
        Space s = new Space(home.getFileName().toString(), home, demo);
        StateSync.ship(Disk.ROOT, s);
        return s;
    }

    @Test
    void keepsChangesDeletionsAndTheShopAcrossRestarts(@TempDir Path tmp) throws Exception {
        Path store = tmp.resolve("bucket");
        Space a = space(tmp.resolve("a"), true), b = space(tmp.resolve("b"), true);
        StateSync first = new StateSync(a, store);
        a.run(() -> {
            Sim.install(false);
            assertEquals(2, Toolkit.run(List.of("po", "mark-received", "PO-2026-09-30-03")).exit(), "an unpaid order cannot be received");
            assertEquals(0, Toolkit.run(List.of("po", "mark-paid", "PO-2026-09-30-03")).exit());
            assertEquals(2, Toolkit.run(List.of("po", "mark-paid", "PO-2026-09-30-03")).exit(), "an order is paid only once");
            Disk.write(Disk.path("data/workspace/note.json"), "1");
            Disk.delete(Disk.path("data/output/promo_post.md"));
            Disk.delete(Disk.path("data/output/daily_brief.md"));
            first.save();
            Disk.write(Disk.path("data/workspace/note.json"), "2 ok");
            first.save();
            first.saveDatabase();
            Sim.close();
        });
        assertFalse(Files.exists(store.resolve("data/sample/menu.csv")), "unchanged shipped files are not copied");

        new StateSync(b, store);
        b.run(() -> {
            assertEquals("2 ok", Disk.text(Disk.path("data/workspace/note.json")));
            assertFalse(Disk.exists(Disk.path("data/output/daily_brief.md")));
            assertTrue(Disk.text(Disk.path("data/output/purchase_orders.json")).contains("\"paid\""));
            assertTrue(Disk.bytes(Disk.path("data/shopee/shopee.db")).length > 100_000);
            assertTrue(Sim.get("SELECT COUNT(*) n FROM orders").i("n") > 100);
            Sim.close();
        });
    }

    @Test
    void approvedReordersReachMoneyFlowAndInventory(@TempDir Path tmp) throws Exception {
        space(tmp.resolve("ua"), false).run(() -> {
            String bid = Workspace.addBusiness("Kuih Corner", "", "", "", "").s("id");
            // pack size known: the count goes up, so the rule stops; unknown: it waits for the owner's next count
            for (String pack : List.of("500 g", "pack")) {
                String mat = "Flour " + pack;
                Automations.setStock(bid, mat, D.of("qty", 1, "unit", "kg", "threshold", 2));
                D rule = Automations.createRule(bid, mat, D.of("supplier", "Mydin", "source_url", "https://example.com", "unit_price", "2.50", "pack", pack), "");
                Automations.updateRule(rule.s("id"), D.of("trigger", D.of("type", "low_stock")));
                List<D> made = Automations.check(null);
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
            assertFalse(Disk.exists(Disk.path("data/sample")) || Disk.exists(Disk.path("data/output/purchase_orders.json")), "no demo files");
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
