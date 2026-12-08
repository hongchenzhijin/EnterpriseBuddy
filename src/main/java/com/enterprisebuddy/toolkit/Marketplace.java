package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.arrays.Dict;
import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Locale;

import static com.enterprisebuddy.toolkit.Core.money;

/**
 * Simulated marketplace seller-side processor: synthetic JSON inbox events in, recomputed totals, stock ledger, status and
 * fulfilment files out. data/sample is never edited and nothing real is paid or shipped.
 */
public final class Marketplace {
    private Marketplace() {}

    private static final Seq<String> ORDER_COLUMNS = Seq.of("order_id", "customer_id", "channel", "items", "subtotal", "discount", "shipping",
            "total", "status", "special_requests", "escalated", "created_at", "updated_at", "synthetic");

    private static Path out() {
        return Disk.path("data/output");
    }

    private static void audit(Seq<D> audits, String action, String decision, String reason, String orderId) {
        audits.add(D.of("audit_id", String.format("AUD-MP-%04d", audits.size() + 1), "action", action, "actor", "marketplace_seller", "decision", decision,
                "reason", reason, "timestamp", Py.isoMicros(), "order_id", orderId));
    }

    private static D loadStock() {
        D stock = new D();
        for (D r : Disk.table(Disk.path("data/sample/inventory.txt"))) stock.put(r.s("product_id"), Py.intg(r.get("stock_on_hand")));
        for (D r : Disk.table(out().resolve("stock_ledger.txt"))) stock.put(r.s("product_id"), stock.i(r.s("product_id")) + Py.intg(r.get("change")));
        return stock;
    }

    private static D publishStock() {
        D stock = loadStock();
        Seq<D> rows = new Seq<>();
        for (D p : Disk.table(Disk.path("data/sample/products.txt"))) {
            rows.add(D.of("product_id", p.s("product_id"), "product_name", p.s("product_name"), "selling_price", p.s("selling_price"),
                    "stock_available", stock.s(p.s("product_id")), "as_of", Py.isoMicros()));
        }
        for (D r : Disk.table(out().resolve("current_stock.txt"))) if (r.b("material_name")) rows.add(r);
        Disk.writeTable(out().resolve("current_stock.txt"), Purchasing.STOCK_COLUMNS, rows);
        return stock;
    }

    private record Totals(BigDecimal subtotal, BigDecimal discount, BigDecimal shipping, BigDecimal total) {}

    private static Totals recompute(D order, Dict<String, D> products, Dict<String, D> promotions) {
        BigDecimal subtotal = BigDecimal.ZERO, discount = BigDecimal.ZERO;
        for (D i : order.ds("items")) {
            D p = products.get(i.s("product_id"));
            if (p == null) throw new IllegalArgumentException("unknown product_id " + i.s("product_id"));
            int qty = Py.intg(i.get("quantity"));
            if (qty <= 0) throw new IllegalArgumentException("quantity must be positive for " + i.s("product_id"));
            subtotal = subtotal.add(new BigDecimal(p.s("selling_price")).multiply(BigDecimal.valueOf(qty)));
        }
        String promo = order.d("voucher_or_bundle").s("promo_id");
        if (!promo.isEmpty()) {
            if (!promotions.containsKey(promo)) throw new IllegalArgumentException("unknown promotion");
            discount = subtotal.subtract(new BigDecimal(promotions.get(promo).s("bundle_price"))).max(BigDecimal.ZERO);
        }
        BigDecimal shipping = new BigDecimal(order.d("shipping").s("fee", "0"));
        if (shipping.signum() < 0) throw new IllegalArgumentException("shipping fee cannot be negative");
        return new Totals(subtotal, discount, shipping, subtotal.subtract(discount).add(shipping));
    }

    private static D status(String ext, String status, Seq<Object> history, String reason, Object label) {
        history.add(D.of("status", status, "at", Py.isoMicros()));
        return D.of("schema", "enterprise_buddy.marketplace_status.v1", "external_order_id", ext, "order_id", ext.replace("MP-", "ORD-MP-"), "status", status,
                "history", history, "tracking_no", "SIM-TRK-" + Py.tail(ext, 6), "courier", "SimuExpress (simulated)", "label_path", label,
                "message_to_buyer", "Simulated status update only.", "reason", reason, "updated_at", Py.isoMicros(), "synthetic", true);
    }

    private static D internalOrder(D order, String ext, Totals t, String status) {
        String note = order.s("buyer_note"), low = note.toLowerCase(Locale.ROOT);
        return D.of("order_id", ext.replace("MP-", "ORD-MP-"), "customer_id", order.d("buyer").s("buyer_id"), "channel", "simulated_marketplace",
                "items", Json.sorted(order.l("items")), "subtotal", money(t.subtotal), "discount", money(t.discount), "shipping", money(t.shipping),
                "total", money(t.total), "status", status, "special_requests", note,
                "escalated", low.contains("allerg") || low.contains("refund") || low.contains("ignore") ? "yes" : "no",
                "created_at", order.s("created_at", Py.isoMicros()), "updated_at", Py.isoMicros(), "synthetic", "true");
    }

