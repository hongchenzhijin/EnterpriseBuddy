package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.toolkit.Core.Config;
import com.enterprisebuddy.toolkit.Core.Issue;
import com.enterprisebuddy.toolkit.Core.Validation;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Output writers: action queue, data quality report, daily brief, market brief and promo draft. */
public final class Reports {
    private Reports() {}

    static final List<String> ACTION_COLUMNS = List.of("action_id", "priority", "title", "reason", "evidence_refs", "metric_values",
            "confidence", "suggested_next_step", "impact_estimate", "status");

    private static void action(List<D> out, String priority, String title, String reason, String evidence, String metrics,
                               String confidence, String next, String impact) {
        out.add(D.of("action_id", String.format("A-%03d", out.size() + 1), "priority", priority, "title", title, "reason", reason,
                "evidence_refs", evidence, "metric_values", metrics, "confidence", confidence, "suggested_next_step", next,
                "impact_estimate", impact, "status", "proposed"));
    }

    /** Rule-based. P1 urgent and supported, P2 high and supported, P3 routine improvement. */
    public static List<D> buildActions(Validation v, D calc, Config cfg) {
        List<D> out = new ArrayList<>();
        D stock = calc.d("stock_and_replenishment");
        String window = cfg.windowStart() + ".." + cfg.periodEnd;
        for (String pid : stock.keySet()) {
            D s = stock.d(pid);
            String name = s.s("product_name");
            if (s.b("replenishment_units")) {
                boolean urgent = new BigDecimal(s.s("days_of_stock")).compareTo(BigDecimal.valueOf(s.i("lead_time_days"))) <= 0;
                action(out, urgent ? "P1" : "P2", "Reorder " + name + " - " + s.s("replenishment_units") + " units",
                        "stock " + s.s("stock_on_hand") + " is at or below the reorder point " + s.s("reorder_point") + " and coverage is "
                                + s.s("days_of_stock") + " days, within lead " + s.s("lead_time_days") + " + safety " + cfg.safetyStockDays + " days"
                                + (urgent ? "; stock would run out before a new delivery arrives" : ""),
                        "inventory.csv:" + pid + "; products.csv:" + pid + "; sales.csv:" + window + " (" + s.s("window_units") + " units)",
                        "stock=" + s.s("stock_on_hand") + "; reorder_point=" + s.s("reorder_point") + "; days_of_stock=" + s.s("days_of_stock")
                                + "; target=" + s.s("target_stock_units") + "; avg_daily_units=" + s.s("average_daily_units") + "; replenishment="
                                + s.s("replenishment_units") + " (" + s.s("replenishment_note") + ")",
                        "high", "approve a purchase order for the recommended supplier (draft only - you pay)",
                        "prevents a stockout of " + name + " within " + s.s("days_of_stock") + " days");
            }
            if (s.b("stock_stale")) {
                action(out, "P2", "Recount stock for " + name,
                        "the last stock count is " + s.s("stock_age_days") + " days old (threshold " + cfg.stalenessDays
                                + "); no replenishment quantity is computed from a stale count",
                        "inventory.csv:" + pid + " last_count_date", "stock_age_days=" + s.s("stock_age_days") + "; threshold=" + cfg.stalenessDays,
                        "high", "physically recount and update inventory.csv, then re-run",
                        "not estimated - the actual stock level is unknown until recounted");
            }
            if (s.s("coverage_note").contains("zero eligible sales") && s.get("stock_on_hand") != null) {
                action(out, "P3", "Review " + name + " - no recent sales",
                        "no eligible sales in the demand window, so demand and stock coverage cannot be estimated from this data",
                        "sales.csv:" + window + " (0 eligible units); inventory.csv:" + pid, "window_units=0; stock_on_hand=" + s.s("stock_on_hand"),
                        "low", "decide whether to promote, bundle or discontinue - a human decision",
                        "insufficient data - impact cannot be estimated without a demand signal");
            }
            if (s.b("marketing_trigger")) {
                action(out, "P3", "Promote " + name, "over-stocked relative to demand: " + s.s("marketing_reason"),
                        "inventory.csv:" + pid + "; products.csv:" + pid + "; sales.csv:" + window,
                        "days_of_stock=" + com.enterprisebuddy.util.Py.str(s.get("days_of_stock")) + "; window_units=" + s.s("window_units"),
                        "medium", "review the drafted promo post (draft only - never posted)", "not estimated - depends on campaign reach");
            }
        }
        List<Issue> errors = v.issues.stream().filter(i -> i.severity().equals("error")).toList();
        if (!errors.isEmpty()) {
            StringBuilder refs = new StringBuilder("data_quality_report.md");
            errors.stream().limit(5).forEach(e -> refs.append("; ").append(e.file()).append(':').append(e.rowOrId()));
            int excluded = v.excluded.keySet().stream().mapToInt(v.excluded::i).sum();
            action(out, "P2", "Fix " + errors.size() + " data-quality error(s) in the input files",
                    "affected rows were excluded and are listed in data_quality_report.md; metrics that depend on them are marked as affected",
                    refs.toString(), "errors=" + errors.size() + "; excluded_lines=" + excluded, "high",
                    "correct the listed rows in the source files and re-run",
                    "not estimated - depends on how much revenue the excluded rows represent");
        }
        return out;
    }

