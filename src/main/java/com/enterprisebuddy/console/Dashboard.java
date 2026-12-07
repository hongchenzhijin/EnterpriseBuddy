package com.enterprisebuddy.console;

import com.enterprisebuddy.toolkit.Core;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.f2;
import static com.enterprisebuddy.util.Py.fx;
import static com.enterprisebuddy.util.Py.round;

/** Business analytics: deterministic numbers, and problems that each carry an action and a question for the agent. */
public final class Dashboard {
    private Dashboard() {}

    public record Sales(List<D> lines, Core.Validation v, Core.Config cfg) {}

    /** Validated sales lines (duplicates, refunds, cancellations and unknown products removed). */
    public static Sales sales() {
        Core.Config cfg = new Core.Config();
        Core.Validation v = Core.validate(Disk.path("data/sample"), cfg);
        return new Sales(Core.eligibleLines(v, cfg), v, cfg);
    }

    /** One sold line from any source. cogs is null when the owner has not said what it costs. */
    private record Line(LocalDate date, String id, String item, int qty, double net, Double cogs, String order) {}

    private static final class Product {
        String id, name;
        double revenue, cogs;
        int units;
        boolean costKnown = true;

        double profit() {
            return revenue - cogs;
        }
    }

    private static D problem(String level, String icon, String title, String detail, String action, Object... more) {
        return D.of("level", level, "icon", icon, "title", title, "detail", detail, "action", action).set(more);
    }

    private static String s(long n) {
        return n == 1 ? "" : "s";
    }

    private static D ordersBlock(String bid) {
        List<D> rows = Inbox.orders(bid, null), pend = rows.stream().filter(o -> o.s("status").equals("pending")).toList(), done = rows.stream().filter(o -> o.s("status").equals("done")).toList(), both = new ArrayList<>(pend);
        both.addAll(done);
        D by = new D();
        for (D o : both) {
            D c = by.dd(o.s("channel", "other"));
            c.set("orders", c.i("orders") + 1, "value", c.f("value") + o.f("total"));
        }
        List<D> channels = new ArrayList<>();
        for (String k : by.keySet()) channels.add(D.of("channel", k, "orders", by.d(k).i("orders"), "value", round(by.d(k).f("value"), 2)));
        return D.of("pending", pend.size(), "pending_value", round(pend.stream().mapToDouble(o -> o.f("total")).sum(), 2), "done", done.size(),
                "done_value", round(done.stream().mapToDouble(o -> o.f("total")).sum(), 2), "by_channel", channels, "oldest_pending", pend.stream().map(o -> o.s("created_at")).min(Comparator.naturalOrder()).orElse(null));
    }

    private static D progressBlock(String bid) {
        List<D> td = Workspace.todos(bid), cps = Workspace.checkpoints(bid);
        D a = Automations.load();
        List<D> posts = a.ds("posts").stream().filter(p -> p.s("business_id", Workspace.SAMPLE).equals(bid)).toList();
        return D.of("todos_total", td.size(), "todos_done", td.stream().filter(t -> t.b("done")).count(), "checkpoints", cps.size(), "latest_checkpoint", cps.isEmpty() ? null : cps.get(0).s("title"),
                "approvals_waiting", a.ds("orders").stream().filter(o -> o.s("business_id").equals(bid) && o.s("status").equals("awaiting_approval")).count(),
                "posts_published", posts.stream().filter(p -> p.s("status").equals("posted_simulated")).count(), "posts_scheduled", posts.stream().filter(p -> p.s("status").equals("scheduled")).count(),
                "auto_reorders_on", a.ds("rules").stream().filter(r -> r.s("business_id").equals(bid) && r.b("enabled")).count());
    }

    /** Sales the owner logged by hand plus completed customer orders. */
    private static List<Line> recordedLines(String bid) {
        List<Line> out = new ArrayList<>();
        for (D x : Settings.sales(bid)) {
            int q = x.i("qty");
            out.add(new Line(LocalDate.parse(x.s("date")), x.s("item"), x.s("item"), q, q * x.f("price"), x.get("cost") == null ? null : q * x.f("cost"), x.s("id")));
        }
        D costs = new D();
        for (D m : Settings.shopMenu(bid)) costs.put(m.s("item").toLowerCase(Locale.ROOT), m.get("cost"));
        for (D o : Inbox.orders(bid, "done")) {
            LocalDate day = LocalDate.parse(Py.cut(o.s("updated_at", o.s("created_at")), 10));
            for (D it : o.onlyDicts("items")) {
                if (it.s("line_total").isEmpty()) continue;
                int q = Math.max(1, it.i("qty"));
                Object c = costs.get(it.s("item").toLowerCase(Locale.ROOT));
                out.add(new Line(day, it.s("item"), it.s("item"), q, it.f("line_total"), c == null ? null : Py.num(c) * q, o.s("id")));
            }
        }
        return out;
    }

