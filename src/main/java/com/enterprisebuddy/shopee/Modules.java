package com.enterprisebuddy.shopee;

import com.enterprisebuddy.shopee.ShopData.Model;
import com.enterprisebuddy.shopee.ShopData.PriceChange;
import com.enterprisebuddy.shopee.ShopData.Stats;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.enterprisebuddy.shopee.Sim.DAY;
import static com.enterprisebuddy.shopee.Sim.HOUR;
import static com.enterprisebuddy.shopee.Sim.cut;
import static com.enterprisebuddy.util.Py.first;
import static com.enterprisebuddy.util.Py.fx;

/**
 * The five analysis modules: orders, products, reviews, service and sales. Each turns one ShopData read into a report and a list of
 * proposals. Numbers are always computed here and drafts come from rules; nothing is written to the shop.
 */
final class Modules {
    private Modules() {}

    static final List<D> LIST = List.of(D.of("id", "orders", "title", "Order & Fulfillment", "description", "Deadlines, logistics problems, cancellations and shipment actions"),
            D.of("id", "products", "title", "Product & Inventory", "description", "Stock risk, sales trends, pricing and listing quality"),
            D.of("id", "reviews", "title", "Review Intelligence", "description", "Sentiment, recurring complaints, rating trends and evidence-based fixes"),
            D.of("id", "service", "title", "Customer Service", "description", "Message triage, reply drafts, refunds and escalations"),
            D.of("id", "sales", "title", "Sales & Business Intelligence", "description", "Sales, profit, product comparison and anomaly detection"));

    record Result(D report, List<D> proposals) {}

    static Result run(String module, ShopData data, D settings) {
        Work w = new Work(module, data, settings);
        return switch (module) {
            case "orders" -> orders(w);
            case "products" -> products(w);
            case "reviews" -> reviews(w);
            case "service" -> service(w);
            case "sales" -> sales(w);
            default -> throw new IllegalArgumentException("unknown Shopee module " + module);
        };
    }

    // ------------------------------------------------------------ helpers
    private static final class Work {
        final String module;
        final ShopData data;
        final D settings, th;
        final long now;
        final List<D> findings = new ArrayList<>(), proposals = new ArrayList<>();

        Work(String module, ShopData data, D settings) {
            this.module = module;
            this.data = data;
            this.settings = settings;
            th = settings.d("thresholds");
            now = data.now;
        }

        D find(String id, String severity, String title, String detail, Object... more) {
            D f = D.of("id", id, "severity", severity, "title", title, "detail", detail).set(more);
            findings.add(f);
            return f;
        }

        boolean found(String... ids) {
            return findings.stream().anyMatch(f -> List.of(ids).contains(f.s("id")));
        }

        long foundCount(String prefix) {
            return findings.stream().filter(f -> f.s("id").startsWith(prefix)).count();
        }

        void propose(String type, String title, D target, D params, String impact, String why, List<D> evidence, String risk, String key, String by, boolean sensitive) {
            proposals.add(D.of("action_type", type, "title", title, "target", target, "params", params, "expected_impact", impact, "rationale", why, "evidence", evidence, "risk", risk, "dedupe_key", key,
                    "drafted_by", by, "sensitive", sensitive));
        }

        void propose(String type, String title, D target, D params, String impact, String why, List<D> evidence, String risk, String key) {
            propose(type, title, target, params, impact, why, evidence, risk, key, "analysis", false);
        }

        Result report(String headline, String summary, List<D> kpis, D tables, D series) {
            findings.sort(Comparator.comparing(f -> List.of("critical", "warning", "info", "positive").indexOf(f.s("severity"))));
            String title = LIST.stream().filter(m -> m.s("id").equals(module)).findFirst().orElseThrow().s("title");
            return new Result(D.of("module", module, "title", title, "generated_at", System.currentTimeMillis() / 1000.0, "sim_time", now, "headline", headline, "summary", summary.trim(), "summary_source", "rules",
                    "kpis", kpis, "findings", findings, "proposals", proposals.size(), "tables", tables, "series", series), proposals);
        }
    }

    private static double r2(double n) {
        return Py.round(n, 2);
    }

    private static Double r2(Double n, double times) {
        return n == null ? null : r2(n * times);
    }

    private static String pct(double n, int d) {
        return fx(n * 100, d) + "%";
    }

    private static String pct(double n) {
        return pct(n, 1);
    }

    static String rm(double n) {
        return "RM" + Py.f2(n);
    }

    /** +12% / -8% */
    private static String spct(double n) {
        return (n >= 0 ? "+" : "") + fx(n * 100, 0) + "%";
    }

    private static String s(long n) {
        return n > 1 ? "s" : "";
    }

    private static double charm(double p) {
        return r2(Math.max(0, Py.round(p - 0.9)) + 0.9);
    }

    private static double poissonCdf(double k, double lam) {
        if (lam <= 0) return 1;
        double term = Math.exp(-lam), sum = term;
        for (int i = 1; i <= (int) k; i++) sum += term *= lam / i;
        return Math.min(1, sum);
    }

    private static String left(double h) {
        return h < 0 ? fx(-h, 0) + "h overdue" : h < 1 ? Py.round(h * 60) + "m left" : fx(h, 0) + "h left";
    }

    private static String firstName(String full) {
        String[] w = full.split(" ");
        return w[0].length() <= 2 && w.length > 1 ? w[0] + " " + w[1] : w[0];
    }

    private static D ev(String label, Object value) {
        return D.of("label", label, "value", value);
    }

    private static D kpi(String label, Object value, String tone) {
        return D.of("label", label, "value", String.valueOf(value), "tone", tone);
    }

    private static D itemTarget(long id, String name) {
        return D.of("type", "item", "id", String.valueOf(id), "label", cut(name, 50));
    }

    private static <T> List<D> map(List<T> rows, int max, Function<T, D> f) {
        return rows.stream().limit(max).map(f).toList();
    }

    private static double median(List<Double> v) {
        List<Double> x = new ArrayList<>(v);
        Collections.sort(x);
        return x.isEmpty() ? 0 : x.get(x.size() / 2);
    }

    // ------------------------------------------------------------ module 1: orders and fulfilment
    private record Parcel(D order, String kind, double hours, String lastEvent, String location) {
        String sn() {
            return order.s("order_sn");
        }

        String carrier() {
            return order.s("shipping_carrier");
        }

        String days() {
            return fx(hours / 24, 1);
        }
    }

