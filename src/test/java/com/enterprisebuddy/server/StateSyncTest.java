package com.enterprisebuddy.server;

import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.toolkit.Toolkit;
import com.enterprisebuddy.util.Disk;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Data must survive a Cloud Run restart, which always starts from an empty disk. */
class StateSyncTest {
    @Test
    void keepsChangesDeletionsAndTheShopAcrossRestarts(@TempDir Path tmp) throws Exception {
        Path store = tmp.resolve("bucket");
        try {
            StateSync first = new StateSync(tmp.resolve("a"), store);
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
            assertFalse(Files.exists(store.resolve("data/sample/menu.csv")), "unchanged shipped files are not copied");

            new StateSync(tmp.resolve("b"), store);
            assertEquals("2 ok", Disk.text(Disk.path("data/workspace/note.json")));
            assertFalse(Disk.exists(Disk.path("data/output/daily_brief.md")));
            assertTrue(Disk.text(Disk.path("data/output/purchase_orders.json")).contains("\"paid\""));
            assertTrue(Files.size(Disk.path("data/shopee/shopee.db")) > 100_000);
            assertTrue(Sim.get("SELECT COUNT(*) n FROM orders").i("n") > 100);
        } finally {
            Sim.close();
            Disk.useHome(Disk.ROOT);
        }
    }
}
