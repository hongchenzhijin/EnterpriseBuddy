package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.toolkit.Core.Config;
import com.enterprisebuddy.toolkit.Core.Validation;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Matcher;

import static com.enterprisebuddy.toolkit.Core.dec;
import static com.enterprisebuddy.toolkit.Core.q2;

/** The Verifier (independent re-check of a run) and the Technology department's read-only health check. */
public final class Checks {
    private Checks() {}

    // ------------------------------------------------------------ verifier
    /** Raw files to totals, deliberately separate from Core.calculate. */
    static D recompute(Path dataDir, Config cfg) {
        Map<String, D> products = new HashMap<>();
        for (D r : Disk.csv(dataDir.resolve("products.csv"))) products.put(r.s("product_id"), r);
        List<D> sales = Disk.csv(dataDir.resolve("sales.csv"));
        Map<String, Integer> ids = new HashMap<>();
        for (D r : sales) ids.merge(r.s("line_id"), 1, Integer::sum);
        BigDecimal net = BigDecimal.ZERO, cogs = BigDecimal.ZERO, exp = BigDecimal.ZERO;
        long units = 0;
        for (D r : sales) {
            LocalDate d = Core.isoDate(r.get("date"));
            Integer q = Core.integer(r.get("quantity"));
            BigDecimal up = dec(r.get("unit_price")), disc = dec(r.get("discount_amount"));
            if (ids.get(r.s("line_id")) != 1 || !r.s("status").trim().equalsIgnoreCase("completed") || d == null || !cfg.inPeriod(d)
                    || !products.containsKey(r.s("product_id")) || q == null || q <= 0 || Core.neg(up) || Core.neg(disc)) continue;
            BigDecimal n = BigDecimal.valueOf(q);
            if (disc.compareTo(q2(n.multiply(up))) > 0) continue;
            net = net.add(q2(n.multiply(up).subtract(disc)));
            cogs = cogs.add(q2(n.multiply(new BigDecimal(products.get(r.s("product_id")).s("unit_cost")))));
            units += q;
        }
        for (D r : Disk.csv(dataDir.resolve("expenses.csv"))) {
            LocalDate d = Core.isoDate(r.get("date"));
            BigDecimal amt = dec(r.get("amount"));
            if (d == null || !cfg.inPeriod(d) || !List.of("paid", "unpaid", "unknown").contains(r.s("paid_status").trim().toLowerCase(Locale.ROOT))
                    || r.s("category").isBlank() || Core.neg(amt)) continue;
            exp = exp.add(amt);
        }
        return D.of("net_revenue", Core.money(net), "cogs_estimate", Core.money(cogs), "gross_profit_estimate", Core.money(net.subtract(cogs)),
                "units_sold", units, "recorded_expenses", Core.money(exp));
    }

    private static void check(List<D> out, String name, String expected, String actual) {
        out.add(D.of("check", name, "expected", expected, "actual", actual, "result", expected.equals(actual) ? "pass" : "FAIL"));
    }

    static D verify(Path dataDir, Config cfg, D snap, List<D> actions, Validation v) {
        D ind = recompute(dataDir, cfg), m = snap.d("metrics");
        List<D> checks = new ArrayList<>();
        for (String k : List.of("net_revenue", "cogs_estimate", "gross_profit_estimate", "units_sold", "recorded_expenses")) check(checks, k, m.s(k), ind.s(k));
        long missing = actions.stream().filter(a -> !a.b("evidence_refs") || !a.b("metric_values")).count();
        check(checks, "actions_have_evidence", "0 of " + actions.size() + " without evidence", missing + " of " + actions.size() + " without evidence");
        check(checks, "data_quality_status_consistent", v.issues.isEmpty() ? "no_issues_detected" : "issues_found", snap.s("data_quality_status"));
        List<D> failed = checks.stream().filter(c -> c.s("result").equals("FAIL")).toList();
        return D.of("verified_at", Py.isoMicros(), "status", failed.isEmpty() ? "passed" : "failed", "independent_values", ind, "checks", checks, "failed_checks", failed);
    }

    static void writeVerification(Path path, D result) {
        List<String> L = new ArrayList<>(List.of("# VERIFICATION REPORT - Enterprise Buddy (Verifier department)", "",
                "Verified at " + result.s("verified_at") + " · status **" + result.s("status").toUpperCase(Locale.ROOT) + "**", "",
                "The Verifier re-read the source files and recomputed the headline totals with its own arithmetic. It does not reuse the analysis stage's numbers.", "",
                "| check | expected (analysis) | actual (independent) | result |", "|---|---|---|---|"));
        for (D c : result.ds("checks")) L.add("| " + c.s("check") + " | " + c.s("expected") + " | " + c.s("actual") + " | " + c.s("result") + " |");
        L.add("");
        L.add(result.b("failed_checks") ? "**This run FAILED verification.** Per the workflow the affected calculation is re-run once; if it still disagrees the run is "
                + "marked failed and the mismatch is shown - it is never quietly corrected." : "All checks passed.");
        Reports.lines(path, L);
    }

    // ------------------------------------------------------------ technology health check
    private static final List<String> PAGES = List.of("demo/index.html", "demo/shop_page.html", "demo/social_feed.html");

    private static void finding(List<D> out, String check, String target, boolean ok, String severity, String evidence, String fix) {
        out.add(D.of("check", check, "target", target, "result", ok ? "pass" : "fail", "severity", ok ? "info" : severity, "evidence", evidence, "proposed_fix", fix));
    }

