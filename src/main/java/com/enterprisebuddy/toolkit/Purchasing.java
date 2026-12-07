package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.toolkit.Core.Config;
import com.enterprisebuddy.toolkit.Core.Validation;
import com.enterprisebuddy.toolkit.Suppliers.Amount;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import static com.enterprisebuddy.toolkit.Core.q2;

/**
 * Draft purchase orders and their owner-controlled states. Nothing here is ordered or paid for real: "paid" records the owner's
 * simulated decision and "received" adds raw materials to a separate ledger.
 */
public final class Purchasing {
    private Purchasing() {}

    private static final List<String> REVIEW_KEYWORDS = List.of("retail", "ambiguous", "not certified", "not currently available",
            "not pure butter", "spread", "adulteration", "syrup", "confirm", "warning");
    private static final List<String> LEDGER_COLUMNS = List.of("entry_id", "po_id", "material_name", "quantity", "unit", "change", "timestamp");

    /** Quantity of each material needed to make the replenishment units. */
    static Map<String, BigDecimal> materialsNeeded(Validation v, D calc) {
        Map<String, BigDecimal> need = new LinkedHashMap<>();
        for (D m : v.materials) {
            D s = calc.d("stock_and_replenishment").d(m.s("product_id"));
            if (!s.b("replenishment_units")) continue;
            need.merge(m.s("material_name"), ((BigDecimal) m.get("quantity_per_unit")).multiply(BigDecimal.valueOf(s.i("replenishment_units"))), BigDecimal::add);
        }
        return need;
    }

    private static D classifySkip(String mat, BigDecimal qty, List<D> rows) {
        List<D> priced = rows.stream().filter(r -> r.b("comparable_price")).toList();
        String reason;
        if (priced.isEmpty()) reason = "no supplier with a comparable price was found - needs a quotation";
        else if (priced.stream().anyMatch(r -> r.s("available", "yes").equals("no")))
            reason = "no available supplier - the priced option(s) are marked unavailable/inactive at source (not ordered)";
        else if (priced.stream().allMatch(r -> r.s("material_match", "yes").equals("no")))
            reason = "no supplier found for the specified material; substitute(s) exist but are shown as 'substitute - owner decides' only (see supplier_research.csv)";
        else reason = "no eligible supplier (check availability and material match in supplier_research.csv)";
        return D.of("material_name", mat, "quantity_needed", fix(qty, 2), "reason", reason);
    }

    static String fix(BigDecimal d, int n) {
        return d.setScale(n, RoundingMode.HALF_EVEN).toPlainString();
    }

    record Plan(List<D> orders, List<D> skipped) {}

    /**
     * One draft PO per supplier from the top recommended supplier of each needed material. Each PO is checked only against the
     * purchasing budget; an over-budget PO is not approved and does not count when later POs are checked.
     */
    static Plan buildPlan(List<D> scored, Map<String, BigDecimal> need, Config cfg, D profile) {
        List<D> skipped = new ArrayList<>(), pos = new ArrayList<>();
        Map<String, List<D>> grouped = new TreeMap<>();
        need.forEach((mat, qty) -> {
            List<D> rows = scored.stream().filter(r -> r.s("material_name").equals(mat)).toList();
            D pick = rows.stream().filter(r -> r.s("recommended").equals("yes") && r.b("score")).findFirst().orElse(null);
            if (pick == null) skipped.add(classifySkip(mat, qty, rows));
            else grouped.computeIfAbsent(pick.s("supplier_name"), k -> new ArrayList<>()).add(pick);
        });
        BigDecimal budget = new BigDecimal(profile.s("purchasing_budget", "0")), used = new BigDecimal(profile.s("purchasing_budget_used", "0")), cumulative = used;
        int seq = 0;
        for (var g : grouped.entrySet()) {
            seq++;
            D source = g.getValue().get(0);
            List<D> lines = new ArrayList<>(), items = new ArrayList<>(g.getValue());
            items.sort(Comparator.comparing(r -> r.s("material_name")));
            BigDecimal total = BigDecimal.ZERO;
            for (D row : items) {
                BigDecimal needed = need.get(row.s("material_name")), price = new BigDecimal(row.s("listed_price", "0"));
                Amount pack = Suppliers.parseAmountUnit(row.s("price_unit"));
                BigDecimal packs = pack == null || pack.base() == null || pack.base().signum() <= 0 ? BigDecimal.ONE : Suppliers.packs(needed, pack.base());
                BigDecimal line = q2(packs.multiply(price));
                String note = row.s("notes").toLowerCase(Locale.ROOT);
                List<String> flags = REVIEW_KEYWORDS.stream().filter(note::contains).toList();
                total = total.add(line);
                lines.add(D.of("material", row.s("material_name"), "quantity_needed", fix(needed, 2), "packs", packs.toPlainString(),
                        "pack_size", row.s("price_unit", "not stated"), "unit_price", fix(price, 2), "line_total", line.toPlainString(),
                        "supplier_score", row.s("score"), "needs_review", !flags.isEmpty(), "review_reasons", flags));
            }
            BigDecimal before = cumulative, projected = cumulative.add(total);
            boolean over = projected.compareTo(budget) > 0;
            if (!over) cumulative = projected;
            pos.add(D.of("order_id", String.format("PO-%s-%02d", cfg.periodEnd, seq), "supplier_name", g.getKey(), "source_url", source.s("source_url"),
                    "retrieved_at", source.s("retrieved_at"), "currency", cfg.currency, "payment_type", profile.get("preferred_payment_type", "not set"),
                    "lines", lines, "total", Core.money(total), "purchasing_budget", Core.money(budget), "budget_already_used", Core.money(used),
                    "budget_remaining_after_this", Core.money(budget.subtract(before)), "over_budget", over, "status", "draft"));
        }
        return new Plan(pos, skipped);
    }

