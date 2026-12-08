package com.enterprisebuddy.console;

import com.enterprisebuddy.toolkit.Core;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.cut;

/**
 * Money Flow: every ringgit in and out of one business. Payment feeds are SIMULATED and seeded when connected; bank logins,
 * card numbers and e-wallet PINs are never asked for or stored.
 */
public final class Money {
    private Money() {}

    public static final D METHODS = D.of("bank", "Online banking (DuitNow / FPX)", "tng", "Touch 'n Go eWallet", "cash", "Cash", "qr", "DuitNow QR", "card", "Card", "other", "Other");

    /** A stable number from text, for repeatable synthetic data. */
    static int pick(String seed, int n) {
        return new BigInteger(Py.hash("MD5", seed.getBytes(StandardCharsets.UTF_8)), 16).mod(BigInteger.valueOf(n)).intValue();
    }

    private static void append(List<D> more) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("money.json");
            rows.addAll(more);
            Store.write("money.json", rows);
        }
    }

    /** A manual line. An optional material and quantity on money out also tops up Inventory. */
    public static D addEntry(String bid, D e) {
        String dir = List.of("in", "income", "received").contains(e.s("direction").toLowerCase(Locale.ROOT)) ? "in" : "out";
        double amount = Py.num(e.get("amount"), Double.NaN);
        if (Double.isNaN(amount) || Double.isInfinite(amount)) throw new IllegalArgumentException("Give the amount in MYR.");
        amount = Py.round(amount, 2);
        if (amount <= 0) throw new IllegalArgumentException("The amount must be more than zero.");
        String m = e.s("method", "cash").toLowerCase(Locale.ROOT), start = cut(m, 4);
        String method = METHODS.containsKey(m) ? m : METHODS.keySet().stream().filter(k -> METHODS.s(k).toLowerCase(Locale.ROOT).startsWith(start)).findFirst().orElse("other");
        D row = D.of("id", "M" + Py.hex(6), "business_id", bid, "date", Settings.day(e.get("date")), "direction", dir, "amount", amount, "method", method,
                "category", cut(e.s("category", dir.equals("out") ? "Ingredients" : "Sales"), 40), "party", cut(e.s("party"), 80), "note", cut(e.s("note"), 200), "source", "manual", "created_at", Py.iso());
        String mat = e.s("material").trim();
        double q = Py.num(e.s("qty").isEmpty() ? null : e.get("qty"), Double.NaN);
        if (dir.equals("out") && !mat.isEmpty() && !Double.isNaN(q)) {
            D cur = Automations.stockOf(bid, mat);
            String unit = e.s("unit", cur == null ? "" : cur.s("unit"));
            Automations.setStock(bid, mat, D.of("qty", (cur == null ? 0 : cur.f("qty")) + q, "unit", unit));
            row.set("material", mat, "qty", q, "unit", unit);
        }
        append(List.of(row));
        return row;
    }

    /** Money out for an approved auto-reorder that buys from a supplier listing. */
    static void addReorder(D o) {
        append(List.of(D.of("id", "M" + Py.hex(6), "business_id", o.s("business_id"), "date", Py.now().toLocalDate().toString(), "direction", "out", "amount", Py.round(o.f("total_myr"), 2), "method", "bank",
                "category", "Ingredients", "party", cut(o.s("supplier"), 80), "note", "Auto-reorder: " + o.s("quantity") + " " + o.s("material"), "source", "auto-reorder", "created_at", Py.iso())));
    }

    public static D deleteEntry(String id) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("money.json");
            D hit = rows.stream().filter(r -> r.s("id").equals(id)).findFirst().orElse(null);
            if (hit != null) {
                rows.remove(hit);
                Store.write("money.json", rows);
            }
            return hit;
        }
    }

    // ------------------------------------------------------------ payment feeds (simulated bank / e-wallet)
    /** Once per feed: payments that match customer orders, plus two plain transfers (SYNTHETIC). */
    public static void seedFeed(String bid, String app) {
        String source = "feed:" + app;
        if (Store.rows("money.json").stream().anyMatch(r -> r.s("business_id").equals(bid) && r.s("source").equals(source))) return;
        List<D> out = new ArrayList<>();
        int n = 0;
        for (D o : Inbox.orders(bid, null)) {
            if (o.s("status").equals("cancelled")) continue;
            boolean odd = (pick(bid + app + o.s("id"), 2) + n++) % 2 == 1;
            if (odd != app.equals("bank") || o.f("total") <= 0) continue;  // split orders between the two feeds
            out.add(D.of("id", "M" + Py.hex(6), "business_id", bid, "date", cut(o.s("created_at"), 10), "direction", "in", "amount", Py.round(o.f("total"), 2), "method", app, "category", "Customer order",
                    "party", o.s("customer"), "note", "Payment for order " + o.s("id"), "order_id", o.s("id"), "source", source, "synthetic", true, "created_at", Py.iso()));
        }
        for (int k = 0; k < 2; k++) {
            int h = pick(bid + app + "x" + k, 30);
            out.add(D.of("id", "M" + Py.hex(6), "business_id", bid, "date", Py.now().toLocalDate().minusDays(1 + h % 6).toString(), "direction", "in", "amount", new double[]{12, 15.5, 8, 21, 6.5}[h % 5],
                    "method", app, "category", "Sales", "party", List.of("Nurul", "Jia Hui", "Kumar", "Farah", "Daniel").get(h % 5) + " (demo)",
                    "note", List.of("kuih order", "snack box", "lunch pre-order", "bazaar sale", "pickup").get(h % 5), "source", source, "synthetic", true, "created_at", Py.iso()));
        }
        append(out);
    }

    // ------------------------------------------------------------ the ledger
    /** Campus Crumb's synthetic September: validated sales per day (in) and validated expenses (out). */
    private static List<D> sampleLines() {
        List<D> out = new ArrayList<>();
        Dashboard.Sales s = Dashboard.sales();
        Map<LocalDate, BigDecimal> day = new TreeMap<>();
        for (D r : s.lines()) day.merge((LocalDate) r.get("date"), (BigDecimal) r.get("net"), BigDecimal::add);
        day.forEach((d, a) -> out.add(D.of("id", "SALES-" + d, "date", d.toString(), "direction", "in", "amount", a.doubleValue(), "method", "cash", "category", "Sales", "party", "Stall sales (daily total)",
                "note", "", "source", "sales records", "synthetic", true)));
        for (D e : s.v().expensesRows) {
            boolean paid = e.s("paid_status").equals("paid");
            out.add(D.of("id", e.s("expense_id", "E"), "date", e.s("date"), "direction", "out", "amount", Py.round(((BigDecimal) e.get("amount")).doubleValue(), 2), "method", paid ? "bank" : "other",
                    "category", e.s("category", "Other"), "party", "", "note", e.s("description") + (paid ? "" : " (" + e.s("paid_status") + ")"), "source", "expenses", "synthetic", true));
        }
        return out;
    }

    private static List<D> rowsFor(String bid) {
        List<D> rows = Store.rows("money.json");
        rows.removeIf(r -> !r.s("business_id").equals(bid));
        Set<String> paid = new HashSet<>();
        for (D r : rows) if (r.b("order_id")) paid.add(r.s("order_id"));
        for (D o : Inbox.orders(bid, "done")) {
            if (paid.contains(o.s("id")) || !o.b("total")) continue;
            rows.add(D.of("id", o.s("id"), "date", cut(o.s("updated_at", o.s("created_at")), 10), "direction", "in", "amount", Py.round(o.f("total"), 2), "method", "cash", "category", "Customer order",
                    "party", o.s("customer"), "note", "Order " + o.s("id") + " (" + o.s("channel") + ")", "source", "completed order"));
        }
        for (D s : Settings.sales(bid)) {
            rows.add(D.of("id", s.s("id"), "date", s.s("date"), "direction", "in", "amount", Py.round(s.i("qty") * s.f("price"), 2), "method", "cash", "category", "Sales", "party", s.s("channel"),
                    "note", s.s("qty") + "× " + s.s("item"), "source", "recorded sale"));
        }
        if (Workspace.biz(bid).b("uses_sample_data")) {
            rows.addAll(sampleLines());
            for (D p : Store.objOr(Disk.path("data/output/purchase_orders.json")).ds("purchase_orders")) {
                if (!List.of("paid", "received").contains(p.s("status"))) continue;
                rows.add(D.of("id", p.s("order_id"), "date", cut(p.s("paid_at"), 10), "direction", "out", "amount", Py.round(p.f("total"), 2), "method", "bank", "category", "Ingredients", "party", p.s("supplier_name"),
                        "note", "Supplier order: " + p.ds("lines").stream().map(l -> l.s("material")).collect(Collectors.joining(", ")), "source", "automation (simulated payment)"));
            }
        }
        return rows;
    }

    private static List<D> ranked(D sums, String key) {
        List<D> out = new ArrayList<>();
        for (String k : sums.keySet()) out.add(D.of(key, k, "amount", Py.round(sums.f(k), 2)));
        out.sort(Comparator.comparing(x -> -x.f("amount")));
        return out;
    }

    public static D ledger(String bid) {
        boolean all = bid.equals(Workspace.ALL);
        List<D> rows = new ArrayList<>();
        if (all) for (D b : Workspace.businesses()) for (D r : rowsFor(b.s("id"))) rows.add(r.with("business_id", b.s("id"), "business", b.s("name")));
        else rows = rowsFor(bid);
        rows.sort(Comparator.comparing((D r) -> r.s("date")).thenComparing(r -> r.s("created_at")).reversed());
        double in = 0, out = 0;
        D byMethod = new D(), byCat = new D();
        Map<String, double[]> byDay = new TreeMap<>();
        for (D r : rows) {
            boolean i = r.s("direction").equals("in");
            double a = r.f("amount");
            String method = METHODS.s(r.s("method"), r.s("method"));
            if (i) {
                in += a;
                byMethod.put(method, byMethod.f(method) + a);
            } else {
                out += a;
                byCat.put(r.s("category"), byCat.f(r.s("category")) + a);
            }
            byDay.computeIfAbsent(r.s("date"), k -> new double[2])[i ? 0 : 1] += a;
        }
        List<D> daily = new ArrayList<>();
        byDay.forEach((d, v) -> daily.add(D.of("date", d, "in", Py.round(v[0], 2), "out", Py.round(v[1], 2), "net", Py.round(v[0] - v[1], 2))));
        D feeds = new D();
        if (!all) for (D c : Settings.connections(bid)) if (c.s("kind").equals("payments")) feeds.put(c.s("id"), c.get("connected"));
        in = Py.round(in, 2);
        out = Py.round(out, 2);
        return D.of("business_id", bid, "entries", rows, "totals", D.of("in", in, "out", out, "net", Py.round(in - out, 2), "count", rows.size()), "in_by_method", ranked(byMethod, "method"),
                "out_by_category", ranked(byCat, "category"), "daily", Py.last(daily, 30), "methods", METHODS, "in_categories", List.of("Sales", "Customer order", "Deposit", "Other"),
                "out_categories", List.of("Ingredients", "Packaging", "Rent / stall", "Transport", "Marketing", "Equipment", "Wages", "Other"), "feeds", feeds);
    }
}