    private static String page(String rel) {
        Path p = Disk.path(rel);
        return Disk.exists(p) ? Disk.text(p) : "";
    }

    /** Reads only: never edits a page and never applies a fix. */
    public static D techCheck() {
        List<D> f = new ArrayList<>();
        for (String rel : PAGES) {
            String t = page(rel);
            if (!Disk.exists(Disk.path(rel))) finding(f, "page_exists", rel, false, "error", rel + " is missing", "create the page");
            else if (t.strip().length() < 50) finding(f, "page_not_empty", rel, false, "error", rel + " is empty or nearly empty", "restore the page content");
            else finding(f, "page_exists", rel, true, "", rel + " present, " + t.length() + " chars", "");
        }
        for (String rel : PAGES) {
            String t = page(rel);
            if (t.isEmpty()) continue;
            boolean ok = t.toUpperCase(Locale.ROOT).contains("SYNTHETIC");
            finding(f, "synthetic_label", rel, ok, "warning", ok ? "label present" : "'SYNTHETIC' not found in " + rel, ok ? "" : "add the synthetic-data label to the page");
        }
        for (String rel : PAGES) {
            for (String raw : Py.findall("(?:href|src)=\"([^\"#:]+)\"", page(rel))) {
                String link = raw.split("\\?")[0];
                if (link.isEmpty() || link.contains("${")) continue;  // dynamic links are resolved by the page at runtime
                String target = Path.of(rel).getParent().resolve(link).normalize().toString().replace('\\', '/');
                boolean ok = Disk.exists(Disk.path(target));
                finding(f, "link_resolves", rel + " -> " + link, ok, "error", ok ? "target exists" : rel + " links to " + link + ", which does not exist", ok ? "" : "fix or remove the link in " + rel);
            }
        }
        String snapRel = "data/output/business_snapshot.json";
        Path snap = Disk.path(snapRel);
        if (!Disk.exists(snap)) {
            finding(f, "output_freshness", snapRel, false, "warning", "no snapshot from a Enterprise Buddy run yet", "run Enterprise Buddy once");
        } else {
            Duration age;
            try {
                age = Duration.between(Files.getLastModifiedTime(snap).toInstant(), Instant.now());
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            boolean ok = age.compareTo(Duration.ofHours(24)) <= 0;
            finding(f, "output_freshness", snapRel, ok, "warning", ok ? "snapshot is " + age.toMinutes() + " min old" : "snapshot is " + age.toHours() + " h old (limit 24 h)",
                    ok ? "" : "re-run Enterprise Buddy to refresh the outputs");
        }
        String shop = page("demo/shop_page.html");
        if (!shop.isEmpty()) {
            Map<String, TreeSet<String>> seen = new LinkedHashMap<>();
            for (D r : Disk.csv(Disk.path("data/sample/inventory.csv"))) seen.computeIfAbsent(r.s("product_id"), k -> new TreeSet<>()).add(r.s("stock_on_hand"));
            seen.forEach((pid, values) -> {
                if (values.size() > 1) finding(f, "shop_page_stock", pid, false, "warning", "inventory.csv has conflicting stock values for " + pid + ": " + values, "recount and keep one current record per product");
                Matcher m = Py.find("(?i)" + pid + "[^0-9]{0,40}?(\\d+)\\s*(?:in stock|units|pcs)", shop);
                boolean bad = m != null && !values.contains(m.group(1));
                finding(f, "shop_page_stock", pid, !bad, "error", bad ? "shop page shows " + m.group(1) + " for " + pid + " but inventory.csv says " + values : "shop page agrees with inventory.csv",
                        bad ? "drafted fix only - the owner decides whether to update the page" : "");
            });
        }
        long err = f.stream().filter(x -> x.s("severity").equals("error")).count(), warn = f.stream().filter(x -> x.s("severity").equals("warning")).count();
        return D.of("checked_at", Py.isoMicros(), "status", err > 0 ? "fail" : warn > 0 ? "warning" : "pass", "findings", f,
                "counts", D.of("error", err, "warning", warn, "pass", f.size() - err - warn));
    }

    /** Writes the report and appends one row to the health log. */
    static void writeTech(Path output, D r, String trigger) {
        D c = r.d("counts");
        List<String> L = new ArrayList<>(List.of("# TECHNOLOGY HEALTH CHECK - Enterprise Buddy", "",
                "Checked at " + r.s("checked_at") + " · status **" + r.s("status").toUpperCase(Locale.ROOT) + "**", "",
                "Read-only check. Nothing was changed; every fix below is a **draft** that needs the owner's approval.", "",
                "| check | target | result | severity | evidence | proposed fix |", "|---|---|---|---|---|---|"));
        for (D x : r.ds("findings")) L.add("| " + x.s("check") + " | " + x.s("target") + " | " + x.s("result") + " | " + x.s("severity") + " | " + x.s("evidence") + " | " + x.s("proposed_fix") + " |");
        L.add("");
        L.add("Totals: " + c.s("pass") + " pass · " + c.s("warning") + " warning · " + c.s("error") + " error");
        Reports.lines(output.resolve("tech_health_report.md"), L);
        Path log = output.resolve("tech_health_log.csv");
        Disk.append(log, (Disk.exists(log) ? "" : "checked_at,trigger,status,checks_passed,warnings,errors\n")
                + Disk.csvLine(List.of(r.s("checked_at"), trigger, r.s("status"), c.s("pass"), c.s("warning"), c.s("error"))));
    }
}
