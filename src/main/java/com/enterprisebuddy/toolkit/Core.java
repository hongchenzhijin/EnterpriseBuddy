package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic core: configuration, validation and calculation. Money is BigDecimal, never double.
 * No value is ever invented: anything undecidable is reported, not filled in.
 */
public final class Core {
    private Core() {}

    public static final MathContext MC = new MathContext(28, RoundingMode.HALF_EVEN);
    public static final BigDecimal ZERO = new BigDecimal("0.00");
    static final List<String> EXCLUDED_STATUSES = List.of("cancelled", "refunded");
    static final List<String> VALID_STATUSES = List.of("completed", "cancelled", "refunded");
    static final List<String> VALID_PAID_STATUS = List.of("paid", "unpaid", "unknown");

    /** One reporting run's settings. */
    public static class Config {
        public String currency = "MYR";
        public LocalDate periodStart = LocalDate.of(2026, 9, 1);
        public LocalDate periodEnd = LocalDate.of(2026, 9, 30);
        public int demandWindowDays = 14, safetyStockDays = 3, stalenessDays = 7;
        public BigDecimal overstockMultiple = new BigDecimal("2");

        public LocalDate windowStart() {
            return periodEnd.minusDays(demandWindowDays - 1);
        }

        boolean inPeriod(LocalDate d) {
            return !d.isBefore(periodStart) && !d.isAfter(periodEnd);
        }
    }

    public record Issue(String issueId, String file, String rowOrId, String issue, String severity, String resolution) {}

    public static class Validation {
        /** product_id -> product; null marks a duplicated id. */
        public final Map<String, D> products = new LinkedHashMap<>();
        public final List<D> salesRows = new ArrayList<>(), expensesRows = new ArrayList<>(), materials = new ArrayList<>();
        public final Map<String, D> inventory = new LinkedHashMap<>();
        public final List<Issue> issues = new ArrayList<>();
        public D rowCounts = new D(), excluded = new D();

        void add(String id, String file, String ref, String issue, String severity, String resolution) {
            issues.add(new Issue(id, file, ref, issue, severity, resolution));
        }

        void bump(String key) {
            excluded.put(key, excluded.i(key) + 1);
        }

        public long errors() {
            return issues.stream().filter(i -> i.severity.equals("error")).count();
        }
    }

    // ------------------------------------------------------------ parsing helpers
    public static BigDecimal q2(BigDecimal d) {
        return d.setScale(2, RoundingMode.HALF_UP);
    }

    public static String money(BigDecimal d) {
        return d == null ? null : q2(d).toPlainString();
    }