    private static Result orders(Work w) {
        long now = w.now;
        D perf = w.data.perf, target = perf.d("targets");
        Map<String, List<D>> by = new LinkedHashMap<>();
        for (String st : List.of("UNPAID", "READY_TO_SHIP", "PROCESSED", "SHIPPED", "TO_CONFIRM_RECEIVE", "COMPLETED", "IN_CANCEL", "TO_RETURN", "CANCELLED")) by.put(st, new ArrayList<>());
        for (D o : w.data.orders) by.computeIfAbsent(o.s("order_status"), k -> new ArrayList<>()).add(o);
        List<D> ready = by.get("READY_TO_SHIP"), cancel = by.get("IN_CANCEL"), shipped = by.get("SHIPPED"), unpaid = by.get("UNPAID");
        ready.sort(Comparator.comparing(o -> o.lng("ship_by_date")));
        int hours = w.th.i("ship_deadline_hours");
        long soon = now + (long) hours * HOUR;
        List<D> overdue = ready.stream().filter(o -> o.lng("ship_by_date") < now).toList(), urgent = ready.stream().filter(o -> o.lng("ship_by_date") >= now && o.lng("ship_by_date") < soon).toList(),
                later = ready.stream().filter(o -> o.lng("ship_by_date") >= soon).toList(), toShip = new ArrayList<>(overdue);
        toShip.addAll(urgent);
        Function<D, String> due = o -> left((double) (o.lng("ship_by_date") - now) / HOUR);
        if (!overdue.isEmpty()) {
            w.find("overdue", "critical", overdue.size() + " order" + s(overdue.size()) + " past ship-by date",
                    "Already counted as late shipments. Shopee auto-cancels unshipped orders 2 days after the ship-by date and adds a non-fulfilment penalty point for each.",
                    "evidence", map(overdue, 6, o -> ev(o.s("order_sn"), due.apply(o) + " · " + o.s("buyer_username") + " · " + rm(o.f("total_amount")))));
        }
        if (!urgent.isEmpty()) {
            w.find("urgent", "warning", urgent.size() + " order" + s(urgent.size()) + " must ship within " + hours + "h", "Earliest deadline " + due.apply(urgent.get(0)) + " (" + urgent.get(0).s("order_sn") + ").",
                    "evidence", map(urgent, 6, o -> ev(o.s("order_sn"), due.apply(o) + " · " + o.s("shipping_carrier"))));
        }
        Function<List<D>, List<String>> sns = l -> l.stream().map(o -> o.s("order_sn")).toList();
        if (!toShip.isEmpty()) {
            double gmv = overdue.stream().mapToDouble(o -> o.f("total_amount")).sum();
            w.propose("ship_orders", "Arrange shipment for " + toShip.size() + " order" + s(toShip.size()) + " due within " + hours + "h" + (overdue.isEmpty() ? "" : " (" + overdue.size() + " overdue)"),
                    D.of("type", "orders", "id", String.join(",", sns.apply(toShip)), "label", toShip.size() + " orders"), D.of("order_sn_list", sns.apply(toShip)),
                    "Prevents " + urgent.size() + " additional late shipment(s)" + (overdue.isEmpty() ? "" : " and avoids up to " + overdue.size() + " auto-cancellation(s) (≈" + rm(gmv) + " GMV)") + ". Late-shipment rate is "
                            + perf.s("late_shipment_rate") + "% (limit " + target.s("late_shipment_rate") + "%).",
                    "These orders are paid and still waiting for shipment. Arranging pickup now books the next courier slot and generates tracking numbers.",
                    map(toShip, 8, o -> ev(o.s("order_sn"), due.apply(o) + " · " + o.s("shipping_carrier") + " · " + rm(o.f("total_amount")))), "low", "ship:urgent");
        }
        if (!later.isEmpty()) {
            w.propose("ship_orders", "Arrange shipment for " + later.size() + " other ready order" + s(later.size()), D.of("type", "orders", "id", String.join(",", sns.apply(later)), "label", later.size() + " orders"),
                    D.of("order_sn_list", sns.apply(later)), "Keeps preparation time low (now " + perf.s("preparation_time_days") + " days, target < " + target.s("preparation_time_days") + ") and gets parcels to buyers sooner.",
                    "Not urgent yet, but shipping early protects the preparation-time metric and reduces “when will you ship?” chats.", List.of(ev("Next deadline", due.apply(later.get(0)))), "low", "ship:backlog");
        }
        for (D o : cancel) {
            String sn = o.s("order_sn"), why = o.s("buyer_cancel_reason", "not given");
            w.find("cancel:" + sn, "warning", "Buyer requested cancellation of " + sn, "Reason: “" + why + "”. Shopee auto-accepts if the seller does not respond within 24h; shipping is blocked meanwhile.");
            w.propose("handle_buyer_cancellation", "Accept cancellation request for " + sn, D.of("type", "order", "id", sn, "label", sn + " · " + o.s("buyer_username")), D.of("order_sn", sn, "operation", "ACCEPT"),
                    "Releases " + Math.max(1, o.ds("lines").stream().mapToInt(l -> l.i("quantity")).sum()) + " unit(s) back to stock and avoids a dispute; no penalty for buyer-initiated cancellations.",
                    "The order has not shipped and the buyer gave a reason (“" + why + "”).", List.of(ev("Order value", rm(o.f("total_amount"))),
                            ev("Items", o.ds("lines").stream().map(l -> cut(l.s("item_name"), 30) + " ×" + l.s("quantity")).collect(Collectors.joining(", ")))), "low", "cancel:" + sn);
        }
        Map<String, List<D>> tracking = w.data.tracking(sns.apply(shipped));
        List<Parcel> problems = new ArrayList<>();
        for (D o : shipped) {
            List<D> tr = tracking.get(o.s("order_sn"));
            if (tr == null) continue;
            D last = tr.get(tr.size() - 1);
            double since = (double) (now - last.lng("ts")) / HOUR, transit = o.b("pickup_time") ? (double) (now - o.lng("pickup_time")) / HOUR : 0;
            String kind = last.s("logistics_status").equals("LOGISTICS_DELIVERY_FAILED") ? "failed" : since > w.th.f("stuck_tracking_hours") ? "stuck" : transit > 6 * 24 ? "long_transit" : null;
            if (kind != null) problems.add(new Parcel(o, kind, kind.equals("long_transit") ? transit : since, last.s("description"), last.s("location")));
        }
        for (D o : by.get("PROCESSED")) {
            double h = (double) (now - o.lng("ship_time")) / HOUR;
            if (o.b("ship_time") && h > 24) problems.add(new Parcel(o, "pickup_delay", h, "Awaiting courier pickup", "Shah Alam"));
        }
        List<Parcel> stuck = problems.stream().filter(p -> p.kind.equals("stuck")).sorted(Comparator.comparing(p -> -p.hours)).toList(), failed = problems.stream().filter(p -> p.kind.equals("failed")).toList(),
                waiting = problems.stream().filter(p -> p.kind.equals("pickup_delay")).toList();
        if (!stuck.isEmpty()) {
            Parcel top = stuck.get(0);
            w.find("stuck", top.hours > 96 ? "critical" : "warning", stuck.size() + " parcel" + s(stuck.size()) + " with no tracking update for >" + w.th.i("stuck_tracking_hours") + "h",
                    "Longest: " + top.sn() + " (" + top.carrier() + ") silent for " + top.days() + " days at “" + top.location
                            + "”. Stuck parcels drive “where is my order” chats, 1-star delivery reviews and lost-parcel refunds.",
                    "evidence", map(stuck, 6, p -> ev(p.sn(), p.carrier() + " · " + p.days() + "d · " + p.location)), "recommendation", "Raise a courier ticket for parcels silent > 4 days and proactively update the buyers.");
        }
        if (!failed.isEmpty()) {
            w.find("failed", "warning", failed.size() + " failed delivery attempt" + s(failed.size()), "Courier will re-attempt; buyers may need to confirm availability.",
                    "evidence", map(failed, 99, p -> ev(p.sn(), p.carrier() + " · " + p.location)));
        }
        if (!waiting.isEmpty()) {
            w.find("pickup", "warning", waiting.size() + " arranged shipment" + s(waiting.size()) + " not picked up after 24h", "Check the courier pickup booking or drop the parcels off.",
                    "evidence", map(waiting, 5, p -> ev(p.sn(), p.carrier() + " · " + fx(p.hours, 0) + "h")));
        }
        Map<String, int[]> carriers = new LinkedHashMap<>();
        for (D o : shipped) carriers.computeIfAbsent(o.s("shipping_carrier"), k -> new int[2])[0]++;
        for (Parcel p : stuck) carriers.get(p.carrier())[1]++;
        double all = shipped.isEmpty() ? 0 : (double) stuck.size() / shipped.size();
        carriers.forEach((name, c) -> {
            double r = (double) c[1] / c[0];
            if (c[0] < 5 || r <= Math.max(0.15, all * 1.8)) return;
            w.find("carrier:" + name, "warning", name + " has an unusual delay rate", c[1] + " of " + c[0] + " in-flight " + name + " parcels (" + pct(r, 0) + ") are stuck vs " + pct(all, 0) + " across all couriers.",
                    "recommendation", "Consider disabling " + name + " as a shipping option until the hub congestion clears.");
        });
        stuck.stream().filter(p -> p.hours > 72).limit(5).forEach(p -> {
            String buyer = p.order.s("buyer_username"), name = firstName(p.order.d("recipient").s("name", buyer));
            w.propose("send_chat_message", "Proactively update " + buyer + " about delayed parcel " + p.sn(), D.of("type", "order", "id", p.sn(), "label", p.sn() + " · " + buyer),
                    D.of("to_id", p.order.get("buyer_user_id"), "conversation_id", null, "text", "Hi " + name + ", this is UrbanNest 😊 We noticed your parcel " + p.sn() + " with " + p.carrier()
                            + " hasn't had a tracking update for " + Py.round(p.hours / 24) + " days (last seen at " + p.location + "). We're sorry for the wait — we have raised a ticket with " + p.carrier()
                            + " and will update you within 24 hours. 🙏", "category", "shipping_delay", "reply_to_message_id", null),
                    "Pre-empts a “where is my parcel” complaint and a likely low delivery rating; keeps chat response metrics healthy.", "No tracking movement for " + p.days() + " days with " + p.carrier() + ".",
                    List.of(ev("Last event", p.lastEvent), ev("Location", p.location)), "low", "delaymsg:" + p.sn(), "rules", false);
        });
        List<D> ended = w.data.orders.stream().filter(o -> o.lng("update_time") > now - 7L * DAY).toList(), lost = ended.stream().filter(o -> o.s("cancel_reason").equals("LOGISTICS_LOST")).toList(),
                auto = ended.stream().filter(o -> o.s("cancel_reason").equals("SELLER_DID_NOT_SHIP")).toList();
        if (!lost.isEmpty()) {
            w.find("lost", "info", lost.size() + " parcel" + s(lost.size()) + " lost in transit this week", "Shopee refunded the buyers; consider filing courier claims for the goods value.",
                    "evidence", map(lost, 99, o -> ev(o.s("order_sn"), o.s("shipping_carrier") + " · " + rm(o.f("total_amount")))));
        }
        if (!auto.isEmpty()) {
            w.find("autocancel", "critical", auto.size() + " order" + s(auto.size()) + " auto-cancelled for not shipping", "Each added a penalty point and lost the sale.",
                    "evidence", map(auto, 99, o -> ev(o.s("order_sn"), rm(o.f("total_amount")))));
        }
        if (!unpaid.isEmpty()) w.find("unpaid", "info", unpaid.size() + " unpaid order" + s(unpaid.size()), "Shopee auto-cancels unpaid orders after 24h; stock is reserved meanwhile.");
        if (toShip.isEmpty() && stuck.isEmpty()) w.find("healthy", "positive", "Fulfilment on track", "No overdue or at-risk shipments right now.");

        String stalled = stuck.isEmpty() ? "" : stuck.size() + " parcels have stalled tracking (longest " + stuck.get(0).days() + " days with " + stuck.get(0).carrier() + "). ";
        String summary = (toShip.isEmpty() ? "Fulfilment is on track: " + ready.size() + " orders queued, none at risk. "
                : toShip.size() + " orders need shipping within " + hours + "h" + (overdue.isEmpty() ? "" : ", including " + overdue.size() + " already overdue") + ". ") + stalled
                + (cancel.isEmpty() ? "" : cancel.size() + " buyer cancellation request(s) await a response.");
        List<D> attention = new ArrayList<>();
        for (D o : overdue) attention.add(attention(o, "Overdue", due.apply(o)));
        for (D o : urgent) attention.add(attention(o, "Ship soon", due.apply(o)));
        for (D o : cancel) attention.add(attention(o, "Cancellation request", o.s("buyer_cancel_reason")));
        D label = D.of("stuck", "Tracking stalled", "failed", "Delivery failed", "pickup_delay", "Pickup delayed", "long_transit", "Long transit");
        for (Parcel p : problems) attention.add(attention(p.order, label.s(p.kind), p.days() + "d · " + p.location));
        List<D> statuses = new ArrayList<>(), car = new ArrayList<>();
        by.forEach((k, v) -> statuses.add(D.of("status", k, "count", v.size())));
        carriers.forEach((k, v) -> car.add(D.of("carrier", k, "in_flight", v[0], "stuck", v[1])));
        boolean late = perf.f("late_shipment_rate") >= target.f("late_shipment_rate");
        return w.report(!overdue.isEmpty() ? overdue.size() + " overdue · " + urgent.size() + " due soon" : !urgent.isEmpty() ? urgent.size() + " orders due within " + hours + "h" : "On track", summary,
                List.of(kpi("To ship", ready.size(), ready.size() > 40 ? "warn" : "neutral"), kpi("Overdue", overdue.size(), overdue.isEmpty() ? "good" : "bad"),
                        kpi("Due < " + hours + "h", urgent.size(), urgent.isEmpty() ? "good" : "warn"), kpi("In transit", shipped.size(), "neutral"), kpi("Stuck parcels", stuck.size(), stuck.isEmpty() ? "good" : "warn"),
                        kpi("Late shipment rate", perf.s("late_shipment_rate") + "%", late ? "bad" : "good")), D.of("attention", attention, "status", statuses, "carriers", car), new D());
    }