    static void lines(Path p, List<String> lines) {
        Disk.write(p, String.join("\n", lines) + "\n");
    }

    static void dataQuality(Path path, Validation v, Config cfg) {
        long errors = v.errors();
        List<String> L = new ArrayList<>(List.of("# DATA QUALITY REPORT - Enterprise Buddy", "",
                "Period " + cfg.periodStart + " .. " + cfg.periodEnd + " (inclusive). Currency " + cfg.currency + ".", "",
                "## Input files", "", "| file | rows |", "|---|---|"));
        v.rowCounts.forEach((k, n) -> L.add("| " + k + ".csv | " + n + " |"));
        L.addAll(List.of("", "## Rules performed", "",
                "missing required value · invalid date · unrecognised enum value · non-numeric or out-of-range value · duplicate id · "
                        + "unknown product reference · discount greater than the gross line value · unit price differing from the reference price · "
                        + "inventory count older than the staleness threshold · insufficient sales history for a demand estimate · "
                        + "rows outside the reporting period.", "",
                "## Issues: " + v.issues.size() + " (" + errors + " error, " + (v.issues.size() - errors) + " warning)", "",
                "| # | file | row/id | issue | severity | proposed resolution |", "|---|---|---|---|---|---|"));
        for (Issue i : v.issues) {
            L.add("| " + i.issueId() + " | " + i.file() + " | " + i.rowOrId() + " | " + i.issue() + " | " + i.severity() + " | " + i.resolution() + " |");
        }
        if (v.issues.isEmpty()) L.add("| - | - | - | no issues detected | - | - |");
        L.addAll(List.of("", "## Excluded lines", "", "| reason | lines |", "|---|---|"));
        v.excluded.forEach((k, n) -> L.add("| " + k + " | " + n + " |"));
        L.addAll(List.of("", "## Effect on metrics", "",
                "Excluded rows are never silently treated as valid. Metrics computed from the remaining rows are reported with the exclusion "
                        + "counts above; where a metric cannot be computed (for example stock coverage with no recent sales) it is reported as "
                        + "not available instead of zero.", "",
                "Duplicates are excluded, never auto-deduplicated (documented default)."));
        lines(path, L);
    }