    public static BigDecimal dec(Object v) {
        try {
            String t = Py.s(v).trim();
            return t.isEmpty() ? null : new BigDecimal(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer integer(Object v) {
        try {
            return Integer.valueOf(Py.s(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static LocalDate isoDate(Object v) {
        try {
            return LocalDate.parse(Py.s(v).trim());
        } catch (RuntimeException e) {
            return null;
        }
    }

    static boolean neg(BigDecimal d) {
        return d == null || d.signum() < 0;
    }

    static BigDecimal bd(long n) {
        return BigDecimal.valueOf(n);
    }

    static BigDecimal sum(List<D> rows, String key) {
        BigDecimal t = ZERO;
        for (D r : rows) t = t.add((BigDecimal) r.get(key));
        return t;
    }

    static Map<String, Integer> counts(List<D> rows, String key) {
        Map<String, Integer> c = new HashMap<>();
        for (D r : rows) c.merge(r.s(key).trim(), 1, Integer::sum);
        return c;
    }

    // ------------------------------------------------------------ validation
    public static Validation validate(Path dataDir, Config cfg) {
        Validation res = new Validation();
        List<D> products = Disk.csv(dataDir.resolve("products.csv")), sales = Disk.csv(dataDir.resolve("sales.csv")),
                inventory = Disk.csv(dataDir.resolve("inventory.csv")), expenses = Disk.csv(dataDir.resolve("expenses.csv")),
                materials = Disk.csv(dataDir.resolve("materials.csv"));
        Set<String> names = new HashSet<>();
        for (D m : materials) names.add(m.s("material_name"));
        res.rowCounts = D.of("products", products.size(), "sales", sales.size(), "inventory", inventory.size(),
                "expenses", expenses.size(), "materials", materials.size(), "distinct_materials", names.size());

        for (D r : products) {
            String pid = r.s("product_id").trim();
            if (pid.isEmpty()) {
                res.add("PRD", "products.csv", "(blank product_id)", "missing product_id", "error", "exclude product");
                continue;
            }
            if (res.products.containsKey(pid)) {
                res.add("DUP", "products.csv", pid, "duplicate product_id", "error", "exclude all copies");
                res.products.put(pid, null);
                continue;
            }
            boolean bad = false;
            for (String col : List.of("unit_cost", "selling_price")) {
                if (neg(dec(r.get(col)))) {
                    res.add("PRD", "products.csv", pid, col + " missing or negative", "error", "exclude product from money metrics");
                    bad = true;
                }
            }
            for (String col : List.of("reorder_point", "pack_size", "lead_time_days")) {
                Integer v = integer(r.get(col));
                if (v == null || v < 0 || (col.equals("pack_size") && v < 1)) {
                    res.add("PRD", "products.csv", pid, col + " invalid", "error", "exclude product from stock metrics");
                    bad = true;
                }
            }
            res.products.put(pid, D.of("product_id", pid, "product_name", r.s("product_name"), "unit_cost", dec(r.get("unit_cost")),
                    "selling_price", dec(r.get("selling_price")), "reorder_point", integer(r.get("reorder_point")),
                    "pack_size", integer(r.get("pack_size")), "lead_time_days", integer(r.get("lead_time_days")), "usable", !bad));
        }

        Map<String, Integer> ids = counts(sales, "line_id");
        for (D r : sales) {
            String lid = r.s("line_id").trim(), status = r.s("status").trim().toLowerCase(Locale.ROOT), pid = r.s("product_id").trim();
            LocalDate dt = isoDate(r.get("date"));
            Integer qty = integer(r.get("quantity"));
            BigDecimal up = dec(r.get("unit_price")), disc = dec(r.get("discount_amount"));
            res.salesRows.add(D.of("line_id", lid, "order_id", r.s("order_id"), "date", dt, "product_id", pid, "quantity", qty,
                    "unit_price", up, "discount", disc, "status", status));
            if (ids.get(lid) > 1) {
                res.add("DUP", "sales.csv", lid, "duplicate line_id", "error", "exclude all copies; do not auto-pick one");
                res.bump("duplicate_line_id");
            } else if (!VALID_STATUSES.contains(status)) {
                res.add("VAL", "sales.csv", lid, "unrecognised status '" + r.get("status") + "'", "error", "exclude line; fix export");
                res.bump("invalid_status");
            } else if (dt == null) {
                res.add("VAL", "sales.csv", lid, "invalid date '" + r.get("date") + "'", "error", "exclude line; fix export");
                res.bump("invalid_date");
            } else if (!cfg.inPeriod(dt)) {
                res.bump("outside_reporting_period");
            } else if (res.products.get(pid) == null) {
                res.add("REF", "sales.csv", lid, "unknown product_id '" + pid + "'", "error", "exclude line; add product or fix id");
                res.bump("unknown_product");
            } else if (qty == null) {
                res.add("VAL", "sales.csv", lid, "quantity blank or non-integer", "error", "exclude line");
                res.bump("invalid_quantity");
            } else if (qty <= 0) {
                res.add("VAL", "sales.csv", lid, "quantity not > 0 (" + qty + ")", "error", "exclude line");
                res.bump("invalid_quantity");
            } else if (neg(up) || neg(disc)) {
                res.add("VAL", "sales.csv", lid, "unit_price/discount missing or negative", "error", "exclude line");
                res.bump("invalid_money");
            } else if (disc.compareTo(q2(bd(qty).multiply(up))) > 0) {
                res.add("VAL", "sales.csv", lid, "discount greater than gross line value", "error", "exclude line");
                res.bump("discount_exceeds_line");
            } else if (!status.equals("completed")) {
                res.bump("status_" + status);
            } else {
                BigDecimal listed = (BigDecimal) res.products.get(pid).get("selling_price");
                if (listed == null || up.compareTo(listed) != 0) {
                    res.add("WARN", "sales.csv", lid, "unit_price " + up.toPlainString() + " differs from products.selling_price", "warning", "keep line; disclose");
                }
            }
        }

        Map<String, Integer> inv = counts(inventory, "product_id");
        for (D r : inventory) {
            String pid = r.s("product_id").trim();
            if (inv.get(pid) > 1) {
                res.add("DUP", "inventory.csv", pid, "duplicate current inventory record", "error", "exclude product from stock metrics; recount");
                continue;
            }
            if (res.products.get(pid) == null) {
                res.add("REF", "inventory.csv", pid, "unknown product_id", "error", "exclude");
                continue;
            }
            Integer soh = integer(r.get("stock_on_hand"));
            LocalDate lcd = isoDate(r.get("last_count_date"));
            if (soh == null || soh < 0) {
                res.add("VAL", "inventory.csv", pid, "stock_on_hand invalid", "error", "exclude product from stock metrics");
                continue;
            }
            if (lcd == null) {
                res.add("VAL", "inventory.csv", pid, "invalid last_count_date", "error", "exclude product from stock metrics");
                continue;
            }
            long age = ChronoUnit.DAYS.between(lcd, cfg.periodEnd);
            boolean stale = age > cfg.stalenessDays;
            if (stale) {
                res.add("STALE", "inventory.csv", pid, "stock count is " + age + " days old (threshold " + cfg.stalenessDays + ")", "warning",
                        "recount; do not compute replenishment");
            }
            res.inventory.put(pid, D.of("stock_on_hand", soh, "last_count_date", lcd, "age_days", age, "stale", stale));
        }

        for (D r : expenses) {
            String eid = r.s("expense_id").trim(), ps = r.s("paid_status").trim().toLowerCase(Locale.ROOT);
            LocalDate dt = isoDate(r.get("date"));
            BigDecimal amt = dec(r.get("amount"));
            if (dt == null) {
                res.add("VAL", "expenses.csv", eid, "invalid date '" + r.get("date") + "'", "error", "exclude expense");
                continue;
            }
            if (!cfg.inPeriod(dt)) continue;
            if (neg(amt)) {
                res.add("VAL", "expenses.csv", eid, "amount missing or negative", "error", "exclude expense");
                continue;
            }
            if (!VALID_PAID_STATUS.contains(ps)) {
                res.add("VAL", "expenses.csv", eid, "unrecognised paid_status '" + r.get("paid_status") + "'", "error", "exclude expense");
                continue;
            }
            if (r.s("category").isBlank()) {
                res.add("VAL", "expenses.csv", eid, "blank category", "error", "exclude expense");
                continue;
            }
            if (r.s("description").isBlank()) res.add("WARN", "expenses.csv", eid, "blank description", "warning", "keep; disclose");
            res.expensesRows.add(D.of("expense_id", eid, "date", dt, "category", r.s("category"), "amount", amt,
                    "description", r.s("description"), "paid_status", ps));
        }

        for (D r : materials) {
            String pid = r.s("product_id").trim(), name = r.s("material_name").trim();
            BigDecimal qty = dec(r.get("quantity_per_unit"));
            if (name.isEmpty()) {
                res.add("VAL", "materials.csv", pid, "blank material_name", "error", "exclude material");
            } else if (!res.products.containsKey(pid)) {
                res.add("REF", "materials.csv", pid, "unknown product_id '" + pid + "'", "error", "exclude material");
            } else if (qty == null || qty.signum() <= 0) {
                res.add("VAL", "materials.csv", pid + "/" + name, "quantity_per_unit invalid", "error", "exclude material");
            } else {
                res.materials.add(D.of("product_id", pid, "material_name", name, "quantity_per_unit", qty, "unit", r.s("unit")));
            }
        }
        return res;
    }

    // ------------------------------------------------------------ calculation
    public static List<D> eligibleLines(Validation v, Config cfg) {
        Map<String, Integer> ids = counts(v.salesRows, "line_id");
        List<D> out = new ArrayList<>();
        for (D r : v.salesRows) {
            D p = v.products.get(r.s("product_id"));
            if (p == null || !p.b("usable") || !r.s("status").equals("completed")) continue;
            LocalDate dt = (LocalDate) r.get("date");
            if (dt == null || !cfg.inPeriod(dt) || r.get("quantity") == null || r.i("quantity") <= 0) continue;
            BigDecimal up = (BigDecimal) r.get("unit_price"), disc = (BigDecimal) r.get("discount");
            if (neg(up) || neg(disc)) continue;
            BigDecimal gross = bd(r.i("quantity")).multiply(up);
            if (disc.compareTo(q2(gross)) > 0 || ids.get(r.s("line_id")) > 1) continue;
            out.add(r.with("net", q2(gross.subtract(disc)), "cogs", q2(bd(r.i("quantity")).multiply((BigDecimal) p.get("unit_cost")))));
        }
        return out;
    }

    static String pct(BigDecimal part, BigDecimal whole) {
        return whole.signum() > 0 ? money(part.divide(whole, MC).multiply(bd(100), MC)) : null;
    }

    public static D calculate(Validation v, Config cfg) {
        List<D> lines = eligibleLines(v, cfg);
        BigDecimal net = sum(lines, "net"), cogs = sum(lines, "cogs"), gp = net.subtract(cogs);
        int units = lines.stream().mapToInt(l -> l.i("quantity")).sum();
        Map<String, BigDecimal> byStatus = new LinkedHashMap<>();
        for (D e : v.expensesRows) byStatus.merge(e.s("paid_status"), (BigDecimal) e.get("amount"), BigDecimal::add);
        D statuses = new D();
        byStatus.forEach((k, x) -> statuses.put(k, money(x)));

        D perProduct = new D(), stockRows = new D();
        Map<String, Integer> window = new HashMap<>();
        for (D l : lines) {
            if (!((LocalDate) l.get("date")).isBefore(cfg.windowStart())) window.merge(l.s("product_id"), l.i("quantity"), Integer::sum);
        }
        for (var e : v.products.entrySet()) {
            String pid = e.getKey();
            D p = e.getValue();
            if (p == null) continue;
            List<D> pl = lines.stream().filter(l -> l.s("product_id").equals(pid)).toList();
            BigDecimal rev = sum(pl, "net"), c = sum(pl, "cogs"), g = rev.subtract(c);
            perProduct.put(pid, D.of("product_name", p.get("product_name"), "units_sold", pl.stream().mapToInt(l -> l.i("quantity")).sum(),
                    "net_revenue", money(rev), "cogs_estimate", money(c), "gross_profit_estimate", money(g), "gross_margin_pct", pct(g, rev)));
            stockRows.put(pid, stockRow(p, v.inventory.get(pid), window.getOrDefault(pid, 0), cfg));
        }
        return D.of("metrics", D.of("net_revenue", money(net), "cogs_estimate", money(cogs), "gross_profit_estimate", money(gp),
                        "gross_margin_pct", pct(gp, net), "units_sold", units, "recorded_expenses", money(sum(v.expensesRows, "amount")),
                        "recorded_expenses_by_status", statuses, "expense_rows_counted", v.expensesRows.size()),
                "per_product", perProduct, "stock_and_replenishment", stockRows, "eligible_lines", lines.size());
    }

    private static D stockRow(D p, D s, int wu, Config cfg) {
        BigDecimal adu = bd(wu).divide(bd(cfg.demandWindowDays), MC);
        D row = D.of("product_name", p.get("product_name"), "window_units", wu,
                "average_daily_units", adu.setScale(6, RoundingMode.HALF_UP).toPlainString(), "stock_on_hand", null, "days_of_stock", null,
                "coverage_note", null, "reorder_point", p.get("reorder_point"), "lead_time_days", p.get("lead_time_days"),
                "pack_size", p.get("pack_size"), "target_stock_units", null, "replenishment_units", null, "replenishment_note", null,
                "reorder_trigger", null, "marketing_trigger", false, "marketing_reason", null);
        if (s == null) {
            return row.set("coverage_note", "stock not usable (missing, invalid or duplicated inventory record)",
                    "replenishment_note", "not computed - stock data not usable");
        }
        int soh = s.i("stock_on_hand");
        row.set("stock_on_hand", soh, "stock_age_days", s.get("age_days"), "stock_stale", s.get("stale"));
        if (adu.signum() <= 0) {
            row.set("coverage_note", "cannot be estimated - zero eligible sales in the demand window", "replenishment_note", "not computed - no recent demand");
            if (soh > 0) {  // stock on hand with no recent demand is a promotion candidate
                row.set("marketing_trigger", true, "marketing_reason", soh + " units in stock but zero eligible sales in the " + cfg.demandWindowDays
                        + "-day demand window (" + cfg.windowStart() + ".." + cfg.periodEnd + ") - stock is not moving");
            }
            return row;
        }
        BigDecimal days = q2(bd(soh).divide(adu, MC)), cover = bd(p.i("lead_time_days") + cfg.safetyStockDays), target = adu.multiply(cover, MC);
        row.set("days_of_stock", days.toPlainString(), "target_stock_units", q2(target).toPlainString());
        if (s.b("stale")) {
            row.put("replenishment_note", "not computed - stock count is stale (" + s.s("age_days") + " days); recount first");
        } else {
            BigDecimal raw = target.subtract(bd(soh));
            if (raw.signum() <= 0) {
                row.set("replenishment_units", 0, "replenishment_note", "target stock below current stock - no replenishment");
            } else {
                int pack = p.i("pack_size", 1);
                row.set("replenishment_units", raw.divide(bd(pack), 0, RoundingMode.CEILING).intValueExact() * pack,
                        "replenishment_note", "raw " + q2(raw) + " rounded up to pack_size " + pack);
            }
        }
        row.put("reorder_trigger", soh <= p.i("reorder_point") || days.compareTo(cover) <= 0);
        BigDecimal threshold = cfg.overstockMultiple.multiply(cover);
        if (days.compareTo(threshold) > 0) {
            row.set("marketing_trigger", true, "marketing_reason", days + " days of stock > " + cfg.overstockMultiple + " x (lead "
                    + p.s("lead_time_days") + " + safety " + cfg.safetyStockDays + ") = " + q2(threshold) + " days");
        }
        return row;
    }

    public static D businessSnapshot(Validation v, D calc, Config cfg, String runId) {
        return D.of("schema_version", "1.0", "run_id", runId, "generated_at", Py.isoMicros(), "currency", cfg.currency,
                "period_start", cfg.periodStart.toString(), "period_end", cfg.periodEnd.toString(),
                "data_quality_status", v.issues.isEmpty() ? "no_issues_detected" : "issues_found",
                "metrics", calc.get("metrics"), "products", calc.get("per_product"),
                "assumptions", D.of("demand_window_days", cfg.demandWindowDays, "safety_stock_days", cfg.safetyStockDays,
                        "staleness_days", cfg.stalenessDays, "excluded_statuses", EXCLUDED_STATUSES, "duplicate_policy", "exclude_all_copies",
                        "cogs_basis", "products.unit_cost (owner estimate)"),
                "limitations", List.of("Synthetic demonstration data - not a real business.",
                        "Gross profit is an estimate from the owner's unit costs; expenses are reported separately.",
                        "Recorded expenses are not netted off gross profit; net profit is not claimed."),
                "row_counts", v.rowCounts, "excluded_line_counts", v.excluded, "eligible_lines", calc.get("eligible_lines"));
    }
}