    private static D attention(D o, String issue, String detail) {
        return D.of("order_sn", o.s("order_sn"), "buyer", o.s("buyer_username"), "status", o.s("order_status"), "issue", issue, "detail", detail, "carrier", o.s("shipping_carrier"), "value", o.get("total_amount"));
    }

    // ------------------------------------------------------------ module 2: products and inventory
    /** Weekly units, profit and margin at a new price, for a given demand elasticity. */
    private record Impact(double q0, double q1, double profit0, double profit1, double margin1, double unitCost) {}

    private static Impact impact(Stats s, double price, double elasticity) {
        double p0 = s.price, keep = 1 - s.feeRate, q0 = Math.max(s.units7, 0.5), cost = s.net != null ? p0 * keep - s.net : p0 * 0.45, q1 = q0 * Math.pow(p0 / price, elasticity);
        return new Impact(q0, q1, q0 * (p0 * keep - cost), q1 * (price * keep - cost), (price * keep - cost) / price, cost);
    }

    private static D priceParams(Stats s, double price) {
        boolean same = s.models.stream().allMatch(m -> m.price == s.models.get(0).price);
        List<D> prices = new ArrayList<>(), previous = new ArrayList<>();
        for (Model m : s.models) {
            prices.add(D.of("model_id", m.id, "original_price", same ? price : charm(m.price * price / s.price)));
            previous.add(D.of("model_id", m.id, "price", m.price));
        }
        return D.of("item_id", s.id, "price_list", prices, "previous", previous);
    }

    private static D betterListing(Stats s) {
        D attrs = s.item.d("attributes");
        List<String> variants = s.models.stream().map(m -> m.name).filter(n -> !n.equals("Default")).toList(), parts = new ArrayList<>(List.of(s.name.trim()));
        attrs.values().stream().limit(3).forEach(v -> parts.add(Py.s(v)));
        parts.add(String.join(" ", variants));
        parts.removeIf(String::isEmpty);
        String title = Py.sub("\\s+", " ", String.join(" | ", parts));
        if (title.length() > 120) title = Py.sub("\\s\\S*$", "", cut(title, 118).replace("…", "")) + "…";
        if (title.length() < 10) title += " – UrbanNest";
        StringBuilder d = new StringBuilder("✨ " + s.name.trim() + "\n\n");
        for (String k : attrs.keySet()) d.append("✔ ").append(k).append(": ").append(attrs.s(k)).append('\n');
        if (!variants.isEmpty()) d.append("✔ Available options: ").append(String.join(" / ", variants)).append('\n');
        return D.of("item_id", s.id, "item_name", title, "description", d + "\n📦 Ready stock, ships from Shah Alam within 24 hours.\n💬 Chat with us for any questions before ordering!");
    }

    private static boolean lowStock(Model m, int lead) {
        return m.rate > 0.2 && m.cover < lead + 3;
    }

    private static void stockRisk(Work w, Stats s, int lead) {
        List<Model> out = s.models.stream().filter(m -> m.stock == 0 && m.units14 > 0).toList(), risky = s.models.stream().filter(m -> lowStock(m, lead) || out.contains(m)).toList();
        if (risky.isEmpty()) return;
        double worst = risky.stream().mapToDouble(m -> m.cover).min().orElse(0);
        w.find("stock:" + s.id, !out.isEmpty() || worst < 3 ? "critical" : "warning",
                cut(s.name, 40) + (out.isEmpty() ? " will sell out in ~" + fx(worst, 1) + " days" : ": " + out.size() + " variation(s) sold out"),
                "Selling " + fx(s.units7 / 7.0, 1) + " units/day; supplier lead time is " + lead + " days. " + rm(s.revenue7) + " weekly revenue at risk.",
                "evidence", map(risky, 99, m -> ev(m.name, m.stock + " left · " + fx(m.rate, 1) + "/day · " + (Double.isInfinite(m.cover) ? "no sales" : fx(m.cover, 1) + "d cover"))), "target", itemTarget(s.id, s.name));
        List<D> list = map(risky, 99, m -> D.of("model_id", m.id, "name", m.name, "add", Math.max(10, (int) Math.ceil((Math.ceil(m.rate * (lead + 21)) - m.stock) / 10) * 10), "stock", m.stock));
        w.propose("update_stock", "Restock " + cut(s.name, 40) + " (+" + list.stream().mapToInt(x -> x.i("add")).sum() + " units)", itemTarget(s.id, s.name), D.of("item_id", s.id, "stock_list", list),
                "Covers ~" + (lead + 21) + " days of demand and avoids a stock-out in " + fx(worst, 1) + " days, protecting ≈" + rm(s.revenue7) + "/week revenue"
                        + (s.net == null ? "" : " (≈" + rm(s.net * s.units7) + "/week profit)") + " and the listing's search ranking.",
                "Approve once the supplier delivery is received – this adds the new units on top of live stock. Reorder quantity = daily run-rate × (lead time " + lead + "d + 21d safety) − current stock.",
                map(list, 99, x -> ev(x.s("name"), x.s("stock") + " in stock → +" + x.s("add"))), "medium", "restock:" + s.id);
    }

    private static void pricing(Work w, Stats s, double median) {
        D target = itemTarget(s.id, s.name);
        String name = cut(s.name, 36), key = "price:" + s.id;
        double change = s.baseOrders >= 6 ? (s.orders7 - s.baseOrders) / s.baseOrders : 0, views = s.viewsPrev7 > 0 ? (double) (s.views7 - s.viewsPrev7) / s.viewsPrev7 : 0,
                cr = s.crBase > 0 ? (s.cr7 - s.crBase) / s.crBase : 0, p = poissonCdf(s.orders7, s.baseOrders);
        boolean falling = change <= -w.th.f("sales_drop_pct") / 100 && p < 0.02;
        if (falling) {
            String driver = views < -0.2 && Math.abs(cr) < 0.25 ? "falling traffic (search ranking / competition)" : cr <= -0.25 ? "falling conversion (price, reviews or listing)" : "both traffic and conversion";
            w.find("falling:" + s.id, "warning", cut(s.name, 40) + " orders down " + spct(change) + " vs 3-week average", s.orders7 + " orders in 7 days vs ~" + fx(s.baseOrders, 0) + "/week before (p = " + fx(p, 3)
                    + "). Views " + spct(views) + ", conversion " + pct(s.crBase, 2) + " → " + pct(s.cr7, 2) + " (" + spct(cr) + "). Primary driver: " + driver + ".", "target", target);
        }
        if (s.margin == null) return;
        PriceChange pc = s.priceChange;
        if (pc != null && pc.to() > pc.from() && pc.daysAgo() <= 21) {
            String from = LocalDate.parse(pc.date()).minusDays(14).toString();
            double before = conversion(s.series.stream().filter(r -> r.s("date").compareTo(from) >= 0 && r.s("date").compareTo(pc.date()) < 0).toList()),
                    after = conversion(s.series.stream().filter(r -> r.s("date").compareTo(pc.date()) >= 0).toList());
            if (before > 0 && after < before * 0.75) {
                double el = Math.max(0.5, Math.log(before / Math.max(after, 0.0001)) / Math.log(pc.to() / pc.from()));
                Impact i = impact(s, pc.from(), el);
                w.find("pricehurt:" + s.id, "warning", "Price increase on " + name + " cut conversion " + spct(after / before - 1), "Price raised " + rm(pc.from()) + " → " + rm(pc.to()) + " on " + pc.date() + ". Conversion "
                        + pct(before, 2) + " → " + pct(after, 2) + " (implied price elasticity ≈ " + fx(el, 1) + ").", "target", target);
                if (i.profit1 > i.profit0) {
                    w.propose("update_price", "Revert " + name + " price to " + rm(pc.from()), target, priceParams(s, pc.from()), "Estimated weekly units " + fx(i.q0, 0) + " → " + fx(i.q1, 0) + " and weekly profit "
                                    + rm(i.profit0) + " → " + rm(i.profit1) + " (" + spct(i.profit1 / Math.max(i.profit0, 0.01) - 1) + "). Margin " + pct(s.margin) + " → " + pct(i.margin1) + ".",
                            "Demand for this item is price-sensitive (elasticity ≈ " + fx(el, 1) + " measured from the " + pc.date() + " price change). The higher price lost more volume than it gained per unit.",
                            List.of(ev("Conversion before", pct(before, 2)), ev("Conversion after", pct(after, 2)), ev("Units last 7d / prior 7d", s.units7 + " / " + s.unitsPrev7),
                                    ev("Unit cost incl. packaging", rm(i.unitCost))), "medium", key);
                }
                return;
            }
        }
        double net = s.net;
        if (s.margin < w.th.f("min_margin")) {
            double unit = s.price * (1 - s.feeRate) - net, goal = w.th.f("target_margin"), step = w.th.f("max_price_change_pct"), price = charm(Math.min(unit / (1 - s.feeRate - goal), s.price * (1 + step / 100)));
            Impact i = impact(s, price, 1);
            w.find("margin:" + s.id, s.margin < 0 ? "critical" : "warning", cut(s.name, 40) + " margin is " + pct(s.margin) + " after Shopee fees", "Price " + rm(s.price) + ", fees " + pct(s.feeRate) + " ("
                    + rm(s.price * s.feeRate) + "), cost+packaging " + rm(unit) + " → " + rm(net) + " per unit on " + s.units7 + " units/week.", "target", target);
            w.propose("update_price", "Raise " + name + " price " + rm(s.price) + " → " + rm(price), target, priceParams(s, price), "Margin " + pct(s.margin) + " → " + pct(i.margin1) + ". Even if volume falls "
                            + pct(1 - i.q1 / i.q0, 0) + " (unit-elastic assumption), weekly profit goes " + rm(i.profit0) + " → " + rm(i.profit1) + ".",
                    "Below the " + pct(w.th.f("min_margin"), 0) + " minimum margin. Raise is capped at " + fx(step, 0) + "% per step; target margin is " + pct(goal, 0) + ". Conversion is " + pct(s.cr7, 2) + " vs shop median "
                            + pct(median, 2) + ".", List.of(ev("Current net / unit", rm(net)), ev("Fee rate (from payout data)", pct(s.feeRate)), ev("Conversion vs median", pct(s.cr7, 2) + " vs " + pct(median, 2))), "medium", key);
        } else if (falling && views < -0.2 && s.margin > w.th.f("target_margin") + 0.05) {
            double price = charm(s.price * 0.9);
            Impact i = impact(s, price, 1.6);
            if (i.profit1 <= i.profit0 * 0.97) return;
            w.propose("update_price", "Cut " + name + " price " + rm(s.price) + " → " + rm(price) + " to win back traffic", target, priceParams(s, price), "Assuming elasticity ≈1.6: weekly units " + fx(i.q0, 0) + " → "
                            + fx(i.q1, 0) + ", weekly profit " + rm(i.profit0) + " → " + rm(i.profit1) + "; margin stays healthy at " + pct(i.margin1) + ".",
                    "Traffic fell " + spct(views) + " while conversion held – consistent with a cheaper competitor. Margin (" + pct(s.margin) + ") leaves room for a 10% cut. Re-check competitor prices before approving.",
                    List.of(ev("Units 7d vs prior", s.units7 + " vs " + s.unitsPrev7), ev("Views 7d vs prior", s.views7 + " vs " + s.viewsPrev7)), "medium", key);
        }
    }

