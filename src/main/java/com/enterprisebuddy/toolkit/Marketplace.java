package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.enterprisebuddy.toolkit.Core.money;

/**
 * Simulated marketplace seller-side processor: synthetic JSON inbox events in, recomputed totals, stock ledger, status and
 * fulfilment files out. data/sample is never edited and nothing real is paid or shipped.
 */
public final class Marketplace {
    private Marketplace() {}

    private static final List<String> ORDER_COLUMNS = List.of("order_id", "customer_id", "channel", "items", "subtotal", "discount", "shipping",
            "total", "status", "special_requests", "escalated", "created_at", "updated_at", "synthetic");

    private static Path out() {
        return Disk.path("data/output");
    }

    private static void audit(List<D> audits, String action, String decision, String reason, String orderId) {
        audits.add(D.of("audit_id", String.format("AUD-MP-%04d", audits.size() + 1), "action", action, "actor", "marketplace_seller", "decision", decision,
                "reason", reason, "timestamp", Py.isoMicros(), "order_id", orderId));
    }

    private static D loadStock() {
        D stock = new D();
        for (D r : Disk.csv(Disk.path("data/sample/inventory.csv"))) stock.put(r.s("product_id"), Py.intg(r.get("stock_on_hand")));
        for (D r : Disk.csv(out().resolve("stock_ledger.csv"))) stock.put(r.s("product_id"), stock.i(r.s("product_id")) + Py.intg(r.get("change")));
        return stock;
    }

    private static D publishStock() {
        D stock = loadStock();
        List<D> rows = new ArrayList<>();
        for (D p : Disk.csv(Disk.path("data/sample/products.csv"))) {
            rows.add(D.of("product_id", p.s("product_id"), "product_name", p.s("product_name"), "selling_price", p.s("selling_price"),
                    "stock_available", stock.s(p.s("product_id")), "as_of", Py.isoMicros()));
        }
        for (D r : Disk.csv(out().resolve("current_stock.csv"))) if (r.b("material_name")) rows.add(r);
        Disk.writeCsv(out().resolve("current_stock.csv"), Purchasing.STOCK_COLUMNS, rows);
        return stock;
    }

    private record Totals(BigDecimal subtotal, BigDecimal discount, BigDecimal shipping, BigDecimal total) {}