    static void writePlan(Path path, Plan plan, Config cfg) {
        List<D> pos = plan.orders;
        List<String> L = new ArrayList<>(List.of("# PURCHASE PLAN - Enterprise Buddy (draft purchase orders)", "",
                "**SIMULATED. No order is placed and no money moves.** Each PO below is a draft the owner reviews and pays the supplier directly.", "",
                "Period " + cfg.periodStart + " .. " + cfg.periodEnd, ""));
        if (pos.isEmpty()) L.add("No purchase orders could be built - see the gaps below.");
        else {
            BigDecimal all = BigDecimal.ZERO;
            L.addAll(List.of("| PO | supplier | lines | total | over budget? | needs review? |", "|---|---|---|---|---|---|"));
            for (D p : pos) {
                all = all.add(new BigDecimal(p.s("total")));
                L.add("| " + p.s("order_id") + " | " + p.s("supplier_name") + " | " + p.l("lines").size() + " | " + p.s("total") + " " + p.s("currency") + " | "
                        + (p.b("over_budget") ? "YES" : "no") + " | " + (p.ds("lines").stream().anyMatch(l -> l.b("needs_review")) ? "yes" : "no") + " |");
            }
            L.addAll(List.of("", "**Plan total: " + fix(all, 2) + " " + cfg.currency + "** against a purchasing budget of " + pos.get(0).s("purchasing_budget") + " "
                    + cfg.currency + " (already committed to purchasing " + pos.get(0).s("budget_already_used") + " " + cfg.currency + " before this plan).", ""));
            if (pos.stream().anyMatch(p -> p.b("over_budget"))) {
                L.addAll(List.of("## Over budget - not approved automatically", ""));
                for (D p : pos) {
                    if (p.b("over_budget")) L.add("- **" + p.s("order_id") + "** (" + p.s("supplier_name") + ", " + p.s("total") + " " + p.s("currency")
                            + ") exceeds the remaining budget. Enterprise Buddy does not approve it. The owner must decide: split the order, raise the budget, or drop a line.");
                }
                L.add("");
            }
            List<String> review = new ArrayList<>();
            for (D p : pos) for (D l : p.ds("lines")) {
                if (l.b("needs_review")) review.add("- **" + p.s("order_id") + " / " + l.s("material") + "** (" + p.s("supplier_name") + "): " + String.join("; ", l.strs("review_reasons")));
            }
            if (!review.isEmpty()) {
                L.addAll(List.of("## Lines a human must check before paying", ""));
                L.addAll(review);
                L.addAll(List.of("", "These lines scored well on price but carry a caveat recorded from the source (retail listing, ambiguous pack basis, "
                        + "food-contact restriction, product is a spread not butter, supplier currently inactive, and so on). Read the note in "
                        + "`supplier_research.csv` before paying.", ""));
            }
        }
        if (!plan.skipped.isEmpty()) {
            L.addAll(List.of("## Not ordered - no usable supplier price", ""));
            for (D s : plan.skipped) L.add("- **" + s.s("material_name") + "** (needs " + s.s("quantity_needed") + "): " + s.s("reason"));
            L.add("");
        }
        L.addAll(List.of("## Rule", "", "Quantities are rounded up to the supplier's stated pack size. A PO over the remaining budget is never approved "
                + "automatically, and no PO is ever sent or paid by Enterprise Buddy.", "",
                "**Budget rule (explicit).** Each PO is checked only against the **purchasing budget** (`business_profile.json` → `purchasing_budget`), "
                        + "which is a *separate* envelope from the operating budget that covers rent, fuel and wages. Recorded expenses such as rent and "
                        + "fuel are **never** deducted from the purchasing budget. POs are paid one at a time: a PO already flagged over-budget is **not** "
                        + "approved and is **not** counted against the remaining budget when checking later POs."));
        Reports.lines(path, L);
    }