    private static double conversion(List<D> days) {
        return days.stream().mapToDouble(r -> r.f("orders")).sum() / Math.max(1, days.stream().mapToDouble(r -> r.f("views")).sum());
    }

    private static Result products(Work w) {
        int lead = w.settings.i("lead_time_days");
        List<Stats> live = w.data.stats.stream().filter(s -> s.live).toList();
        double med = median(live.stream().filter(s -> s.views7 > 100).map(s -> s.cr7).toList());
        for (Stats s : live) {
            stockRisk(w, s, lead);
            pricing(w, s, med);
        }
        live.stream().filter(s -> s.name.trim().length() < 25 || s.description.trim().length() < 80).limit(3).forEach(s -> {
            int title = s.name.trim().length(), desc = s.description.trim().length();
            List<String> issues = new ArrayList<>();
            if (title < 25) issues.add("title is only " + title + " characters (no searchable keywords)");
            if (desc < 150) issues.add("description is only " + desc + " characters");
            if (s.views7 >= 150 && s.cr7 < med * 0.65) issues.add("conversion " + pct(s.cr7, 2) + " vs shop median " + pct(med, 2));
            double lift = med > 0 && s.cr7 > 0 ? Math.min(med / s.cr7, 1.6) : 1.3;
            w.find("listing:" + s.id, "warning", "Weak listing: " + cut(s.name, 40), String.join("; ", issues) + ". " + s.views7 + " views last 7 days are converting poorly.", "target", itemTarget(s.id, s.name));
            w.propose("update_item", "Rewrite listing for “" + cut(s.name, 40) + "”", itemTarget(s.id, s.name), betterListing(s), "Better search matching and buyer confidence. If conversion moves toward the shop median (" + pct(med, 2)
                            + "), weekly orders could rise from " + s.orders7 + " to ~" + Py.round(s.orders7 * lift) + ".",
                    "Issues: " + String.join("; ", issues) + ". Changes: Added key attributes and variations to the title; Structured description with specifications.",
                    List.of(ev("Current title", s.name), ev("Current description", desc == 0 ? "(empty)" : Py.cut(s.description, 160)), ev("Views / conversion (7d)", s.views7 + " / " + pct(s.cr7, 2))), "low", "listing:" + s.id, "rules", false);
        });
        long out = live.stream().flatMap(s -> s.models.stream()).filter(m -> m.stock == 0).count(), low = live.stream().flatMap(s -> s.models.stream()).filter(m -> lowStock(m, lead)).count(), falling = w.foundCount("falling:"),
                prices = w.proposals.stream().filter(p -> p.s("action_type").equals("update_price")).count(), listings = w.proposals.stream().filter(p -> p.s("action_type").equals("update_item")).count();
        List<Stats> known = live.stream().filter(s -> s.margin != null).toList();
        double margin = known.stream().mapToDouble(s -> s.margin * s.revenue30).sum() / Math.max(1, known.stream().mapToDouble(s -> s.revenue30).sum());
        if (w.findings.isEmpty()) w.find("healthy", "positive", "Catalogue healthy", "No stock, pricing or listing risks detected.");
        String summary = (low + out > 0 ? low + out + " variations need restocking. " : "") + (falling > 0 ? falling + " product(s) show falling sales. " : "") + (prices > 0 ? prices + " price change(s) recommended. " : "")
                + (listings > 0 ? listings + " weak listing(s) drafted for improvement." : "");
        List<D> rows = new ArrayList<>(map(live, 999, s -> D.of("item_id", s.id, "name", s.name, "price", s.price, "stock", s.stock, "days_cover", r2(s.cover()), "units7", s.units7, "units_prev7", s.unitsPrev7, "views7", s.views7,
                "cr7", r2(s.cr7 * 100), "margin", r2(s.margin, 100), "net_per_unit", r2(s.net, 1), "fee_rate", r2(s.feeRate * 100), "rating", s.rating)));
        rows.sort(Comparator.comparing(r -> -r.i("units7")));
        return w.report(low + out > 0 ? low + out + " stock risks · " + w.proposals.size() + " actions" : w.proposals.size() + " recommendations", summary.isEmpty() ? "Catalogue healthy." : summary,
                List.of(kpi("Live products", live.size(), "neutral"), kpi("Stock-out risk", low, low > 0 ? "warn" : "good"), kpi("Sold out", out, out > 0 ? "bad" : "good"),
                        kpi("Avg margin", pct(margin), margin < w.th.f("target_margin") ? "warn" : "good"), kpi("Falling sales", falling, falling > 0 ? "warn" : "good"), kpi("Median conversion", pct(med, 2), "neutral")),
                D.of("products", rows), new D());
    }

    // ------------------------------------------------------------ module 3: review intelligence
    /** theme → [keywords, fix] */
    private static final Map<String, String[]> THEMES = new LinkedHashMap<>();

    static {
        THEMES.put("quality", new String[]{"quality not good|poor quality|bad quality|low quality|quality (very )?bad|rosak|spoil|defect|stopped working|stop working|not working|cannot (charge|work)|battery (drains|cannot|die|habis)"
                + "|cepat habis|broke after|not durable|disconnect|no sound|shrink|leaks?\\b|pilling|fabric thin|black dots|tak tahan|cracked after",
                "Quarantine the current stock batch, QC-test a sample, and raise a defect claim with the supplier; consider pausing the listing until QC passes."});
        THEMES.put("packaging", new String[]{"packaging (very |so |too )?thin|thin (layer|packaging)|poor packaging|improve (packing|packaging)|pack(ing)? (fragile|properly)|packing (terlalu )?nipis|box (was )?crush|crushed|dented"
                + "|arrived (cracked|broken|damaged)|received (broken|cracked|damaged)|pecah|chipped|cracked|crack\\b",
                "Upgrade protective packaging for this SKU (double-wall carton, two layers of bubble wrap, corner protectors, FRAGILE sticker) and photograph packed parcels for dispute evidence."});
        THEMES.put("sizing", new String[]{"size (runs|not|tak)|runs small|too small|tight|kecik|kecil|fits like|not the oversized|tak oversized|size chart (not|wrong)|ukuran tak|doesn.t fit|does not fit|tak muat",
                "Correct the size chart (measure actual garments), add a clear “runs small – size up” note in the title/description, and add model height/weight to photos."});
        THEMES.put("delivery", new String[]{"delivery (very |so )?slow|slow delivery|lambat|parcel stuck|stuck for|courier late|\\blate\\b|took \\d+ days|waited (more|so|very)",
                "Review courier performance for affected parcels; steer buyers to the most reliable channel and proactively message buyers when tracking stalls."});
        THEMES.put("accuracy", new String[]{"different from|wrong (item|model|colour|color)|received wrong|not same|colour (not|more)|than picture|from picture|from photo",
                "Re-shoot product photos under neutral lighting, state the exact material/colour in the description, and double-check variation picking at packing."});
        THEMES.put("value", new String[]{"too expensive|not worth|cheaper elsewhere|price increased|mahal sangat",
                "Benchmark competitor prices and either justify the price in the listing (specs, warranty, bundle) or adjust it."});
        THEMES.put("service", new String[]{"seller slow|no response|reply my chat|no reply", "Tighten chat response SLAs (target < 1h) and use saved replies for common questions."});
    }

    private static final D REVIEW_REPLIES = D.of(
            "packaging", "We are truly sorry your item arrived damaged 🙏 We have upgraded our packaging for fragile items. Please chat with us so we can make this right for you.",
            "sizing", "Sorry the size did not fit as expected! We are updating our size chart to be more accurate. Please chat with us and we will help you with an exchange option.",
            "quality", "We are very sorry about the product issue. Our team is checking this batch with the supplier. Please chat with us with your order number so we can help you quickly.",
            "delivery", "Sorry for the delivery delay 🙏 We have escalated this with the courier to improve. Thank you for your patience and support!");