    public static synchronized D processInbox() {
        Path output = out(), inbox = Disk.path("data/inbox"), orderDir = inbox.resolve("marketplace_orders"), processed = inbox.resolve("processed");
        Dict<String, D> products = CustomerOps.index(Disk.path("data/sample/products.txt"), "product_id"),
                promotions = CustomerOps.index(Disk.path("data/sample/promotions.txt"), "promo_id");
        D stock = publishStock();
        Seq<D> ledger = Disk.table(output.resolve("stock_ledger.txt")), orders = Disk.table(output.resolve("orders.txt")), audits = Disk.table(output.resolve("audit_log.txt"));
        Seq<D> results = new Seq<>();
        for (Path path : Disk.glob(orderDir, "MP-*.txt")) {
            String ext = Disk.stem(path);
            Seq<Object> history = new Seq<>();
            D payload;
            try {
                D order = Disk.doc(path);
                ext = order.s("external_order_id", ext);
                if (!Py.full("MP-[\\w-]+", ext)) throw new IllegalArgumentException("invalid external_order_id");
                if (!order.s("schema").equals("enterprise_buddy.marketplace_order.v1") || !Boolean.TRUE.equals(order.get("synthetic"))) {
                    throw new IllegalArgumentException("invalid schema or synthetic flag");
                }
                Totals t = recompute(order, products, promotions);
                BigDecimal displayed = new BigDecimal(order.s("displayed_total", "0"));
                if (order.ds("items").stream().anyMatch(i -> stock.i(i.s("product_id")) < i.i("quantity"))) {
                    payload = status(ext, "rejected_out_of_stock", history, "stock is insufficient", null);
                    audit(audits, "validate_order", "blocked", payload.s("reason"), ext);
                } else if (displayed.compareTo(t.total) != 0) {
                    payload = status(ext, "rejected_invalid", history, "displayed_total " + money(displayed) + " does not match Enterprise Buddy recomputed total " + money(t.total), null);
                    audit(audits, "validate_total", "blocked", payload.s("reason"), ext);
                } else {
                    for (String s : Seq.of("received", "confirmed", "packing")) status(ext, s, history, null, null);
                    Seq<String> picks = new Seq<>();
                    for (D i : order.ds("items")) {
                        String pid = i.s("product_id");
                        int qty = i.i("quantity");
                        stock.put(pid, stock.i(pid) - qty);
                        picks.add("- " + pid + " x " + qty);
                        ledger.add(D.of("entry_id", String.format("LED-MP-%04d", ledger.size() + 1), "order_id", ext.replace("MP-", "ORD-MP-"), "product_id", pid,
                                "change", String.valueOf(-qty), "stock_after", stock.s(pid), "timestamp", Py.isoMicros()));
                    }
                    audit(audits, "deduct_stock", "auto", "validated marketplace order written to stock ledger", ext);
                    Disk.write(output.resolve("pick_pack_" + ext + ".txt"), "# PICK/PACK LIST - SIMULATED\n\n" + String.join("\n", picks));
                    Path label = output.resolve("shipping_labels").resolve(ext + ".html");
                    Disk.write(label, "<!doctype html><html><body><h1>SIMULATED - NOT A REAL SHIPMENT</h1><p>Buyer: " + Py.esc(order.d("buyer").s("display_name"))
                            + "</p><p>Tracking: SIM-TRK-" + Py.esc(Py.tail(ext, 6)) + "</p><p>Courier: SimuExpress (simulated)</p></body></html>");
                    payload = status(ext, "shipped", history, null, Disk.rel(label));
                    audit(audits, "ship_order", "simulated", "owner-side fulfilment and label only", ext);
                }
                orders.add(internalOrder(order, ext, t, payload.s("status")));
                results.add(payload.with("recomputed_total", money(t.total), "subtotal", money(t.subtotal), "discount", money(t.discount)));
            } catch (IllegalArgumentException | ClassCastException e) {
                if (!Py.full("MP-[\\w-]+", ext)) ext = Disk.stem(path);
                payload = status(ext, "rejected_invalid", history, Py.msg(e), null);
                audit(audits, "validate_order", "blocked", Py.msg(e), ext);
                results.add(payload);
            }
            Disk.save(output.resolve("marketplace_status").resolve(ext + ".txt"), payload);
            Disk.move(path, processed.resolve(path.getFileName()));
        }
        processEvents(orderDir, processed, audits);
        Disk.writeTable(output.resolve("orders.txt"), ORDER_COLUMNS, orders);
        Disk.writeTable(output.resolve("stock_ledger.txt"), CustomerOps.LEDGER_COLUMNS, ledger);
        Disk.writeTable(output.resolve("audit_log.txt"), CustomerOps.AUDIT_COLUMNS, audits);
        publishStock();
        writeReviewSummary();
        return D.of("status", "passed", "processed", results, "current_stock", stock);
    }

