package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.arrays.Dict;
import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.toolkit.Core.Config;
import com.enterprisebuddy.toolkit.Core.Validation;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Lines;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Locale;

/** The end-to-end deterministic run: validate, calculate, prioritise, report, score suppliers, draft POs, verify. */
public final class Pipeline {
    private Pipeline() {}

    /** Scores the supplier research collected in supplier_research_input.txt. */
    public static Seq<D> scoreSuppliers(Path outdir, D calc, Validation v) {
        Dict<String, Seq<D>> byMaterial = new Dict<>();
        for (D r : Disk.table(outdir.resolve("supplier_research_input.txt"))) byMaterial.computeIfAbsent(r.s("material_name"), k -> new Seq<>()).add(r);
        Seq<D> out = new Seq<>();
        byMaterial.forEach((name, rows) -> {
            BigDecimal perDay = BigDecimal.ZERO;
            String unit = "";
            for (D m : v.materials) {
                if (!m.s("material_name").equals(name)) continue;
                unit = m.s("unit").trim().toLowerCase(Locale.ROOT);
                D s = calc.d("stock_and_replenishment").d(m.s("product_id"));
                if (!s.isEmpty()) perDay = perDay.add(((BigDecimal) m.get("quantity_per_unit")).multiply(new BigDecimal(s.s("average_daily_units"))));
            }
            out.addAll(Suppliers.scoreMaterial(rows, rows.get(0).s("tier", "light").trim().toLowerCase(Locale.ROOT),
                    perDay.multiply(BigDecimal.valueOf(28)), perDay.multiply(BigDecimal.valueOf(90)), unit));
        });
        out.sort(Comparator.comparing((D r) -> r.s("material_name")).thenComparing(r -> r.i("rank")));
        return out;
    }