    private record Label(String sentiment, List<String> themes) {}

    private static Label label(D c) {
        List<String> themes = THEMES.keySet().stream().filter(t -> Py.search("(?i)" + THEMES.get(t)[0], c.s("comment"))).toList();
        int stars = c.i("rating_star");
        String s = stars >= 4 ? "positive" : stars == 3 ? "neutral" : "negative";
        if (stars == 4 && !themes.isEmpty()) s = "neutral";
        return new Label(s, s.equals("positive") ? List.of() : themes);
    }

    private record Theme(Voice of, String name, int count, double share, List<D> quotes) {}

    /** What buyers say about one product. */
    private static final class Voice {
        long id;
        String name;
        double recent, base, sd, negative, refunds;
        int recentN, baseN, n30;
        List<Theme> themes = new ArrayList<>();
    }

    private static double stars(List<D> c) {
        return c.stream().mapToDouble(x -> x.f("rating_star")).average().orElse(0);
    }

    private static Result reviews(Work w) {
        long now = w.now;
        Map<Object, Label> labels = new HashMap<>();
        for (D c : w.data.comments) labels.put(c.get("comment_id"), label(c));
        Function<D, Label> lab = c -> labels.get(c.get("comment_id"));
        List<D> r30 = w.data.comments.stream().filter(c -> c.lng("create_time") > now - 30L * DAY).toList();
        D dist = D.of("positive", 0, "neutral", 0, "negative", 0);
        for (D c : r30) dist.put(lab.apply(c).sentiment, dist.i(lab.apply(c).sentiment) + 1);
        List<Voice> voices = new ArrayList<>();
        for (D it : w.data.items) {
            Voice v = new Voice();
            v.id = it.lng("item_id");
            v.name = it.s("item_name");
            List<D> cs = w.data.comments.stream().filter(c -> c.lng("item_id") == v.id).toList(), recent = cs.stream().filter(c -> c.lng("create_time") > now - 14L * DAY).toList(),
                    base = cs.stream().filter(c -> c.lng("create_time") <= now - 14L * DAY).toList(), month = cs.stream().filter(c -> c.lng("create_time") > now - 30L * DAY).toList();
            v.recent = stars(recent);
            v.recentN = recent.size();
            v.base = stars(base);
            v.baseN = base.size();
            v.n30 = month.size();
            v.sd = Math.sqrt(recent.stream().mapToDouble(c -> Math.pow(c.f("rating_star") - v.recent, 2)).sum() / Math.max(1, v.recentN - 1));
            v.negative = month.stream().filter(c -> lab.apply(c).sentiment.equals("negative")).count() / (double) Math.max(1, v.n30);
            v.refunds = w.data.returns.stream().filter(r -> r.lng("item_id") == v.id && r.lng("create_time") > now - 30L * DAY && r.s("status").equals("REFUND_PAID")).mapToDouble(r -> r.f("refund_amount")).sum();
            for (String t : THEMES.keySet()) {
                List<D> hits = month.stream().filter(c -> lab.apply(c).themes.contains(t)).toList(), quotes = new ArrayList<>();
                hits.stream().filter(c -> c.b("comment")).limit(3).forEach(c -> quotes.add(ev("Review " + (quotes.size() + 1), c.s("rating_star") + "★ “" + Py.cut(c.s("comment"), 140) + "”")));
                if (!hits.isEmpty()) v.themes.add(new Theme(v, t, hits.size(), (double) hits.size() / v.n30, quotes));
            }
            v.themes.sort(Comparator.comparing(t -> -t.count));
            voices.add(v);
        }
        for (Voice v : voices) {
            double drop = v.base - v.recent, z = drop / ((v.sd == 0 ? 1 : v.sd) / Math.sqrt(Math.max(1, v.recentN)));
            if (v.recentN < 6 || v.baseN < 10 || drop < w.th.f("rating_drop") || z < 2 && v.recentN < 20) continue;
            w.find("rating:" + v.id, drop >= 0.7 ? "critical" : "warning", "Rating deteriorating: " + cut(v.name, 40), "Last 14 days " + Py.f2(v.recent) + "★ (" + v.recentN + " reviews) vs " + Py.f2(v.base) + "★ before (" + v.baseN
                            + "). Negative share last 30d: " + pct(v.negative, 0) + ".",
                    "evidence", v.themes.stream().limit(2).flatMap(t -> t.quotes.stream().limit(2).map(q -> ev(t.name, q.get("value")))).toList(), "target", itemTarget(v.id, v.name));
        }
        List<Theme> recurring = voices.stream().flatMap(v -> v.themes.stream()).filter(t -> t.count >= 4 && t.share >= 0.1).sorted(Comparator.comparing(t -> -t.count)).toList();
        for (Theme t : first(recurring, 8)) {
            Voice v = t.of;
            D target = itemTarget(v.id, v.name);
            w.find("theme:" + v.id + ":" + t.name, t.share >= 0.2 || t.name.equals("quality") && t.share >= 0.15 ? "critical" : "warning", "Recurring " + t.name + " complaints: " + cut(v.name, 38),
                    t.count + " of " + v.n30 + " reviews in 30 days (" + pct(t.share, 0) + ") mention " + t.name + "." + (v.refunds > 0 ? " " + rm(v.refunds) + " refunded on this product in 30 days." : ""),
                    "evidence", t.quotes, "recommendation", THEMES.get(t.name)[1], "target", target);
            String desc = w.data.item.get(v.id).s("description");
            if (t.name.equals("sizing") && !Py.search("(?i)sizing tip|size up", desc)) {
                w.propose("update_item", "Add sizing guidance to “" + cut(v.name, 36) + "”", target, D.of("item_id", v.id, "description", "📏 SIZING TIP: Many buyers find this fits about ONE SIZE SMALLER than expected. "
                                + "We recommend sizing up (e.g. order L if you usually wear M). Chat us your height/weight for advice!\n\n" + desc),
                        "Addresses the #1 complaint (" + t.count + " sizing reviews / 30d). Fewer wrong-size orders should cut sizing returns and lift the rating back toward " + fx(v.base, 1) + "★.",
                        "Buyers repeatedly report the garment runs small; setting expectations in the listing is the fastest fix while the size chart is re-measured.", t.quotes, "low", "sizefix:" + v.id, "rules", false);
            }
            if (t.name.equals("quality") && v.recentN >= 8 && v.negative >= 0.3 && v.base - v.recent >= 0.6) {
                String d7 = Sim.dateKey(now - 7L * DAY);
                List<D> week = w.data.daily.stream().filter(d -> d.lng("item_id") == v.id && d.s("date").compareTo(d7) >= 0).toList();
                w.propose("unlist_item", "Pause listing “" + cut(v.name, 36) + "” pending batch QC", target, D.of("item_id", v.id, "unlist", true), "Stops ~" + week.stream().mapToInt(d -> d.i("units")).sum()
                                + " potentially defective units/week reaching buyers (≈" + pct(t.share, 0) + " quality complaint rate), protecting shop rating and avoiding refunds (" + rm(v.refunds) + " already in 30d). Cost: ≈"
                                + rm(week.stream().mapToDouble(d -> d.f("sales")).sum()) + "/week revenue while paused.",
                        "Rating fell " + Py.f2(v.base) + "★ → " + Py.f2(v.recent) + "★ in 14 days with " + t.count + " quality complaints – consistent with a defective stock batch.", t.quotes, "high", "pause:" + v.id, "analysis", true);
            }
        }
        List<D> open = w.data.comments.stream().filter(c -> c.i("rating_star") <= 3 && !c.b("reply") && c.lng("create_time") > now - 14L * DAY).limit(10).toList();
        for (D c : open) {
            Label l = lab.apply(c);
            String name = w.data.item.getOrDefault(c.lng("item_id"), new D()).s("item_name");
            w.propose("reply_comment", "Reply to " + c.s("rating_star") + "★ review on “" + cut(name, 32) + "”", D.of("type", "comment", "id", c.s("comment_id"), "label", c.s("buyer_username") + " · " + c.s("rating_star") + "★"),
                    D.of("comment_id", c.get("comment_id"), "comment", REVIEW_REPLIES.s(l.themes.isEmpty() ? "" : l.themes.get(0),
                            "Thank you for your honest feedback. We are sorry it did not meet your expectations – please chat with us so we can help."), "review", c.get("comment"), "stars", c.get("rating_star")),
                    "Public replies to negative reviews reassure future shoppers reading the reviews and show the issue is being handled.", l.sentiment + " review" + (l.themes.isEmpty() ? "" : " about " + String.join(", ", l.themes))
                            + ", unanswered for " + fx((double) (now - c.lng("create_time")) / DAY, 1) + " days.", List.of(ev("Review", c.s("comment", "(stars only)"))), "low", "review_reply:" + c.s("comment_id"), "rules", false);
        }
        if (w.findings.isEmpty()) w.find("healthy", "positive", "Reviews healthy", "No deteriorating products or recurring complaints detected.");
        double n = Math.max(1, r30.size()), neg = dist.i("negative") / n;
        long worse = w.foundCount("rating:");
        List<D> top = new ArrayList<>(THEMES.keySet().stream().map(t -> D.of("theme", t, "count", r30.stream().filter(c -> lab.apply(c).themes.contains(t)).count())).toList());
        top.sort(Comparator.comparing(x -> -x.i("count")));
        List<D> rows = new ArrayList<>();
        for (Voice v : voices) {
            if (v.n30 > 0) rows.add(D.of("item_id", v.id, "name", v.name, "rating_14d", r2(v.recent), "n_14d", v.recentN, "rating_before", r2(v.base), "negative_share", Py.round(v.negative * 100),
                    "top_theme", v.themes.isEmpty() ? "" : v.themes.get(0).name, "mentions", v.themes.isEmpty() ? 0 : v.themes.get(0).count, "refunds_30d", r2(v.refunds)));
        }
        rows.sort(Comparator.comparing(r -> r.f("rating_14d")));
        return w.report(dist.s("negative") + " negative / " + r30.size() + " reviews (30d)", dist.s("negative") + " negative reviews in 30 days (" + pct(neg, 0) + "). " + (recurring.isEmpty() ? "No recurring complaint themes."
                        : "Recurring issues: " + recurring.stream().limit(3).map(t -> t.name + " on " + cut(t.of.name, 24)).collect(Collectors.joining("; ")) + "."),
                List.of(kpi("Reviews (30d)", r30.size(), "neutral"), kpi("Positive", pct(dist.i("positive") / n, 0), "good"), kpi("Neutral", pct(dist.i("neutral") / n, 0), "neutral"),
                        kpi("Negative", pct(neg, 0), neg > 0.12 ? "bad" : "neutral"), kpi("Deteriorating SKUs", worse, worse > 0 ? "bad" : "good"), kpi("Awaiting reply", open.size(), open.isEmpty() ? "good" : "warn")),
                D.of("products", rows, "themes", top, "recent", map(w.data.comments, 40, c -> D.of("comment_id", c.get("comment_id"), "product", cut(w.data.item.getOrDefault(c.lng("item_id"), new D()).s("item_name"), 40),
                        "stars", c.get("rating_star"), "sentiment", lab.apply(c).sentiment, "themes", String.join(", ", lab.apply(c).themes), "text", c.get("comment"), "buyer", c.s("buyer_username"), "replied", c.b("reply")))), new D());
    }