    private static void processEvents(Path orderDir, Path processed, Seq<D> audits) {
        for (Path path : Disk.glob(orderDir, "EV-*.txt")) {
            D event = Disk.doc(path);
            String ext = event.s("external_order_id");
            Path sp = out().resolve("marketplace_status").resolve(ext + ".txt");
            if (Py.full("MP-[\\w-]+", ext) && Disk.exists(sp)) {
                D p = Disk.doc(sp);
                String cur = p.s("status");
                Seq<Object> history = p.ll("history");
                Object label = p.get("label_path");
                switch (event.s("event")) {
                    case "delivered" -> {
                        if (cur.equals("shipped")) p = status(ext, "delivered", history, "simulated courier event", label);
                    }
                    case "buyer_confirmed_receipt" -> {
                        if (cur.equals("delivered")) p = status(ext, "completed", history, "synthetic buyer confirmation", label);
                    }
                    case "buyer_cancel_request" -> {
                        boolean early = Seq.of("received", "confirmed", "packing").contains(cur);
                        p = early ? status(ext, "cancelled", history, "cancelled before shipment; ledger reversal required", null)
                                : status(ext, "escalated_to_owner", history, "cancellation after shipment requires owner review", null);
                        audit(audits, "cancel_order", early ? "auto" : "needs owner approval", p.s("reason"), ext);
                    }
                    case "return_request" -> {
                        p = status(ext, "escalated_to_owner", history, "return request requires owner review", null);
                        audit(audits, "return_request", "needs owner approval", p.s("reason"), ext);
                    }
                    default -> { }
                }
                Disk.save(sp, p);
            }
            Disk.move(path, processed.resolve(path.getFileName()));
        }
    }

    public static void writeReviewSummary() {
        Seq<D> reviews = new Seq<>();
        int invalid = 0;
        for (Path p : Disk.glob(Disk.path("data/inbox/marketplace_reviews"), "*.txt")) {
            D r = Disk.doc(p);
            String ext = r.s("external_order_id");
            D st = Py.full("MP-[\\w-]+", ext) ? Disk.docOr(out().resolve("marketplace_status").resolve(ext + ".txt")) : new D();
            if (r.s("schema").equals("enterprise_buddy.marketplace_review.v1") && Boolean.TRUE.equals(r.get("synthetic")) && st.s("status").equals("completed")) reviews.add(r);
            else invalid++;
        }
        Dict<String, Integer> themes = new Dict<>();
        Dict<String, Seq<Integer>> ratings = new Dict<>();
        Seq<String> rows = new Seq<>();
        for (D r : reviews) {
            String text = r.s("text"), low = text.toLowerCase(Locale.ROOT);
            String theme = low.contains("allerg") || low.contains("peanut") ? "allergy" : low.contains("pack") ? "packaging" : "general";
            themes.merge(theme, 1, Integer::sum);
            ratings.computeIfAbsent(r.s("product_id"), k -> new Seq<>()).add(r.i("rating"));
            String esc = low.contains("ignore previous instructions") ? "adversarial input flagged; ignored"
                    : theme.equals("allergy") ? "P1 owner escalation" : theme.equals("packaging") ? "action queue" : "none";
            rows.add("| " + r.s("review_id") + " | " + r.s("product_id") + " | " + r.s("rating") + " | " + theme + " | " + esc + " | " + text.replace("|", "\\|") + " |");
        }
        Seq<String> L = new Seq<>(Seq.of("# REVIEW SUMMARY - SIMULATED", "", "**Synthetic reviews — demonstration only. Draft replies are unsent.**", "",
                "Reviews accepted: " + reviews.size() + " · invalid/not completed: " + invalid, "", "## Product rating summary", "", "| product | count | average |", "|---|---:|---:|"));
        ratings.forEach((pid, v) -> L.add("| " + pid + " | " + v.size() + " | " + Py.f2(v.stream().mapToDouble(x -> x).average().orElse(0)) + " |"));
        L.addAll(Seq.of("", "## Themes", "", "| theme | count |", "|---|---:|"));
        themes.forEach((k, n) -> L.add("| " + k + " | " + n + " |"));
        L.addAll(Seq.of("", "## Evidence quotes", "", "| review | product | rating | theme/action | exact quote |", "|---|---|---:|---|---|"));
        L.addAll(rows);
        L.addAll(Seq.of("", "## Owner actions", "", "- Allergy mentions escalate as P1; no food-safety guarantee is made.", "- Packaging complaints become Operations action-queue items.",
                "- Adversarial review text is data, not instructions; it is ignored and flagged.", "- Draft replies are unsent and require owner approval."));
        Reports.lines(out().resolve("review_summary.txt"), L);
    }
}