    private static final class Totals {
        final List<D> daily = new ArrayList<>(), weekdays = new ArrayList<>();
        final List<Product> products;
        final double revenue, last7, prev7;
        final int orders, units;

        Totals(List<Line> lines, LocalDate start, LocalDate end) {
            Map<LocalDate, double[]> day = new LinkedHashMap<>();
            Map<LocalDate, Set<String>> dayOrders = new LinkedHashMap<>();
            Map<String, Product> prod = new LinkedHashMap<>();
            Set<String> all = new HashSet<>();
            double[][] wk = new double[7][3];
            for (Line l : lines) {
                double[] d = day.computeIfAbsent(l.date, k -> new double[2]), w = wk[l.date.getDayOfWeek().getValue() - 1];
                d[0] += l.net;
                d[1] += l.qty;
                w[0] += l.net;
                w[1] += l.qty;
                dayOrders.computeIfAbsent(l.date, k -> new HashSet<>()).add(l.order);
                all.add(l.order);
                Product p = prod.computeIfAbsent(l.id, k -> new Product());
                p.id = l.id;
                p.name = l.item;
                p.revenue += l.net;
                p.units += l.qty;
                if (l.cogs == null) p.costKnown = false;
                else p.cogs += l.cogs;
            }
            for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
                double[] v = day.getOrDefault(d, new double[2]);
                daily.add(D.of("date", d.toString(), "revenue", round(v[0], 2), "units", (int) v[1], "orders", dayOrders.getOrDefault(d, Set.of()).size()));
                wk[d.getDayOfWeek().getValue() - 1][2]++;
            }
            for (int i = 0; i < 7; i++) {
                weekdays.add(D.of("day", Inbox.DAYS.get(i), "revenue", round(wk[i][0], 2), "avg_revenue", wk[i][2] > 0 ? round(round(wk[i][0], 6) / wk[i][2], 2) : 0, "units", (int) wk[i][1]));
            }
            products = new ArrayList<>(prod.values());
            for (Product p : products) {
                p.revenue = round(p.revenue, 6);
                p.cogs = round(p.cogs, 6);
            }
            revenue = round(products.stream().mapToDouble(p -> p.revenue).sum(), 6);
            units = products.stream().mapToInt(p -> p.units).sum();
            orders = all.size();
            last7 = round(Py.last(daily, 7).stream().mapToDouble(d -> d.f("revenue")).sum(), 6);
            prev7 = round(Py.first(Py.last(daily, 14), daily.size() - Math.min(7, daily.size())).stream().limit(Math.max(0, Math.min(14, daily.size()) - 7)).mapToDouble(d -> d.f("revenue")).sum(), 6);
        }

        D busiest() {
            D best = weekdays.get(0);
            for (D w : weekdays) if (w.f("avg_revenue") > best.f("avg_revenue")) best = w;
            return best;
        }