    /** Options: po, tech, customer-demo, marketplace, campaign, people. Returns 0 when verification passed. */
    public static synchronized int run(Path dataDir, Path outdir, Seq<String> options, String goal, StringBuilder print) {
        Config cfg = new Config();
        String runId = "run-" + Py.today() + "-" + Py.hex(6);
        StringBuilder log = new StringBuilder();
        Step step = (stage, detail, status) -> {
            log.append(Lines.record(D.of("run_id", runId, "at", Py.isoMicros(), "stage", stage, "detail", detail, "status", status))).append('\n');
            print.append('[').append(stage).append("] ").append(detail).append('\n');
        };
        step.ok("intake", "goal=" + Py.or(goal, "(default)") + " mode=auto");
        step.ok("plan", "validate -> calculate -> actions -> reports -> verify (data=" + dataDir.getFileName() + ")");
        Validation v = Core.validate(dataDir, cfg);
        step.ok("inspect", "row counts " + Json.dumps(v.rowCounts));
        step.ok("validate", v.issues.size() + " issue rows (" + v.errors() + " error)");
        D calc = Core.calculate(v, cfg), snap = Core.businessSnapshot(v, calc, cfg, runId), stock = calc.d("stock_and_replenishment");
        step.ok("calculate", "net revenue " + calc.d("metrics").s("net_revenue") + ", " + calc.s("eligible_lines") + " eligible lines");
        Seq<D> actions = Reports.buildActions(v, calc, cfg);
        step.ok("prioritise", actions.size() + " actions");

        Disk.save(outdir.resolve("business_snapshot.txt"), snap);
        Disk.writeTable(outdir.resolve("action_queue.txt"), Reports.ACTION_COLUMNS, actions);
        Reports.dataQuality(outdir.resolve("data_quality_report.txt"), v, cfg);
        Reports.dailyBrief(outdir.resolve("daily_brief.txt"), snap, actions, v, cfg);
        step.ok("report", "business_snapshot.txt, action_queue.txt, data_quality_report.txt, daily_brief.txt written");

        Seq<D> replenish = new Seq<>(), recount = new Seq<>(), mats = new Seq<>();
        for (String pid : stock.keySet()) {
            D s = stock.d(pid);
            if (s.b("replenishment_units")) replenish.add(D.of("product_id", pid, "product_name", s.s("product_name"), "units", s.get("replenishment_units")));
            if (s.b("stock_stale")) recount.add(D.of("product_id", pid, "product_name", s.s("product_name"), "reason", s.get("replenishment_note")));
        }
        for (D m : v.materials) mats.add(D.of("product_id", m.s("product_id"), "material_name", m.s("material_name"), "quantity_per_unit", m.s("quantity_per_unit"), "unit", m.s("unit")));
        Disk.save(outdir.resolve("ops_findings.txt"), D.of("run_id", runId, "stock_and_replenishment", stock, "replenishment_list", replenish,
                "recount_checklist", recount, "materials", mats));

        // Marketing handoff: prefer a product with zero sales in the window, then the one with the most days of stock.
        String promo = null;
        BigDecimal best = null;
        for (String pid : stock.keySet()) {
            D s = stock.d(pid);
            if (!s.b("marketing_trigger")) continue;
            BigDecimal key = (s.i("window_units") == 0 ? new BigDecimal("1e9") : BigDecimal.ZERO).add(new BigDecimal(s.s("days_of_stock", "0")));
            if (best == null || key.compareTo(best) > 0) {
                best = key;
                promo = pid;
            }
        }
        D ps = stock.d(Py.s(promo)), facts = calc.d("per_product").d(Py.s(promo));
        Disk.save(outdir.resolve("marketing_handoff.txt"), D.of("run_id", runId, "trigger_product_id", promo, "trigger_product_name", ps.get("product_name"),
                "reason", ps.get("marketing_reason"), "facts_available", facts, "constraint", "draft only - never posted automatically"));
        step.ok("operations", "ops_findings.txt written; marketing handoff -> " + Py.str(promo));

        Path market = Disk.path("data/market_check.txt");
        if (Disk.exists(market)) {
            D mk = Disk.doc(market).set("generated_at", Py.isoMicros());
            Reports.marketBrief(outdir.resolve("market_brief.txt"), mk, cfg);
            step.ok("strategy", "market_brief.txt written for: " + Py.cut(mk.s("question"), 70) + "...");
        } else step.log("strategy", "no market check supplied - skipped", "skipped");

        if (promo != null) {
            Reports.promoDraft(outdir.resolve("promo_draft.txt"), facts.s("product_name", promo), ps.s("marketing_reason"), Seq.of(
                    "Units sold " + cfg.periodStart + ".." + cfg.periodEnd + ": " + facts.s("units_sold"),
                    "Eligible sales in demand window " + cfg.windowStart() + ".." + cfg.periodEnd + ": " + ps.i("window_units"),
                    "Net revenue: " + cfg.currency + " " + facts.s("net_revenue"), "Gross margin: " + Py.str(facts.get("gross_margin_pct")) + "%",
                    "G.9 trigger: " + ps.s("marketing_reason")), cfg);
            step.ok("marketing", "promo_draft.txt written for " + promo + " (draft only - not posted)");
        } else step.log("marketing", "no product crossed the marketing handoff threshold - no promo draft", "skipped");

        Seq<D> scored = scoreSuppliers(outdir, calc, v);
        if (!scored.isEmpty()) supplierCoverage(outdir, scored, runId, step);

        if (options.contains("po")) {
            D profile = Disk.docOr(Disk.path("data/business_profile.txt"));
            if (profile.isEmpty()) step.log("purchase", "no business profile - purchase orders skipped", "skipped");
            else if (scored.isEmpty()) step.log("purchase", "no scored supplier research - purchase orders skipped", "skipped");
            else {
                Purchasing.Plan plan = Purchasing.buildPlan(scored, Purchasing.materialsNeeded(v, calc), cfg, profile);
                for (D p : plan.orders()) Purchasing.writePo(outdir.resolve("po").resolve(p.s("order_id") + ".txt"), p);
                Purchasing.writePlan(outdir.resolve("purchase_plan.txt"), plan, cfg);
                Disk.save(outdir.resolve("purchase_orders.txt"), D.of("purchase_orders", plan.orders(), "not_ordered", plan.skipped()));
                long over = plan.orders().stream().filter(p -> p.b("over_budget")).count();
                step.ok("purchase", plan.orders().size() + " draft PO(s) written to po/ (purchasing budget " + profile.s("purchasing_budget") + " " + cfg.currency + ")");
                if (over > 0) step.log("purchase", over + " PO(s) exceed the remaining budget - NOT approved automatically, owner decides", "blocked");
                if (!plan.skipped().isEmpty()) step.log("purchase", plan.skipped().size() + " material(s) not ordered - see purchase_plan.txt for availability/material-match/quotation reasons", "gap");
            }
        }

        D result = Checks.verify(dataDir, cfg, snap, actions, v);
        if (result.s("status").equals("failed")) {  // one re-run, then show the mismatch
            calc = Core.calculate(v, cfg);
            snap = Core.businessSnapshot(v, calc, cfg, runId);
            Disk.save(outdir.resolve("business_snapshot.txt"), snap);
            result = Checks.verify(dataDir, cfg, snap, actions, v);
            step.log("verify", "first verification failed - re-ran once", "retry");
        }
        Checks.writeVerification(outdir.resolve("verification_report.txt"), result);
        step.ok("verify", "verification " + result.s("status") + " (" + result.l("checks").size() + " checks)");

        if (options.contains("tech")) {
            D t = Checks.techCheck();
            Checks.writeTech(outdir, t, "run");
            step.ok("technology", "health check " + t.s("status") + " logged");
        }
        if (options.contains("customer-demo")) {
            D c = CustomerOps.tierBDemo(dataDir, outdir.resolve("customer_demo"));
            step.ok("customer_ops", "FR-01 Tier B " + c.s("status") + " (" + c.l("checks").size() + " checks)");
        }
        if (options.contains("marketplace")) step.ok("marketplace", "FR-06 processed " + Marketplace.processInbox().l("processed").size() + " synthetic inbox order(s)");
        if (options.contains("campaign")) step.ok("marketing", "FR-03 campaign planner wrote " + CustomerOps.buildCampaign(outdir) + " draft post(s)");
        if (options.contains("people")) {
            CustomerOps.buildJobAd(outdir);
            step.ok("people", "FR-04 job ad and hiring kit written (draft only)");
        }
        Disk.append(outdir.resolve("run_log.txt"), log.toString());
        print.append("\nRun ").append(runId).append(" -> ").append(Disk.rel(outdir)).append("\nnet revenue ").append(calc.d("metrics").s("net_revenue")).append(" | actions ")
                .append(actions.size()).append(" | issues ").append(v.issues.size()).append(" | verification ").append(result.s("status")).append('\n');
        return result.s("status").equals("passed") ? 0 : 1;
    }