    static void dailyBrief(Path path, D snap, List<D> actions, Validation v, Config cfg) {
        D m = snap.d("metrics");
        String margin = m.b("gross_margin_pct") ? m.s("gross_margin_pct") + " %" : "not applicable";
        List<D> top = actions.stream().filter(a -> List.of("P1", "P2").contains(a.s("priority"))).limit(5).toList();
        if (top.isEmpty()) top = actions.stream().limit(3).toList();
        List<String> L = new ArrayList<>(List.of("# DAILY BUSINESS BRIEF - Enterprise Buddy", "",
                "**SYNTHETIC DEMONSTRATION DATA - not a real business.**", "",
                "Period " + cfg.periodStart + " .. " + cfg.periodEnd + " · currency " + cfg.currency + " · run " + snap.s("run_id")
                        + " · generated " + snap.s("generated_at"), "", "## Executive summary", "",
                "Net revenue " + m.s("net_revenue") + " from " + m.s("units_sold") + " units. Estimated gross profit " + m.s("gross_profit_estimate")
                        + " (" + margin + "). Recorded expenses " + m.s("recorded_expenses") + " (reported separately, not deducted). "
                        + v.issues.size() + " data-quality finding(s) were detected; excluded rows are listed in the quality report.", "",
                "| metric | value |", "|---|---|", "| net revenue | " + m.s("net_revenue") + " |", "| COGS estimate | " + m.s("cogs_estimate") + " |",
                "| gross profit estimate | " + m.s("gross_profit_estimate") + " |", "| gross margin | " + margin + " |",
                "| units sold | " + m.s("units_sold") + " |", "| recorded expenses | " + m.s("recorded_expenses") + " |", "",
                "## Top actions for the owner", ""));
        for (D a : top) {
            L.addAll(List.of("**" + a.s("priority") + " · " + a.s("title") + "**", "- why: " + a.s("reason"), "- evidence: " + a.s("evidence_refs"),
                    "- numbers: " + a.s("metric_values"), "- confidence: " + a.s("confidence") + " · impact: " + a.s("impact_estimate"),
                    "- next step: " + a.s("suggested_next_step"), ""));
        }
        if (top.isEmpty()) L.addAll(List.of("No action was triggered by this run.", ""));
        L.addAll(List.of("## Data quality cautions", ""));
        v.issues.stream().limit(10).forEach(i -> L.add("- **" + i.severity() + "** " + i.file() + ":" + i.rowOrId() + " — " + i.issue() + " → " + i.resolution()));
        if (v.issues.isEmpty()) L.add("- No issues detected.");
        L.addAll(List.of("", "## Decisions that need your approval", "",
                "- Approve or reject each action above (nothing is ordered, paid or sent automatically).",
                "- Approve a purchase order only when you have chosen the supplier and checked the total against your budget."));
        lines(path, L);
    }

    static void marketBrief(Path path, D mk, Config cfg) {
        List<String> L = new ArrayList<>(List.of("# MARKET CHECK BRIEF - Enterprise Buddy (Strategy department)", "",
                "**Desk research only. Not validated with real customers.**", "",
                "Period " + cfg.periodStart + " .. " + cfg.periodEnd + " · generated " + mk.s("generated_at"), "", "## Question", "", mk.s("question"), "",
                "## What we found", "", mk.s("answer"), "", "## Sources", ""));
        for (D s : mk.ds("sources")) L.add("- " + s.s("title") + " — " + s.s("url") + " (retrieved " + s.s("retrieved_at") + ")");
        L.addAll(List.of("", "## How to use this", "", mk.s("how_to_use"), "", "## Limits", "",
                "One focused question per run, public desk research only. No customer survey, no transaction data, and no claim that this "
                        + "reflects real demand."));
        lines(path, L);
    }

    static void promoDraft(Path path, String product, String reason, List<String> facts, Config cfg) {
        List<String> L = new ArrayList<>(List.of("# PROMO POST DRAFT - Sales & Marketing (handoff from Operations)", "",
                "**DRAFT ONLY - never posted automatically. The owner reviews and posts it themselves.**", "",
                "Product: **" + product + "** · period " + cfg.periodStart + " .. " + cfg.periodEnd, "", "Why this product: " + reason, "",
                "## Suggested post", "", product + " - see our menu for details.\n\nMessage us to ask about today's availability and order.", "",
                "## Facts used (from the verified run only)", ""));
        facts.forEach(f -> L.add("- " + f));
        L.addAll(List.of("", "## Do not claim", "", "- No health, medical or 'best in town' claim.",
                "- No price claim that is not in the verified data.", "- No claim about demand that this run did not measure."));
        lines(path, L);
    }
}