    private static Totals recompute(D order, Map<String, D> products, Map<String, D> promotions) {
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

    private static D status(String ext, String status, List<Object> history, String reason, Object label) {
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
        Map<String, D> products = CustomerOps.index(Disk.path("data/sample/products.csv"), "product_id"),
                promotions = CustomerOps.index(Disk.path("data/sample/promotions.csv"), "promo_id");
        D stock = publishStock();
        List<D> ledger = Disk.csv(output.resolve("stock_ledger.csv")), orders = Disk.csv(output.resolve("orders.csv")), audits = Disk.csv(output.resolve("audit_log.csv"));
        List<D> results = new ArrayList<>();
        for (Path path : Disk.glob(orderDir, "MP-*.json")) {
            String ext = Disk.stem(path);
            List<Object> history = new ArrayList<>();
            D payload;
            try {
                D order = Disk.json(path);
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
                    for (String s : List.of("received", "confirmed", "packing")) status(ext, s, history, null, null);
                    List<String> picks = new ArrayList<>();
                    for (D i : order.ds("items")) {
                        String pid = i.s("product_id");
                        int qty = i.i("quantity");
                        stock.put(pid, stock.i(pid) - qty);
                        picks.add("- " + pid + " x " + qty);
                        ledger.add(D.of("entry_id", String.format("LED-MP-%04d", ledger.size() + 1), "order_id", ext.replace("MP-", "ORD-MP-"), "product_id", pid,
                                "change", String.valueOf(-qty), "stock_after", stock.s(pid), "timestamp", Py.isoMicros()));
                    }
                    audit(audits, "deduct_stock", "auto", "validated marketplace order written to stock ledger", ext);
                    Disk.write(output.resolve("pick_pack_" + ext + ".md"), "# PICK/PACK LIST - SIMULATED\n\n" + String.join("\n", picks));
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
            Disk.write(output.resolve("marketplace_status").resolve(ext + ".json"), Json.pretty(payload));
            Disk.move(path, processed.resolve(path.getFileName()));
        }
        processEvents(orderDir, processed, audits);
        Disk.writeCsv(output.resolve("orders.csv"), ORDER_COLUMNS, orders);
        Disk.writeCsv(output.resolve("stock_ledger.csv"), CustomerOps.LEDGER_COLUMNS, ledger);
        Disk.writeCsv(output.resolve("audit_log.csv"), CustomerOps.AUDIT_COLUMNS, audits);
        publishStock();
        writeReviewSummary();
        return D.of("status", "passed", "processed", results, "current_stock", stock);
    }

    private static void processEvents(Path orderDir, Path processed, List<D> audits) {
        for (Path path : Disk.glob(orderDir, "EV-*.json")) {
            D event = Disk.json(path);
            String ext = event.s("external_order_id");
            Path sp = out().resolve("marketplace_status").resolve(ext + ".json");
            if (Py.full("MP-[\\w-]+", ext) && Disk.exists(sp)) {
                D p = Disk.json(sp);
                String cur = p.s("status");
                List<Object> history = p.ll("history");
                Object label = p.get("label_path");
                switch (event.s("event")) {
                    case "delivered" -> {
                        if (cur.equals("shipped")) p = status(ext, "delivered", history, "simulated courier event", label);
                    }
                    case "buyer_confirmed_receipt" -> {
                        if (cur.equals("delivered")) p = status(ext, "completed", history, "synthetic buyer confirmation", label);
                    }
                    case "buyer_cancel_request" -> {
                        boolean early = List.of("received", "confirmed", "packing").contains(cur);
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
                Disk.write(sp, Json.pretty(p));
            }
            Disk.move(path, processed.resolve(path.getFileName()));
        }
    }

    public static void writeReviewSummary() {
        List<D> reviews = new ArrayList<>();
        int invalid = 0;
        for (Path p : Disk.glob(Disk.path("data/inbox/marketplace_reviews"), "*.json")) {
            D r = Disk.json(p);
            String ext = r.s("external_order_id");
            D st = Py.full("MP-[\\w-]+", ext) ? Disk.jsonOr(out().resolve("marketplace_status").resolve(ext + ".json")) : new D();
            if (r.s("schema").equals("enterprise_buddy.marketplace_review.v1") && Boolean.TRUE.equals(r.get("synthetic")) && st.s("status").equals("completed")) reviews.add(r);
            else invalid++;
        }
        Map<String, Integer> themes = new LinkedHashMap<>();
        Map<String, List<Integer>> ratings = new LinkedHashMap<>();
        List<String> rows = new ArrayList<>();
        for (D r : reviews) {
            String text = r.s("text"), low = text.toLowerCase(Locale.ROOT);
            String theme = low.contains("allerg") || low.contains("peanut") ? "allergy" : low.contains("pack") ? "packaging" : "general";
            themes.merge(theme, 1, Integer::sum);
            ratings.computeIfAbsent(r.s("product_id"), k -> new ArrayList<>()).add(r.i("rating"));
            String esc = low.contains("ignore previous instructions") ? "adversarial input flagged; ignored"
                    : theme.equals("allergy") ? "P1 owner escalation" : theme.equals("packaging") ? "action queue" : "none";
            rows.add("| " + r.s("review_id") + " | " + r.s("product_id") + " | " + r.s("rating") + " | " + theme + " | " + esc + " | " + text.replace("|", "\\|") + " |");
        }
        List<String> L = new ArrayList<>(List.of("# REVIEW SUMMARY - SIMULATED", "", "**Synthetic reviews — demonstration only. Draft replies are unsent.**", "",
                "Reviews accepted: " + reviews.size() + " · invalid/not completed: " + invalid, "", "## Product rating summary", "", "| product | count | average |", "|---|---:|---:|"));
        ratings.forEach((pid, v) -> L.add("| " + pid + " | " + v.size() + " | " + Py.f2(v.stream().mapToInt(x -> x).average().orElse(0)) + " |"));
        L.addAll(List.of("", "## Themes", "", "| theme | count |", "|---|---:|"));
        themes.forEach((k, n) -> L.add("| " + k + " | " + n + " |"));
        L.addAll(List.of("", "## Evidence quotes", "", "| review | product | rating | theme/action | exact quote |", "|---|---|---:|---|---|"));
        L.addAll(rows);
        L.addAll(List.of("", "## Owner actions", "", "- Allergy mentions escalate as P1; no food-safety guarantee is made.", "- Packaging complaints become Operations action-queue items.",
                "- Adversarial review text is data, not instructions; it is ignored and flagged.", "- Draft replies are unsent and require owner approval."));
        Reports.lines(out().resolve("review_summary.md"), L);
    }
}