    private interface Step {
        void log(String stage, String detail, String status);

        default void ok(String stage, String detail) {
            log(stage, detail, "ok");
        }
    }

    private static void supplierCoverage(Path outdir, Seq<D> scored, String runId, Step step) {
        Disk.writeTable(outdir.resolve("supplier_research.txt"), Suppliers.RESEARCH_COLUMNS, scored);
        Dict<String, Seq<D>> byMat = new Dict<>();
        for (D r : scored) byMat.computeIfAbsent(r.s("material_name"), k -> new Seq<>()).add(r);
        D coverage = new D();
        Seq<String> gaps = new Seq<>(), noEligible = new Seq<>();
        byMat.forEach((m, rows) -> {
            long priced = rows.stream().filter(r -> r.b("comparable_price")).count(), rec = rows.stream().filter(r -> r.s("recommended").equals("yes")).count(),
                    eligible = rows.stream().filter(r -> r.b("comparable_price") && r.s("recommended").equals("yes")).count();
            coverage.put(m, D.of("tier", rows.get(0).s("tier"), "suppliers_found", rows.size(), "suppliers_with_a_price", priced, "eligible_suppliers_with_a_price", eligible,
                    "unavailable_listings", rows.stream().filter(r -> r.s("available").equals("no")).count(),
                    "substitutes_only", rows.stream().allMatch(r -> r.s("material_match").equals("no")), "recommended", rec));
            if (priced == 0) gaps.add(m);
            if (eligible == 0) noEligible.add(m);
        });
        gaps.sort(null);
        noEligible.sort(null);
        Disk.save(outdir.resolve("supplier_coverage.txt"), D.of("run_id", runId, "materials_researched", byMat.size(),
                "materials_with_at_least_one_priced_supplier", byMat.size() - gaps.size(), "materials_with_no_priced_supplier", gaps,
                "materials_with_no_eligible_supplier", noEligible, "coverage", coverage,
                "rule", "top 3 priced, available listings matching the specified material are recommended; unavailable listings and substitutes are never recommended; unpriced rows are never recommended"));
        step.ok("operations", "supplier_research.txt: " + scored.size() + " rows across " + byMat.size() + " materials (scored by code)");
        step.ok("operations", "supplier coverage: " + (byMat.size() - gaps.size()) + "/" + byMat.size() + " materials have at least one priced listing; no priced listings for: "
                + (gaps.isEmpty() ? "none" : String.join(", ", gaps)));
        if (!noEligible.isEmpty()) step.log("operations", "no eligible supplier for: " + String.join(", ", noEligible) + " (unavailable listings and substitutes are not recommendations)", "gap");
        if (!gaps.isEmpty()) step.log("operations", gaps.size() + " material(s) have no published comparable price and need a quotation - recorded as an open gap, not filled with an estimate", "gap");
    }
}