    // ------------------------------------------------------------ module 4: customer service
    private static final String THANKS = "(?i)((ok(ay)?|noted|alright|thanks?|thank you|terima kasih|tq|seller|dear)[\\s,.!🙏]*)+";
    private static final List<String> PRIORITY = List.of("return_refund", "complaint", "cancellation", "shipping_delay", "order_status", "product_question", "presale", "other", "no_reply_needed");
    private static final D STATUS_TEXT = D.of("UNPAID", "awaiting payment", "READY_TO_SHIP", "paid and being prepared for shipment", "PROCESSED", "packed and waiting for courier pickup", "SHIPPED", "in transit with the courier",
            "TO_CONFIRM_RECEIVE", "delivered", "COMPLETED", "completed", "IN_CANCEL", "pending cancellation", "CANCELLED", "cancelled", "TO_RETURN", "under return/refund");

    static String category(String message) {
        String t = message.toLowerCase(Locale.ROOT).trim();
        if (Py.full(THANKS, t)) return "no_reply_needed";
        if (Py.search("refund|pulang(kan)? duit|return|ganti|replace", t)) return "return_refund";
        if (Py.search("broken|pecah|damaged|rosak|defect|cannot work|cannot charge|not working|disappointed|kecewa|1 star|worst|teruk|wrong item|too small|tight|different from|is lost\\?\\?", t)) return "complaint";
        if (t.contains("cancel")) return "cancellation";
        if (Py.search("not moving|stuck|tak bergerak|not received|haven.t received|is it lost|tracking", t)) return "shipping_delay";
        if (Py.search("when.*ship|bila.*(pos|hantar|ship)|not shipped|belum ship|ship.*faster|ship my order", t)) return "order_status";
        if (Py.search("stock|stok|voucher|discount|\\bcod\\b|ship today|original|buy 3", t)) return "presale";
        return Py.search("\\?|can |boleh|got |ada |is it|does it|\\bfit\\b|size|compatible|warranty|how", t) ? "product_question" : "other";
    }

    private static String draft(String cat, D order, D item, D track, String name) {
        String hi = "Hi " + name, sn = order == null ? "" : order.s("order_sn"), st = order == null ? "" : order.s("order_status");
        return switch (cat) {
            case "order_status" -> order == null ? hi + ", thank you for your patience! Could you share your order number so we can check the status for you? 😊"
                    : hi + ", thank you for your patience! Your order " + sn + " is " + STATUS_TEXT.s(st, st) + "."
                    + (st.equals("READY_TO_SHIP") ? " We will arrange shipment today and you will receive the tracking number once it is picked up 🙏" : "");
            case "shipping_delay" -> order == null ? hi + ", sorry for the delay! Please share your order number and we will check with the courier right away."
                    : hi + ", so sorry for the delay 🙏 Your parcel " + sn + " (" + order.s("shipping_carrier") + ") was last updated " + (track == null ? "recently" : "at “" + track.s("location") + "”")
                    + ". We have raised a ticket with the courier and will update you within 24 hours.";
            case "complaint", "return_refund" -> hi + ", we are very sorry about this 🙏 Please submit a Return/Refund request in the Shopee app with photos of the item" + (sn.isEmpty() ? "" : " for order " + sn)
                    + ", and our team will review it as a priority.";
            case "cancellation" -> st.equals("IN_CANCEL") ? hi + ", noted – we have received your cancellation request for " + sn + " and will process it shortly."
                    : hi + ", noted! Please submit the cancellation request from your order page" + (sn.isEmpty() ? "" : " (" + sn + ")") + " and we will process it before shipping.";
            case "presale" -> hi + "! Yes, this item is ready stock" + (item == null ? "" : " (" + item.ds("models").stream().mapToInt(m -> m.i("stock")).sum() + " available)")
                    + " and we ship from Shah Alam within 24 hours. Free shipping for orders above RM30 😊";
            case "product_question" -> item == null ? hi + "! Thanks for your question – let me check and get back to you shortly 😊"
                    : hi + "! Thanks for your interest in " + cut(item.s("item_name"), 40) + ". You can find the full specifications in the description section – let me check the details for you and get back shortly 😊";
            case "no_reply_needed" -> "";
            default -> hi + ", thanks for reaching out! How can we help you today? 😊";
        };
    }

    /** The buyer's unanswered messages from the last day of the chat. */
    private static List<D> unanswered(D chat) {
        List<D> fresh = new ArrayList<>(), msgs = chat.ds("messages");
        for (int i = msgs.size() - 1; i >= 0; i--) {
            D m = msgs.get(i);
            if (m.s("sender").equals("seller") || !fresh.isEmpty() && fresh.get(0).lng("created_timestamp") - m.lng("created_timestamp") > 24 * HOUR) break;
            if (m.s("sender").equals("buyer")) fresh.add(0, m);
        }
        while (fresh.size() > 1 && fresh.get(0).s("message_type").equals("text") && Py.full(THANKS, fresh.get(0).d("content").s("text"))) fresh.remove(0);
        return fresh;
    }

    private static void triage(Work w, D chat, List<D> rows) {
        List<D> fresh = unanswered(chat);
        List<String> texts = fresh.stream().filter(m -> m.s("message_type").equals("text")).map(m -> m.d("content").s("text")).toList();
        if (texts.isEmpty()) return;
        D perf = w.data.perf, last = fresh.get(fresh.size() - 1), item = null, order = null;
        String all = String.join(" ", texts), joined = String.join(" / ", texts), buyer = chat.s("buyer_username");
        List<String> inText = Py.findall("\\b\\d{6}[A-Z0-9]{8}\\b", all);
        String sn = fresh.stream().map(m -> m.d("content").s("order_sn")).filter(x -> !x.isEmpty()).findFirst().orElse(inText.isEmpty() ? "" : inText.get(0));
        for (D m : fresh) if (item == null && m.d("content").b("item_id")) item = w.data.item.get(m.d("content").lng("item_id"));
        if (!sn.isEmpty()) {
            order = w.data.order.get(sn);
            if (order == null && (order = Sim.order(sn)) != null) order.put("recipient", Sim.jo(order.get("recipient")));
            if (order != null && order.lng("buyer_user_id") != chat.lng("buyer_user_id")) order = null;  // never answer about someone else's order
        } else if (item == null) {
            for (D o : w.data.orders) if (o.lng("buyer_user_id") == chat.lng("buyer_user_id") && (order == null || o.lng("create_time") > order.lng("create_time"))) order = o;
        }
        D track = order == null ? null : Sim.get("SELECT location FROM tracking_events WHERE order_sn = ? ORDER BY ts DESC LIMIT 1", order.s("order_sn"));
        Set<String> cats = new HashSet<>(texts.stream().map(Modules::category).toList());
        String cat = PRIORITY.stream().filter(cats::contains).findFirst().orElse("other"), label = cat.replace('_', ' ');
        boolean sensitive = List.of("complaint", "return_refund").contains(cat), escalate = sensitive && Py.search("(?i)1 star|report|scam|lawyer|police|very disappointed", all);
        double wait = (double) (w.now - fresh.get(0).lng("created_timestamp")) / HOUR;
        Object cid = chat.get("conversation_id");
        rows.add(D.of("conversation_id", cid, "buyer", buyer, "category", cat, "sentiment", sensitive ? "negative" : "neutral", "sensitive", sensitive, "escalate", escalate, "waiting_hours", Py.round(wait, 1),
                "message", Py.cut(joined, 200), "order_sn", order == null ? "" : order.s("order_sn")));
        if (escalate) w.find("escalate:" + cid, "critical", "Escalation: " + buyer + " (" + label + ")", "Complaint / refund request. “" + Py.cut(all, 160) + "”");
        String reply = draft(cat, order, item, track, firstName(order == null ? buyer : order.d("recipient").s("name", buyer)));
        if (reply.isEmpty()) return;
        List<D> evidence = new ArrayList<>(List.of(ev("Buyer wrote", Py.cut(joined, 300))));
        if (order != null) evidence.add(ev("Order", order.s("order_sn") + " · " + order.s("order_status") + " · " + rm(order.f("total_amount"))));
        w.propose("send_chat_message", (sensitive ? "Sensitive reply" : "Reply") + " to " + buyer + " · " + label, D.of("type", "conversation", "id", Py.s(cid), "label", buyer),
                D.of("to_id", chat.get("buyer_user_id"), "conversation_id", cid, "text", reply, "category", cat, "reply_to_message_id", last.get("message_id"), "buyer_messages", texts),
                "Buyer has waited " + (wait < 1 ? Py.round(wait * 60) + " min" : fx(wait, 1) + "h") + ". Replying within 12h counts toward chat response rate (now " + perf.s("chat_response_rate") + "%, target ≥ "
                        + perf.d("targets").s("chat_response_rate") + "%)." + (sensitive ? " Complaint handling affects whether the buyer leaves a negative review or escalates to Shopee." : ""),
                label + (order != null ? " about order " + order.s("order_sn") + " (" + STATUS_TEXT.s(order.s("order_status"), order.s("order_status")) + ")" : item != null ? " about " + cut(item.s("item_name"), 40) : "") + "."
                        + (escalate ? " Escalated: Complaint / refund request" : ""), evidence, sensitive ? "medium" : "low", "chat:" + cid + ":" + last.s("message_id"), "rules", sensitive);
    }