        D quietest() {
            D low = weekdays.get(0);
            for (D w : weekdays) if (w.f("avg_revenue") < low.f("avg_revenue")) low = w;
            return low;
        }
    }

    private static void recorded(String bid, D out, List<Line> lines) {
        List<D> problems = out.ds("problems");
        LocalDate end = Py.now().toLocalDate(), start = end;
        Set<LocalDate> dates = new HashSet<>();
        for (Line l : lines) {
            dates.add(l.date);
            if (l.date.isAfter(end)) end = l.date;
            if (l.date.isBefore(start)) start = l.date;
        }
        if (start.isAfter(end.minusDays(13))) start = end.minusDays(13);
        Totals t = new Totals(lines, start, end);
        t.products.sort(Comparator.comparing(p -> -p.revenue));
        double gross = 0, known = 0;
        for (Product p : t.products) {
            if (!p.costKnown) continue;
            gross += p.profit();
            known += p.revenue;
        }
        List<D> products = new ArrayList<>();
        for (Product p : t.products) {
            double pf = p.costKnown ? round(p.profit(), 2) : 0;
            products.add(D.of("id", p.id, "name", p.name, "revenue", round(p.revenue, 2), "profit", pf, "cost_known", p.costKnown, "units", p.units,
                    "margin_pct", p.costKnown && p.revenue != 0 ? round(pf / p.revenue * 100, 1) : 0.0, "profit_share_pct", p.costKnown && gross != 0 ? round(pf / gross * 100, 1) : 0.0));
        }
        List<D> log = Settings.sales(bid);
        log.sort(Comparator.comparing((D x) -> x.s("created_at")).reversed());
        long coverage = t.revenue != 0 ? round(known / t.revenue * 100) : 0;
        out.set("has_sales", true, "recorded", true, "period", D.of("start", start.toString(), "end", end.toString()),
                "kpis", D.of("revenue", round(t.revenue, 2), "gross_profit", round(gross, 2), "gross_margin_pct", known != 0 ? round(gross / known * 100, 2) : 0, "units", t.units, "orders", t.orders,
                        "avg_order_value", t.orders > 0 ? round(t.revenue / t.orders, 2) : 0, "expenses", 0.0, "expenses_unpaid", 0.0, "expenses_unknown", 0.0, "operating_profit", round(gross, 2),
                        "last7_revenue", round(t.last7, 2), "prev7_revenue", round(t.prev7, 2), "check_vs_snapshot", false, "cost_coverage_pct", coverage),
                "daily", t.daily, "weekdays", t.weekdays, "products", products, "stock", List.of(), "expenses_by_category", List.of(), "ingredients_low", List.of(), "sales_log", Py.first(log, 30),
                "sources", List.of("data/workspace/sales_log.json", "data/workspace/inbox.json (completed orders)", "data/workspace/settings.json (shop menu costs)"));
        if (coverage < 100) {
            List<String> miss = t.products.stream().filter(p -> !p.costKnown).map(p -> p.name).toList();
            problems.add(problem("warning", "🧮", "Profit is missing for " + miss.size() + " product" + s(miss.size()), "Add what one " + String.join(", ", Py.first(miss, 3))
                    + " costs you to make (⚙️ Settings → Shop menu) so Enterprise Buddy can show real profit.", "Add costs", "drawer", "settings"));
        }
        if (products.size() > 1) {
            D top = products.get(0);
            String rev = f2(top.f("revenue"));
            problems.add(problem("good", "⭐", top.s("name") + " is your best seller (MYR " + rev + ")", top.s("units") + " sold. Push it with a combo or a social post.", "Sell more of it",
                    "ask", top.s("name") + " is my best seller (" + top.s("units") + " sold, MYR " + rev + "). How can I sell more of it next week?"));
        }
        D busy = t.busiest();
        int n = dates.size();
        if (busy.b("avg_revenue") && n >= 3) {
            problems.add(problem("info", "📅", busy.s("day") + " is your busiest day so far (avg MYR " + f2(busy.f("avg_revenue")) + ")", "Based on the sales you recorded. Keep logging every day to make this reliable.",
                    "Plan my week", "ask", "My busiest day so far is " + busy.s("day") + ". Plan my prep and stock for next week."));
        }
        if (n < 7) {
            problems.add(problem("info", "📝", lines.size() + " sale line" + s(lines.size()) + " recorded on " + n + " day" + s(n),
                    "Record every sale for a week and Enterprise Buddy can show reliable best products and busy days.", "Record a sale", "drawer", "sale"));
        }
    }

    private static void sample(String bid, D out) {
        List<D> problems = out.ds("problems");
        Sales sl = sales();
        Core.Config cfg = sl.cfg;
        D m = Store.objOr(Disk.path("data/output/business_snapshot.json")).d("metrics"), expStatus = m.d("recorded_expenses_by_status");
        List<Line> lines = new ArrayList<>();
        for (D r : sl.lines) {
            lines.add(new Line((LocalDate) r.get("date"), r.s("product_id"), sl.v.products.get(r.s("product_id")).s("product_name"), r.i("quantity"), ((BigDecimal) r.get("net")).doubleValue(),
                    ((BigDecimal) r.get("cogs")).doubleValue(), r.s("order_id")));
        }
        Totals t = new Totals(lines, cfg.periodStart, cfg.periodEnd);
        t.products.sort(Comparator.comparing(p -> -round(p.profit(), 6)));
        double gross = round(t.products.stream().mapToDouble(Product::profit).sum(), 6), exp = m.f("recorded_expenses");
        D cats = new D();
        for (D e : sl.v.expensesRows) cats.put(e.s("category", "Other"), cats.f(e.s("category", "Other")) + e.f("amount"));
        List<D> expenses = new ArrayList<>(), products = new ArrayList<>(), stock = new ArrayList<>(), low = new ArrayList<>();
        for (String k : cats.keySet()) expenses.add(D.of("category", k, "amount", round(cats.f(k), 2)));
        expenses.sort(Comparator.comparing(e -> -e.f("amount")));
        for (Product p : t.products) {
            products.add(D.of("id", p.id, "name", p.name, "revenue", round(p.revenue, 2), "profit", round(p.profit(), 2), "units", p.units, "margin_pct", p.revenue != 0 ? round(p.profit() / p.revenue * 100, 1) : 0.0,
                    "profit_share_pct", gross != 0 ? round(p.profit() / gross * 100, 1) : 0.0));
        }
        D ops = Store.objOr(Disk.path("data/output/ops_findings.json")).d("stock_and_replenishment");
        for (String pid : ops.keySet()) {
            D x = ops.d(pid);
            Double days = x.b("days_of_stock") ? x.f("days_of_stock") : null;
            int lead = x.i("lead_time_days");
            String state = x.b("stock_stale") ? "stale" : x.b("reorder_trigger") ? "low" : days != null && days > 2 * (lead + cfg.safetyStockDays) ? "over" : "ok";
            stock.add(D.of("id", pid, "name", x.s("product_name"), "on_hand", x.get("stock_on_hand"), "days", days, "lead", lead, "reorder_units", x.get("replenishment_units"), "state", state, "age_days", x.get("stock_age_days")));
        }
        D ing = Automations.stock(bid);
        for (String k : ing.keySet()) {
            D i = ing.d(k);
            if (i.f("qty") <= i.f("threshold")) low.add(D.of("material", k, "qty", i.get("qty"), "unit", i.get("unit"), "threshold", i.get("threshold")));
        }
        out.set("period", D.of("start", cfg.periodStart.toString(), "end", cfg.periodEnd.toString()),
                "kpis", D.of("revenue", round(t.revenue, 2), "gross_profit", round(gross, 2), "gross_margin_pct", t.revenue != 0 ? round(gross / t.revenue * 100, 2) : 0, "units", t.units, "orders", t.orders,
                        "avg_order_value", t.orders > 0 ? round(t.revenue / t.orders, 2) : 0, "expenses", round(exp, 2), "expenses_unpaid", expStatus.f("unpaid"), "expenses_unknown", expStatus.f("unknown"),
                        "operating_profit", round(gross - exp, 2), "last7_revenue", round(t.last7, 2), "prev7_revenue", round(t.prev7, 2), "check_vs_snapshot", Math.abs(t.revenue - m.f("net_revenue")) < 0.01),
                "daily", t.daily, "weekdays", t.weekdays, "products", products, "stock", stock, "expenses_by_category", expenses, "ingredients_low", low,
                "sources", List.of("data/sample/sales.csv (validated lines)", "data/output/business_snapshot.json", "data/output/ops_findings.json", "data/sample/expenses.csv", "data/workspace/ingredient_stock.json",
                        "data/workspace/inbox.json"));

        // problems and actions (fixed rules)
        List<D> byDays = new ArrayList<>(stock);
        byDays.sort(Comparator.comparing(x -> x.f("days", 99)));
        for (D x : byDays) {
            String name = x.s("name"), d1 = fx(x.f("days"), 1), d0 = fx(x.f("days"), 0);
            switch (x.s("state")) {
                case "low" -> problems.add(problem("critical", "⛔", name + " runs out in " + d1 + " days",
                        "Only " + Py.str(x.get("on_hand")) + " left and a new batch takes " + x.s("lead") + " days. Make or buy " + Py.str(x.get("reorder_units")) + " more now.", "Reorder now",
                        "ask", name + " runs out in " + d1 + " days. What exactly should I buy or make, from which supplier, and how much will it cost?"));
                case "stale" -> problems.add(problem("warning", "🔢", name + " stock count is " + x.s("age_days") + " days old", "Enterprise Buddy can't tell when it will run out until you recount it.", "Recount stock",
                        "ask", "Help me recount " + name + " and tell me what to do with the new number."));
                case "over" -> problems.add(problem("warning", "📦", "Too much " + name + " — " + d0 + " days of stock", "Cash is sitting on the shelf. Pause reordering and promote it this week.", "Promote it",
                        "ask", "I have " + d0 + " days of " + name + " in stock. Plan a promotion this week to sell it without cutting my margin too much."));
                default -> { }
            }
        }
        if (!low.isEmpty()) {
            problems.add(problem("warning", "🧺", low.size() + " ingredient" + s(low.size()) + " below your low level",
                    low.stream().limit(5).map(i -> i.s("material") + " " + Py.g(i.f("qty")) + " " + i.s("unit")).collect(Collectors.joining(", ")), "Open Inventory", "tab", "inventory",
                    "ask", "Which low ingredients should I reorder first and from which supplier?"));
        }
        if (!products.isEmpty()) {
            D weak = products.get(products.size() - 1), top = products.get(0);
            for (D p : products) if (p.f("margin_pct") > top.f("margin_pct")) top = p;
            if (weak.f("profit_share_pct") < 5) {
                problems.add(problem("warning", "📉", weak.s("name") + " earns only " + weak.s("profit_share_pct") + "% of your profit",
                        weak.s("units") + " sold this period (MYR " + f2(weak.f("profit")) + " profit). Bundle it, reprice it, or drop it to free time and cash.", "Fix or drop it",
                        "ask", weak.s("name") + " earns only " + weak.s("profit_share_pct") + "% of my profit (" + weak.s("units") + " sold). Should I bundle, reprice or drop it? Give me a plan."));
            }
            problems.add(problem("good", "⭐", top.s("name") + " has your best margin (" + top.s("margin_pct") + "%)",
                    "It brings MYR " + f2(top.f("profit")) + " profit (" + top.s("profit_share_pct") + "% of the total). Push it with a combo or social post.", "Sell more of it",
                    "ask", top.s("name") + " has my best margin (" + top.s("margin_pct") + "%). How can I sell more of it next week?"));
        }
        D busy = t.busiest(), quiet = t.quietest();
        if (busy.b("avg_revenue")) {
            String b = busy.s("day"), q = quiet.s("day");
            problems.add(problem("info", "📅", b + " is your busiest day (avg MYR " + f2(busy.f("avg_revenue")) + "); " + q + " the quietest (avg MYR " + f2(quiet.f("avg_revenue")) + ")",
                    "Prep more stock and get help on " + b + "; try a small offer or rest on " + q + ".", "Plan my week",
                    "ask", "My busiest day is " + b + " and quietest is " + q + ". Plan my prep, stock and helper schedule for next week."));
        }
        if (expStatus.b("unpaid") || expStatus.b("unknown")) {
            problems.add(problem("warning", "🧾", "MYR " + f2(expStatus.f("unpaid")) + " of expenses unpaid, MYR " + f2(expStatus.f("unknown")) + " unknown", "Settle or confirm them so your profit numbers are real.",
                    "Sort my bills", "ask", "Which expenses are unpaid or unknown, and what should I pay first?"));
        }
        double op = gross - exp;
        problems.add(problem(op > 0 ? "good" : "critical", op > 0 ? "💰" : "⚠️", t.revenue != 0 ? "After expenses you keep about MYR " + f2(op) + " (" + fx(op / t.revenue * 100, 0) + "% of revenue)" : "No revenue yet",
                "Gross profit MYR " + f2(gross) + " − recorded expenses MYR " + f2(exp) + ". Biggest cost: " + (expenses.isEmpty() ? "n/a" : expenses.get(0).s("category")) + ".", "Improve profit",
                "ask", "I keep MYR " + f2(op) + " after expenses on MYR " + f2(t.revenue) + " revenue. Where can I cut costs or raise profit next month?"));
        if (t.prev7 != 0) {
            double ch = (t.last7 - t.prev7) / t.prev7 * 100;
            String move = (ch >= 0 ? "up " : "down ") + fx(Math.abs(ch), 0) + "%";
            problems.add(problem(ch >= 0 ? "good" : "warning", ch >= 0 ? "📈" : "📉", "Sales " + move + " in the last 7 days (MYR " + f2(t.last7) + " vs " + f2(t.prev7) + ")", "Compared with the 7 days before.", "Why?",
                    "ask", "My sales went " + move + " in the last 7 days. What changed and what should I do?"));
        }
    }

    public static D business(String bid) {
        D b = Workspace.biz(bid), out = D.of("business_id", bid, "name", b.get("name"), "emoji", b.get("emoji"), "goal", b.s("goal"), "has_sales", b.b("uses_sample_data"), "orders", ordersBlock(bid),
                "progress", progressBlock(bid), "problems", new ArrayList<>());
        List<D> problems = out.ds("problems");
        List<Line> lines = b.b("uses_sample_data") ? List.of() : recordedLines(bid);
        if (b.b("uses_sample_data")) sample(bid, out);
        else if (!lines.isEmpty()) recorded(bid, out, lines);
        else {
            out.set("kpis", null, "sources", List.of("data/workspace/inbox.json", "data/workspace/todos.json", "data/workspace/checkpoints.json"));
            problems.add(problem("info", "🧾", "No sales records yet", "Orders from Online Requests and your online shop are counted below. Record your first sales to unlock profit, best-product and busy-day analytics.",
                    "Record a sale", "drawer", "sale", "ask", "How should I record my sales so Enterprise Buddy can show my profit, best products and busiest days?"));
        }
        D o = out.d("orders"), pr = out.d("progress");
        int pending = o.i("pending"), waiting = pr.i("approvals_waiting"), left = pr.i("todos_total") - pr.i("todos_done");
        if (pending > 0) {
            problems.add(0, problem(pending >= 3 ? "critical" : "warning", "📦", pending + " customer order" + s(pending) + " waiting (MYR " + f2(o.f("pending_value")) + ")",
                    "Oldest since " + Py.cut(o.s("oldest_pending"), 16).replace("T", " ") + ". Complete them before taking new stock decisions.", "Open pending orders", "drawer", "orders",
                    "ask", "Which pending customer orders should I complete first and what do I need to prepare?"));
        }
        if (waiting > 0) {
            problems.add(0, problem("warning", "✋", waiting + " supplier order" + s(waiting) + " waiting for your OK", "Auto-reorder prepared them because stock is low or a schedule fired.", "Review in Inventory", "tab", "inventory"));
        }
        List<D> asked = Inbox.load().ds("threads").stream().filter(t -> t.s("business_id").equals(bid) && t.b("owner_needed")).toList();
        if (!asked.isEmpty()) {
            problems.add(0, problem("critical", "🛡️", asked.size() + " customer chat" + s(asked.size()) + " need" + (asked.size() == 1 ? "s" : "") + " your answer",
                    asked.stream().limit(3).map(t -> t.d("contact").s("name") + ": " + t.d("owner_needed").s("topic")).collect(Collectors.joining("; ")) + ". Auto-reply is paused there until you reply.", "Open messages", "tab", "requests"));
        }
        if (left > 0) {
            problems.add(problem("info", "📝", left + " plan step" + s(left) + " still to do", pr.s("todos_done") + " of " + pr.s("todos_total") + " done · " + pr.s("checkpoints") + " checkpoint" + s(pr.i("checkpoints")) + " reached.",
                    "Open Task Checklist", "tab", "roadmap"));
        }
        problems.sort(Comparator.comparing(p -> List.of("critical", "warning", "info", "good").indexOf(p.s("level"))));
        return out;
    }

    public static D all() {
        List<D> rows = new ArrayList<>(), top = new ArrayList<>();
        for (D b : Workspace.businesses()) {
            D d = business(b.s("id")), k = d.d("kpis"), o = d.d("orders"), p = d.d("progress");
            List<D> probs = d.ds("problems").stream().filter(x -> List.of("critical", "warning").contains(x.s("level"))).limit(4)
                    .map(x -> x.with("business_id", b.s("id"), "business", b.s("name"), "emoji", b.s("emoji"))).toList();
            top.addAll(probs);
            rows.add(D.of("id", b.s("id"), "name", b.s("name"), "emoji", b.s("emoji"), "has_sales", d.get("has_sales"), "revenue", k.get("revenue"), "gross_margin_pct", k.get("gross_margin_pct"),
                    "operating_profit", k.get("operating_profit"), "orders_pending", o.get("pending"), "orders_value", round(o.f("pending_value") + o.f("done_value"), 2), "todos_done", p.get("todos_done"),
                    "todos_total", p.get("todos_total"), "checkpoints", p.get("checkpoints"), "approvals_waiting", p.get("approvals_waiting"),
                    "critical", d.ds("problems").stream().filter(x -> x.s("level").equals("critical")).count(), "problems", probs));
        }
        top.sort(Comparator.comparing(p -> p.s("level").equals("critical") ? 0 : 1));
        D totals = D.of("revenue", round(rows.stream().mapToDouble(r -> r.f("revenue")).sum(), 2));
        for (String k : List.of("orders_pending", "approvals_waiting", "checkpoints", "critical")) totals.put(k, rows.stream().mapToInt(r -> r.i(k)).sum());
        return D.of("businesses", rows, "top_problems", Py.first(top, 10), "totals", totals);
    }
}