    static void writePo(Path path, D po) {
        List<String> L = new ArrayList<>(List.of("# PURCHASE ORDER " + po.s("order_id") + " - DRAFT (ready to pay)", "",
                "**SIMULATED - no real money moves.** Enterprise Buddy never places or pays an order. This is a draft for the owner to pay the supplier directly.", "",
                "Supplier: **" + po.s("supplier_name") + "**", "Source: " + po.s("source_url") + " (retrieved " + po.s("retrieved_at") + ")",
                "Payment type on file: " + po.s("payment_type") + " · currency " + po.s("currency"), "",
                "| material | needed | packs | pack size | unit price | line total | check |", "|---|---|---|---|---|---|---|"));
        for (D l : po.ds("lines")) {
            L.add("| " + l.s("material") + " | " + l.s("quantity_needed") + " | " + l.s("packs") + " | " + l.s("pack_size") + " | " + l.s("unit_price") + " | "
                    + l.s("line_total") + " | " + (l.b("needs_review") ? "REVIEW: " + String.join(", ", l.strs("review_reasons")) : "-") + " |");
        }
        L.addAll(List.of("", "**Total: " + po.s("total") + " " + po.s("currency") + "**", "",
                "Purchasing budget " + po.s("purchasing_budget") + " · already committed to purchasing " + po.s("budget_already_used")
                        + " · remaining before this PO " + po.s("budget_remaining_after_this"), ""));
        if (po.b("over_budget")) L.addAll(List.of("**This order exceeds the remaining purchasing budget. It is NOT approved automatically - the owner must decide.**", ""));
        L.add("Status: draft → approved → ready to pay → paid (the owner pays).");
        Reports.lines(path, L);
    }

    // ------------------------------------------------------------ owner-controlled states
    private static D find(D doc, String poId) {
        return doc.ds("purchase_orders").stream().filter(p -> p.s("order_id").equals(poId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("purchase order not found: " + poId));
    }

    private static void save(Path output, D doc, String action, String poId, String at) {
        Disk.write(output.resolve("purchase_orders.json"), Json.pretty(D.of("purchase_orders", doc.l("purchase_orders"), "not_ordered", doc.l("not_ordered"),
                "last_event", D.of("action", action, "po_id", poId, "at", at, "simulated", true))));
    }

    public static synchronized D markPaid(Path output, String poId) {
        D doc = Disk.jsonOr(output.resolve("purchase_orders.json")), po = find(doc, poId);
        if (po.b("over_budget")) throw new IllegalArgumentException("over-budget PO cannot be marked paid automatically");
        if (!List.of("draft", "approved", "ready_to_pay").contains(po.s("status"))) {
            throw new IllegalArgumentException("PO status " + po.s("status") + " cannot be marked paid");
        }
        String at = Py.isoMicros();
        po.set("status", "paid", "paid_at", at);
        po.ll("status_history").add(D.of("status", "paid", "at", at, "simulated", true));
        save(output, doc, "mark_paid", poId, at);
        return po;
    }

    public static synchronized D markReceived(Path output, String poId) {
        D doc = Disk.jsonOr(output.resolve("purchase_orders.json")), po = find(doc, poId);
        if (!po.s("status").equals("paid")) throw new IllegalArgumentException("PO must be marked paid before it can be received");
        List<D> ledger = Disk.csv(output.resolve("purchase_stock_ledger.csv"));
        String at = Py.isoMicros();
        for (D line : po.ds("lines")) {
            Amount a = Suppliers.parseAmountUnit(line.s("pack_size"));
            boolean known = a != null && a.base() != null;
            BigDecimal packs = new BigDecimal(line.s("packs", "1")), qty = known ? packs.multiply(a.base()) : packs;
            ledger.add(D.of("entry_id", String.format("MAT-%04d", ledger.size() + 1), "po_id", poId, "material_name", line.s("material"),
                    "quantity", fix(qty, 4), "unit", known ? a.unit() : "pack", "change", fix(qty, 4), "timestamp", at));
        }
        Disk.writeCsv(output.resolve("purchase_stock_ledger.csv"), LEDGER_COLUMNS, ledger);
        po.set("status", "received", "received_at", at);
        po.ll("status_history").add(D.of("status", "received", "at", at, "simulated", true));
        save(output, doc, "mark_received", poId, at);
        updateCurrentStock(output, ledger);
        return po;
    }

    static final List<String> STOCK_COLUMNS = List.of("product_id", "product_name", "selling_price", "stock_available", "as_of",
            "material_name", "material_unit", "material_stock_available");

    /** Keeps the product rows and rebuilds the raw-material rows of current_stock.csv from the ledger. */
    private static void updateCurrentStock(Path output, List<D> ledger) {
        Map<String, BigDecimal> totals = new TreeMap<>();
        for (D r : ledger) totals.merge(r.s("material_name") + "\u0000" + r.s("unit"), new BigDecimal(r.s("change", "0")), BigDecimal::add);
        List<D> rows = new ArrayList<>();
        for (D r : Disk.csv(output.resolve("current_stock.csv"))) {
            if (r.b("product_id")) rows.add(r.with("material_name", "", "material_unit", "", "material_stock_available", ""));
        }
        totals.forEach((k, qty) -> rows.add(D.of("as_of", Py.isoMicros(), "material_name", k.split("\u0000")[0], "material_unit", k.split("\u0000", 2)[1],
                "material_stock_available", fix(qty, 4))));
        Disk.writeCsv(output.resolve("current_stock.csv"), STOCK_COLUMNS, rows);
    }
}