    private static void refundDecision(Work w, D r) {
        String sn = r.s("return_sn"), reason = r.s("reason");
        double amount = r.f("refund_amount"), due = Math.max(0, (double) (r.lng("due_date") - w.now) / HOUR), offer = r2(amount * 0.4);
        D order = w.data.order.get(r.s("order_sn")), it = w.data.item.get(r.lng("item_id")), target = D.of("type", "return", "id", sn, "label", sn + " · " + r.s("buyer_username"));
        long same = w.data.returns.stream().filter(x -> x.lng("item_id") == r.lng("item_id") && x.s("reason").equals(reason) && !x.s("return_sn").equals(sn) && x.lng("create_time") > w.now - 30L * DAY).count();
        w.find("return:" + sn, due < 24 ? "critical" : "warning", "Return request " + sn + " – " + r.s("text_reason"), r.s("buyer_username") + " · " + rm(amount) + " · respond within " + fx(due, 0)
                + "h or Shopee auto-refunds." + (same > 0 ? " " + same + " other “" + reason + "” returns on this product in 30 days." : ""));
        List<D> evidence = List.of(ev("Reason", reason + " – " + r.s("text_reason")), ev("Product", it == null ? r.s("item_id") : cut(it.s("item_name"), 60)),
                ev("Order", order == null ? r.s("order_sn") : order.s("order_sn") + " · " + rm(order.f("total_amount")) + " · " + order.s("payment_method")), ev("Same issue on this product (30d)", String.valueOf(same)));
        if (reason.equals("DIFFERENT_DESCRIPTION") && amount > 20) {
            w.propose("offer_partial_refund", "Offer " + rm(offer) + " partial refund for " + sn + " (sizing)", target, D.of("return_sn", sn, "amount", offer, "refund_amount", amount),
                    "Buyer keeps the item; saves " + rm(amount - offer) + " vs a full refund and avoids return shipping. ~65% of buyers accept partial offers; otherwise Shopee mediates.",
                    "Size mismatch is not a defect – a partial refund is a fair, common resolution. Our listing contributed (recurring sizing complaints), so a dispute would likely fail.", evidence, "medium", "return:" + sn,
                    "analysis", true);
            return;
        }
        w.propose("accept_return", "Approve " + rm(amount) + " refund for " + sn, target, D.of("return_sn", sn, "refund_amount", amount), "Resolves the case before the " + fx(due, 0)
                        + "h deadline (Shopee auto-refunds anyway if ignored, but counts it against the shop). Cost " + rm(amount) + ".",
                same > 0 ? "This matches a recurring problem on the product (" + same + " similar returns), so the claim is credible and a dispute would likely fail."
                        : amount <= 30 ? "Low value – the cost of disputing exceeds the refund." : "Buyer reports a fault on our side; accepting is the fastest resolution.", evidence, "medium", "return:" + sn, "analysis", true);
    }

    private static Result service(Work w) {
        D perf = w.data.perf;
        List<D> rows = new ArrayList<>(), open = w.data.returns.stream().filter(r -> r.s("status").equals("REQUESTED")).toList();
        for (D c : w.data.chats()) triage(w, c, rows);
        for (D r : open) refundDecision(w, r);
        List<Double> waits = rows.stream().filter(r -> !r.s("category").equals("no_reply_needed")).map(r -> r.f("waiting_hours")).toList();
        double longest = waits.stream().mapToDouble(x -> x).max().orElse(0), rate = perf.f("chat_response_rate"), goal = perf.d("targets").f("chat_response_rate");
        long sens = rows.stream().filter(r -> r.b("sensitive")).count(), esc = rows.stream().filter(r -> r.b("escalate")).count();
        if (longest > 6) {
            w.find("slow", "warning", waits.stream().filter(x -> x > 6).count() + " buyer(s) waiting more than 6 hours",
                    "Oldest unanswered: " + fx(longest, 1) + "h. Threads unanswered after 12h lower the chat response rate (" + perf.s("chat_response_rate") + "%).");
        }
        if (rate < goal) w.find("crr", "warning", "Chat response rate " + perf.s("chat_response_rate") + "% is below Shopee's " + fx(goal, 0) + "% target", "Preferred Seller status requires ≥ 80% (measured over 30 days).");
        if (w.findings.isEmpty()) w.find("healthy", "positive", "Inbox under control", "No buyers waiting for a reply.");
        List<D> cats = PRIORITY.stream().map(c -> D.of("category", c, "count", rows.stream().filter(r -> r.s("category").equals(c)).count())).filter(c -> c.b("count")).toList();
        rows.sort(Comparator.comparing((D r) -> !r.b("sensitive")).thenComparing(r -> -r.f("waiting_hours")));
        return w.report(waits.size() + " to reply · " + sens + " sensitive · " + open.size() + " returns", waits.size() + " buyers need a reply" + (sens > 0 ? ", " + sens + " of them sensitive (complaints/refunds)" : "") + ". "
                        + (open.isEmpty() ? "" : open.size() + " return request(s) need a decision."),
                List.of(kpi("Need reply", waits.size(), waits.size() > 10 ? "warn" : "neutral"), kpi("Sensitive", sens, sens > 0 ? "warn" : "good"), kpi("Escalations", esc, esc > 0 ? "bad" : "good"),
                        kpi("Oldest wait", waits.isEmpty() ? "–" : fx(longest, 1) + "h", "neutral"), kpi("Open returns", open.size(), open.isEmpty() ? "good" : "warn"),
                        kpi("Chat response rate", perf.s("chat_response_rate") + "%", rate < goal ? "bad" : "good")), D.of("inbox", rows, "categories", cats), new D());
    }

    // ------------------------------------------------------------ module 5: sales and BI
    private static boolean campaign(String date) {
        LocalDate d = LocalDate.parse(date);
        return d.getMonthValue() == d.getDayOfMonth() && d.getMonthValue() >= 9;
    }

    private static boolean payday(List<D> days) {
        return days.stream().map(d -> LocalDate.parse(d.s("date")).getDayOfMonth()).anyMatch(d -> d >= 25 || d <= 2);
    }

    private static D totals(List<D> days) {
        D t = new D();
        for (String k : List.of("gmv", "orders", "units", "views", "fees", "refunds", "cogs", "profit")) t.put(k, days.stream().mapToDouble(d -> d.f(k)).sum());
        return t.set("aov", t.f("gmv") / Math.max(1, t.f("orders")), "cr", t.f("orders") / Math.max(1, t.f("views")), "margin", t.b("gmv") ? t.f("profit") / t.f("gmv") : 0, "orders", (long) t.f("orders"));
    }

    private static void anomalies(Work w, List<Stats> live, String today) {
        for (Stats s : live) {
            List<D> done = s.series.stream().filter(r -> r.s("date").compareTo(today) < 0).toList(), last3 = Py.last(done, 3);
            List<D> before = Py.last(done.subList(0, done.size() - last3.size()).stream().filter(r -> !campaign(r.s("date"))).toList(), 14);
            if (last3.size() < 3 || before.size() < 10) continue;
            double expected = before.stream().mapToDouble(r -> r.f("units")).average().orElse(0) * 3;
            int got = last3.stream().mapToInt(r -> r.i("units")).sum();
            if (expected >= 6 && poissonCdf(got, expected) < 0.01) {
                w.find("drop:" + s.id, "warning", "Unusual sales drop: " + cut(s.name, 40), got + " units in the last 3 days vs ~" + fx(expected, 0) + " expected from the prior 2 weeks (p < 0.01). Views "
                                + spct((double) s.views7 / Math.max(1, s.viewsPrev7) - 1) + " w/w, conversion " + pct(s.crBase, 2) + " → " + pct(s.cr7, 2) + ".", "target", itemTarget(s.id, s.name),
                        "recommendation", s.cr7 < s.crBase * 0.75 ? "Conversion-driven – check recent price changes, new negative reviews or stock-outs on popular variations."
                                : "Traffic-driven – check search ranking, competitor pricing or an ended promotion.");
            } else if (s.views7 >= 200 && s.crBase > 0 && s.cr7 < s.crBase * (1 - w.th.f("conversion_drop_pct") / 100) && poissonCdf(s.orders7, s.views7 * s.crBase) < 0.01) {
                w.find("cr:" + s.id, "warning", "Conversion drop: " + cut(s.name, 40), "Conversion " + pct(s.crBase, 2) + " → " + pct(s.cr7, 2) + " (" + spct(s.cr7 / s.crBase - 1) + ") on " + s.views7 + " views.",
                        "target", itemTarget(s.id, s.name));
            }
        }
    }

    private static Result sales(Work w) {
        long now = w.now;
        String today = Sim.dateKey(now);
        Map<String, D> days = new LinkedHashMap<>();
        for (int i = 29; i >= 0; i--) {
            String d = Sim.dateKey(now - (long) i * DAY);
            days.put(d, D.of("date", d, "gmv", 0.0, "orders", 0, "units", 0, "views", 0, "fees", 0.0, "refunds", 0.0, "cogs", 0.0, "profit", 0.0));
        }
        for (D r : w.data.daily) {
            D d = days.get(r.s("date"));
            if (d != null) d.set("gmv", d.f("gmv") + r.f("sales"), "orders", d.lng("orders") + r.lng("orders"), "units", d.lng("units") + r.lng("units"), "views", d.lng("views") + r.lng("views"));
        }
        Map<Long, Double> itemProfit = new HashMap<>();
        for (D o : w.data.orders) {
            D d = days.get(Sim.dateKey(o.lng("create_time")));
            if (d == null || !ShopData.sold(o)) continue;
            ShopData.Profit p = w.data.profit(o);
            d.set("fees", d.f("fees") + p.fees(), "cogs", d.f("cogs") + p.cogs(), "profit", d.f("profit") + p.profit(), "refunds", d.f("refunds") + p.refund());
            double total = o.ds("lines").stream().mapToDouble(l -> l.f("discounted_price") * l.i("quantity")).sum();
            for (D l : o.ds("lines")) itemProfit.merge(l.lng("item_id"), p.profit() * l.f("discounted_price") * l.i("quantity") / (total == 0 ? 1 : total), Double::sum);
        }
        List<D> series = new ArrayList<>(days.values());
        for (D d : series) {
            for (String k : List.of("gmv", "fees", "refunds", "cogs", "profit")) d.put(k, r2(d.f(k)));
            d.set("cr", d.b("views") ? r2(d.f("orders") / d.f("views") * 100) : 0, "campaign", campaign(d.s("date")) ? 1 : 0);
        }
        D tday = series.get(29), yest = series.get(28), week = totals(series.subList(22, 29)), prev = totals(series.subList(15, 22));
        double growth = week.f("gmv") / Math.max(1, prev.f("gmv")) - 1;
        w.find("weekly", growth >= 0 ? "positive" : "info", "Last 7 days: " + rm(week.f("gmv")) + " sales, " + rm(week.f("profit")) + " est. profit", week.s("orders") + " orders ("
                + spct(week.f("orders") / Math.max(1, prev.f("orders")) - 1) + " vs prior week" + (payday(series.subList(15, 22)) && !payday(series.subList(22, 29)) ? ", which included the month-end payday peak" : "") + "), AOV "
                + rm(week.f("aov")) + ", conversion " + pct(week.f("cr"), 2) + ", net margin " + pct(week.f("margin")) + " after " + rm(week.f("fees")) + " Shopee fees, " + rm(week.f("refunds")) + " refunds and "
                + rm(week.f("cogs")) + " COGS.");
        if (campaign(today)) {
            w.find("campaign", "positive", "Campaign day (" + today.substring(5).replace('-', '.') + ") – traffic elevated", "Today so far: " + rm(tday.f("gmv")) + " from " + tday.s("orders") + " orders with "
                    + Py.round(((now + 8 * HOUR) % DAY) * 100.0 / DAY) + "% of the day elapsed (yesterday: " + rm(yest.f("gmv")) + "). Expect a dip tomorrow – don't treat it as an anomaly.");
        }
        List<D> base = series.subList(14, 28).stream().filter(d -> !d.b("campaign")).toList();
        double mean = base.stream().mapToDouble(d -> d.f("gmv")).average().orElse(0), sd = Math.sqrt(base.stream().mapToDouble(d -> Math.pow(d.f("gmv") - mean, 2)).sum() / Math.max(1, base.size() - 1)),
                z = sd > 0 ? (yest.f("gmv") - mean) / sd : 0;
        if (!yest.b("campaign") && z < -2) w.find("shopdrop", "warning", "Unusual drop in shop sales yesterday", rm(yest.f("gmv")) + " vs a 14-day typical " + rm(mean) + " (z = " + fx(z, 1) + ").");
        List<Stats> live = w.data.stats.stream().filter(s -> s.live).toList();
        anomalies(w, live, today);
        double cr = median(live.stream().map(s -> s.cr7).toList()), views = median(live.stream().map(s -> (double) s.views7).toList());
        Map<Long, Stats> byId = new HashMap<>();
        List<D> table = new ArrayList<>();
        for (Stats s : live) {
            byId.put(s.id, s);
            double margin = s.margin == null ? 0 : s.margin, trend = s.baseOrders > 0 ? (s.orders7 - s.baseOrders) / s.baseOrders : 0;
            String action = s.margin != null && margin < 0.1 ? "Fix margin" : w.found("drop:" + s.id, "cr:" + s.id) ? "Investigate" : margin >= 0.35 && s.cr7 >= cr && s.cover() >= 14 && trend > -0.15 ? "Promote"
                    : s.views7 >= views && s.cr7 < cr * 0.7 ? "Improve" : "Maintain";
            table.add(D.of("item_id", s.id, "name", s.name, "revenue_30d", r2(s.revenue30), "profit_30d", r2(itemProfit.getOrDefault(s.id, 0.0)), "units_30d", s.units30, "margin", r2(s.margin, 100), "views_7d", s.views7,
                    "cr_7d", r2(s.cr7 * 100), "trend", s.unitsPrev7 > 0 ? r2((double) (s.units7 - s.unitsPrev7) / s.unitsPrev7 * 100) : 0, "rating", s.rating, "days_cover", r2(s.cover()), "action", action, "boosted", s.boosted));
        }
        table.sort(Comparator.comparing(r -> -r.f("profit_30d")));
        List<D> top = first(table, 3), losers = table.stream().filter(t -> t.f("profit_30d") < 0 || t.f("margin", 100) < 5).toList(),
                promote = table.stream().filter(t -> t.s("action").equals("Promote") && !t.b("boosted")).limit(2).toList(), improve = table.stream().filter(t -> List.of("Improve", "Investigate").contains(t.s("action"))).toList();
        double best = top.stream().mapToDouble(t -> t.f("profit_30d")).sum();
        w.find("top", "info", "Top profit drivers: " + top.stream().map(t -> cut(t.s("name"), 22)).collect(Collectors.joining(", ")), "These " + top.size() + " products generated "
                + pct(best / Math.max(1, table.stream().mapToDouble(t -> t.f("profit_30d")).sum()), 0) + " of 30-day profit (" + rm(best) + ").");
        if (!losers.isEmpty()) {
            w.find("losers", "warning", losers.size() + " product(s) barely profitable or loss-making",
                    losers.stream().map(t -> cut(t.s("name"), 30) + " (" + t.s("margin", "?") + "% margin, " + rm(t.f("profit_30d")) + " in 30d)").collect(Collectors.joining("; ")));
        }
        for (D t : promote) {
            Stats s = byId.get(t.lng("item_id"));
            double extra = s.views7 / (7.0 * 24) * 4 * 1.8 * 1.2 * s.cr7;
            w.propose("boost_item", "Boost “" + cut(s.name, 36) + "” for 4 hours", itemTarget(s.id, s.name), D.of("item_id_list", List.of(s.id)), "≈" + Math.max(1, Py.round(extra)) + " extra orders during the boost window (≈"
                            + rm(extra * s.net) + " extra profit) – free to use, 5 boost slots available.",
                    "Best combination of margin (" + pct(s.margin) + "), conversion (" + pct(s.cr7, 2) + " vs median " + pct(cr, 2) + ") and stock cover (" + fx(t.f("days_cover"), 0) + " days).",
                    List.of(ev("30-day profit", rm(t.f("profit_30d"))), ev("Rating", fx(s.rating, 1) + "★"), ev("Trend (units w/w)", (t.f("trend") >= 0 ? "+" : "") + t.s("trend") + "%")), "low", "boost:" + s.id + ":" + today);
        }
        if (!improve.isEmpty()) {
            w.find("improve", "info", "Improve / investigate: " + improve.stream().map(t -> cut(t.s("name"), 24)).collect(Collectors.joining(", ")),
                    "High traffic but weak conversion, or an unusual drop – see the Products and Reviews modules for root causes.");
        }
        List<D> weeks = new ArrayList<>();
        for (int i = 3; i >= 0; i--) {
            List<D> span = series.subList(22 - i * 7, 29 - i * 7);
            D t = totals(span);
            weeks.add(D.of("week", span.get(0).s("date") + " → " + span.get(6).s("date"), "gmv", r2(t.f("gmv")), "orders", t.get("orders"), "profit", r2(t.f("profit")), "margin", r2(t.f("margin") * 100), "aov", r2(t.f("aov")),
                    "fees", r2(t.f("fees")), "refunds", r2(t.f("refunds"))));
        }
        return w.report(rm(week.f("gmv")) + " / 7d · " + pct(week.f("margin")) + " margin", "Last 7 days: " + rm(week.f("gmv")) + " sales (" + spct(growth) + " w/w) and " + rm(week.f("profit")) + " estimated profit ("
                        + pct(week.f("margin")) + " margin). " + (promote.isEmpty() ? "" : "Promote " + promote.stream().map(p -> cut(p.s("name"), 24)).collect(Collectors.joining(" and ")) + ". ")
                        + (improve.isEmpty() ? "" : improve.size() + " product(s) need improvement or investigation."),
                List.of(kpi("Today (so far)", rm(tday.f("gmv")), "neutral").set("hint", tday.s("orders") + " orders"), kpi("Yesterday", rm(yest.f("gmv")), "neutral").set("hint", yest.s("orders") + " orders"),
                        kpi("Sales 7d", rm(week.f("gmv")), growth >= 0 ? "good" : "warn").set("hint", spct(growth) + " w/w"),
                        kpi("Est. profit 7d", rm(week.f("profit")), week.f("margin") > 0.2 ? "good" : "warn").set("hint", pct(week.f("margin")) + " margin"), kpi("AOV 7d", rm(week.f("aov")), "neutral"),
                        kpi("Conversion 7d", pct(week.f("cr"), 2), "neutral")), D.of("products", table, "weeks", weeks), D.of("daily", series));
    }
}
