package com.enterprisebuddy.console;

import com.enterprisebuddy.toolkit.Purchasing;
import com.enterprisebuddy.toolkit.Suppliers;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;
import com.enterprisebuddy.util.Web;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

import static com.enterprisebuddy.util.Py.cut;
import static com.enterprisebuddy.util.Py.g;

/**
 * Auto-reorder from suppliers and scheduled social posting. A rule fires on a schedule or when stock runs low and creates an
 * order draft with a plain-English "why this amount". Payment always waits for the owner; approving marks it paid (SIMULATED).
 * Messages are prepared as click-to-chat links; with TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID the owner's summary is also sent.
 */
public final class Automations {
    private Automations() {}

    static final List<String> PLATFORMS = List.of("Instagram", "Facebook", "TikTok");

    private static D rule(String id, String name, String po, String material, D trigger, String channel, String contact, String phone, boolean on) {
        return D.of("id", id, "business_id", Workspace.SAMPLE, "name", name, "po_id", po, "material", material, "trigger", trigger,
                "contact", D.of("channel", channel, "name", contact + " (demo contact)", "phone", phone), "enabled", on, "last_fired", null);
    }

    public static D load() {
        synchronized (Store.LOCK) {
            D d = Store.obj(Store.file("automations.json"));
            if (d == null) {
                d = D.of("rules", !Space.now().demo ? new ArrayList<>() : Py.list(
                        rule("R1", "Chocolate chips — reorder when cookies run low", "PO-2026-09-30-02", "Chocolate chips", D.of("type", "low_stock", "product_id", "P001"), "whatsapp", "Healthy Baker Malaysia", "60110000001", true),
                        rule("R2", "Flour — weekly order every Monday 09:00", "PO-2026-09-30-04", "Flour", D.of("type", "schedule", "weekday", "Mon", "time", "09:00"), "whatsapp", "PJ Grocer Sdn Bhd", "60110000002", true),
                        rule("R3", "Wax paper — every 14 days", "PO-2026-09-30-03", "Wax paper", D.of("type", "every_days", "days", 14, "time", "10:00"), "telegram", "Image Magic", "60110000003", false)),
                        "orders", new ArrayList<>(), "outbox", new ArrayList<>(), "posts", new ArrayList<>(), "log", new ArrayList<>());
                save(d);
            }
            return d;
        }
    }

    private static void save(D d) {
        Store.write("automations.json", d);
    }

    public static <T> T edit(Function<D, T> change) {
        synchronized (Store.LOCK) {
            D d = load();
            T out = change.apply(d);
            save(d);
            return out;
        }
    }

    public static void log(D d, String text, String kind, Object... extra) {
        d.ll("log").add(D.of("at", Py.iso(), "kind", kind, "text", text).set(extra));
        d.put("log", Py.last(d.l("log"), 400));
    }

    private static D ops(String pid) {
        return Store.objOr(Disk.path("data/output/ops_findings.json")).d("stock_and_replenishment").d(pid);
    }

    private static List<D> purchaseOrders() {
        return Store.objOr(Disk.path("data/output/purchase_orders.json")).ds("purchase_orders");
    }

    public static D po(String id) {
        return purchaseOrders().stream().filter(p -> p.s("order_id").equals(id)).findFirst().orElse(null);
    }

    // ------------------------------------------------------------ ingredient stock (owner counts and low levels)
    /** SYNTHETIC starting counts in recipe units; the owner edits them to real counts. */
    private static final Object[] SEED = {"Flour", 6000, 5000, "Butter", 1500, 2000, "Chocolate chips", 400, 1000, "Paper cookie bag", 30, 50, "Tea bag", 160, 100, "Sugar", 3000, 2000,
            "Lemon syrup", 1800, 1000, "Plastic cup 500ml", 120, 100, "Banana", 8, 12, "Muffin cup", 150, 100, "Chicken filling", 1500, 1000, "Spice mix", 300, 200, "Wax paper", 80, 50,
            "Rolled oats", 2500, 2000, "Honey", 900, 500, "Peanut butter", 600, 300, "Granola bar wrapper", 70, 50};

    private static D stockDoc() {
        D d = Store.obj(Store.file("ingredient_stock.json"));
        if (d != null) return d;
        if (!Space.now().demo) return new D();
        D units = new D(), rows = new D();
        for (D r : Disk.csv(Disk.path("data/sample/materials.csv"))) units.put(r.s("material_name"), r.s("unit"));
        for (int i = 0; i < SEED.length; i += 3) {
            rows.put((String) SEED[i], D.of("qty", SEED[i + 1], "unit", units.s((String) SEED[i]), "threshold", SEED[i + 2], "counted_at", Py.iso(), "synthetic", true));
        }
        d = D.of(Workspace.SAMPLE, rows);
        Store.write("ingredient_stock.json", d);
        return d;
    }

    /** material -> {qty, unit, threshold, ...} for one business. */
    public static D stock(String bid) {
        return Store.locked(() -> stockDoc().d(bid));
    }

    /** One ingredient, or null. */
    public static D stockOf(String bid, String material) {
        return stock(bid).get(material) instanceof D d ? d : null;
    }

    public static boolean isLow(D s) {
        return s.f("qty") <= (s.b("threshold") ? s.f("threshold") : -1);
    }

    public static D setStock(String bid, String material, D patch) {
        synchronized (Store.LOCK) {
            D d = stockDoc(), rows = d.dd(bid);
            if (rows.get(material) == null) rows.put(material, D.of("qty", 0, "unit", "", "threshold", 0));
            D s = rows.d(material);
            if (patch.get("qty") != null) s.set("qty", Math.max(0, Py.flt(patch.get("qty"))), "counted_at", Py.iso(), "synthetic", false);
            if (patch.get("threshold") != null) s.put("threshold", Math.max(0, Py.flt(patch.get("threshold"))));
            for (String k : List.of("supplier_url", "phone", "unit", "supplier", "planned_by", "price_note")) if (patch.get(k) != null) s.put(k, cut(patch.s(k), 500));
            s.putIfAbsent("added_at", Py.iso());
            Store.write("ingredient_stock.json", d);
            return s;
        }
    }

    public static D removeStock(String bid, String material) {
        synchronized (Store.LOCK) {
            D d = stockDoc();
            Object hit = d.d(bid).remove(material);
            Store.write("ingredient_stock.json", d);
            return hit instanceof D h ? h : null;
        }
    }

    // ------------------------------------------------------------ reorder: why this amount
    record Topup(int packs, String why) {}

    /** Packs needed to bring stock back to twice the low level, or null when units do not compare. */
    static Topup topup(D stock, String pack) {
        Suppliers.Amount a = Suppliers.parseAmountUnit(pack);
        if (stock == null || a == null || a.base() == null || a.base().signum() <= 0 || !a.unit().equals(stock.s("unit"))) return null;
        double need = 2 * stock.f("threshold") - stock.f("qty"), size = a.base().doubleValue();
        if (need <= 0) return new Topup(1, "already above 2 × low level — ordering 1 pack");
        int packs = Math.max(1, (int) Math.ceil(need / size));
        return new Topup(packs, "top up to 2 × low level: 2 × " + g(stock.f("threshold")) + " − " + g(stock.f("qty")) + " = " + g(need) + " " + stock.s("unit") + " → " + packs + " pack(s) of " + pack
                + " (" + g(size) + " " + stock.s("unit") + " each)");
    }

    private static boolean lowStockRule(D rule) {
        return rule.d("trigger").s("type").equals("low_stock");
    }

    /** A purchase-order-shaped view of a rule that buys from a supplier listing. */
    private static D listingPo(D rule) {
        D l = rule.d("listing");
        Topup t = lowStockRule(rule) ? topup(stockOf(rule.s("business_id"), rule.s("material")), l.s("pack")) : null;
        int packs = t != null ? t.packs : l.i("packs", 1);
        double price = l.f("unit_price");
        D line = D.of("material", rule.s("material"), "quantity_needed", "set by you", "packs", String.valueOf(packs), "pack_size", l.s("pack", "pack"), "unit_price", Py.f2(price),
                "line_total", Py.f2(price * packs), "needs_review", false, "review_reasons", List.of());
        return D.of("order_id", "LST-" + rule.s("id"), "supplier_name", l.s("supplier"), "source_url", l.s("source_url"), "retrieved_at", l.s("retrieved_at"), "lines", List.of(line),
                "total", line.s("line_total"), "status", "draft");
    }

    /** Quantity, cost and the reasoning chain, all from Enterprise Buddy files (no model arithmetic). */
    public static D explain(D rule) {
        D po = rule.b("po_id") ? po(rule.s("po_id")) : rule.b("listing") ? listingPo(rule) : null;
        if (po == null) return D.of("ok", false, "why", List.of("Purchase order " + rule.s("po_id") + " not found — run the Enterprise Buddy pipeline first."));
        D line = po.ds("lines").stream().filter(l -> l.s("material").equalsIgnoreCase(rule.s("material"))).findFirst().orElse(po.ds("lines").get(0));
        String mat = line.s("material");
        List<String> why = new ArrayList<>(), sources = new ArrayList<>(List.of("data/output/purchase_orders.json (" + po.s("order_id") + ")", "data/output/ops_findings.json", "data/sample/materials.csv"));
        D st = stockOf(rule.s("business_id"), mat);
        Topup t = lowStockRule(rule) ? topup(st, line.s("pack_size")) : null;
        if (st != null) {
            why.add(mat + ": " + g(st.f("qty")) + " " + st.s("unit") + " left, your 'low' level is " + g(st.f("threshold")) + " " + st.s("unit")
                    + (st.b("synthetic") ? " (synthetic starting count)" : " (counted " + cut(st.s("counted_at"), 10) + ")") + ".");
            sources.add("data/workspace/ingredient_stock.json");
            if (rule.b("listing") && t != null) why.add("Amount: " + t.why + ".");
        }
        for (D m : Disk.csv(Disk.path("data/sample/materials.csv"))) {
            D s = ops(m.s("product_id"));
            if (!m.s("material_name").equalsIgnoreCase(mat) || s.isEmpty()) continue;
            why.add(s.s("product_name") + ": stock " + Py.str(s.get("stock_on_hand")) + ", reorder point " + s.s("reorder_point") + ", sells ~" + Py.fx(s.f("average_daily_units"), 1) + "/day → "
                    + Py.str(s.get("days_of_stock")) + " days left vs lead time " + s.s("lead_time_days") + " days; plan to make " + Py.str(s.get("replenishment_units")) + " more (" + s.s("replenishment_note") + ").");
            why.add("Recipe: " + m.s("quantity_per_unit") + " " + m.s("unit") + " of " + mat + " per unit (materials.csv).");
        }
        if (!rule.b("listing")) why.add("Total " + mat + " needed: " + line.s("quantity_needed") + " → " + line.s("packs") + " pack(s) of " + line.s("pack_size") + ".");
        else if (t == null) why.add("You order " + line.s("packs") + " pack(s) of " + line.s("pack_size") + " each time (change it in the rule).");
        why.add("Price: MYR " + line.s("unit_price") + " per pack listed by " + po.s("supplier_name") + " (retrieved " + cut(po.s("retrieved_at"), 10) + ") → MYR " + line.s("line_total") + ".");
        if (line.b("needs_review")) why.add("Check before paying: " + String.join(", ", line.strs("review_reasons")) + ".");
        if (po.b("source_url")) sources.add(po.s("source_url"));
        return D.of("ok", true, "po", po, "line", line, "total", po.s("total"), "why", why, "sources", sources);
    }

    public record Answer(boolean yes, String why) {}

    static Answer lowStock(D rule) {
        D st = stockOf(rule.s("business_id"), rule.s("material"));
        if (st != null && st.b("threshold")) {
            return new Answer(st.f("qty") <= st.f("threshold"), rule.s("material") + " " + g(st.f("qty")) + " " + st.s("unit") + " vs low level " + g(st.f("threshold")) + " " + st.s("unit"));
        }
        D s = ops(rule.d("trigger").s("product_id"));
        if (s.isEmpty()) return new Answer(false, "no stock data");
        return new Answer(s.i("stock_on_hand") <= s.i("reorder_point") || s.b("reorder_trigger"), s.s("product_name") + " stock " + Py.str(s.get("stock_on_hand")) + " vs reorder point " + s.s("reorder_point"));
    }

    /** "HH:MM" on the given day; 12:30-style defaults when unreadable. */
    static OffsetDateTime at(OffsetDateTime day, String time, String def) {
        String t = Py.full("([01]?\\d|2[0-3]):[0-5]\\d", time) ? time : def;
        return day.withHour(Integer.parseInt(t.split(":")[0])).withMinute(Integer.parseInt(t.split(":")[1])).withSecond(0).withNano(0);
    }

    public static Answer due(D rule, OffsetDateTime now) {
        D trig = rule.d("trigger");
        OffsetDateTime last = Py.when(rule.get("last_fired")), slot = at(now, trig.s("time"), "09:00");
        switch (trig.s("type")) {
            case "low_stock" -> {
                Answer a = lowStock(rule);
                if (!a.yes) return a;
                D po = rule.b("po_id") ? po(rule.s("po_id")) : null;
                return po != null && po.s("status").equals("paid") ? new Answer(false, a.why + " — already paid, waiting for delivery") : new Answer(true, "stock is low: " + a.why);
            }
            case "schedule" -> {
                String when = trig.s("weekday") + " " + trig.s("time");
                if (!Inbox.DAYS.get(now.getDayOfWeek().getValue() - 1).equals(trig.s("weekday", "Mon")) || now.isBefore(slot)) return new Answer(false, "next run " + when);
                return new Answer(last == null || last.isBefore(slot), "scheduled " + when);
            }
            case "every_days" -> {
                String each = "every " + trig.s("days") + " days";
                return last == null ? new Answer(!now.isBefore(slot), each + " at " + trig.s("time")) : new Answer(!now.isBefore(last.plusDays(trig.i("days", 7))), each);
            }
            default -> {
                return new Answer(false, "unknown trigger");
            }
        }
    }

    public static String waLink(String phone, String text) {
        return "https://wa.me/" + phone.replaceAll("\\D", "") + "?text=" + Py.quote(text);
    }

    private static void outbox(D d, String orderId, D contact, String text, String purpose) {
        String ch = contact.s("channel");
        D m = D.of("id", "M" + Py.hex(6), "order_id", orderId, "at", Py.iso(), "to", contact.s("name"), "channel", ch, "purpose", purpose, "text", text, "status", "ready — tap to send");
        if (ch.equals("whatsapp")) m.put("link", waLink(contact.s("phone"), text));
        else if (ch.equals("telegram")) m.put("link", "https://t.me/share/url?url=&text=" + Py.quote(text));
        d.ll("outbox").add(m);
    }

    private static D fire(D d, D rule, String reason) {
        if (d.ds("orders").stream().anyMatch(o -> o.s("rule_id").equals(rule.s("id")) && o.s("status").equals("awaiting_approval"))) return null;  // one open order per rule
        D ex = explain(rule), l = ex.d("line"), c = rule.d("contact");
        rule.put("last_fired", Py.iso());
        if (!ex.b("ok")) {
            log(d, rule.s("name") + ": could not prepare order — " + ex.strs("why").get(0), "error", "rule_id", rule.s("id"));
            return null;
        }
        String business = Workspace.biz(rule.s("business_id")).s("name", "Campus Crumb");
        String msg = "Hi " + c.s("name").split(" \\(")[0] + ", this is " + business + ". I'd like to order " + l.s("packs") + " x " + l.s("pack_size") + " " + l.s("material") + " (MYR " + l.s("unit_price")
                + " each, total MYR " + l.s("line_total") + ") as listed on your page. Could you confirm stock, delivery date and payment details? Order ref " + ex.d("po").s("order_id") + ". Thank you!";
        D order = D.of("id", "AO-" + Py.fmt(Py.now(), "MMddHHmmss") + Py.hex(2), "rule_id", rule.s("id"), "business_id", rule.s("business_id"), "created_at", Py.iso(), "trigger", reason, "material", l.s("material"),
                "supplier", ex.d("po").s("supplier_name"), "po_id", ex.d("po").s("order_id"), "quantity", l.s("packs") + " x " + l.s("pack_size"), "total_myr", ex.s("total"), "why", ex.l("why"),
                "sources", ex.l("sources"), "status", "awaiting_approval", "supplier_message", msg, "contact", new D(c));
        d.ll("orders").add(order);
        outbox(d, order.s("id"), c, msg, "order request (send now; payment waits for your approval)");
        log(d, "Auto-reorder fired: " + rule.s("name") + " — " + reason + ". Order " + order.s("id") + " MYR " + order.s("total_myr") + " waiting for your payment approval.", "order",
                "rule_id", rule.s("id"), "order_id", order.s("id"));
        return order;
    }

    /** Fires every due rule, or one rule now when forced. */
    public static List<D> check(String forceRule) {
        return edit(d -> {
            List<D> made = new ArrayList<>();
            for (D r : d.ds("rules")) {
                if (forceRule != null ? !r.s("id").equals(forceRule) : !r.b("enabled")) continue;
                Answer a = forceRule != null ? new Answer(true, "run manually by the owner") : due(r, Py.now());
                D o = a.yes ? fire(d, r, a.why) : null;
                if (o != null) made.add(o);
            }
            if (forceRule == null) d.put("last_check", Py.iso());
            return made;
        });
    }

    private static String telegram(String text) {
        String tok = System.getenv("TELEGRAM_BOT_TOKEN"), chat = System.getenv("TELEGRAM_CHAT_ID");
        if (tok == null || chat == null || System.getenv("K_SERVICE") != null) return "not configured (set TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID to send for real)";
        try {
            Web.fetch("https://api.telegram.org/bot" + tok + "/sendMessage", Map.of(), "chat_id=" + Py.quotePlus(chat) + "&text=" + Py.quotePlus(text), 15, 100_000);
            return "sent";
        } catch (java.io.IOException e) {
            return "failed: " + Py.msg(e);
        }
    }

    /** The owner approves (simulated payment) or rejects a waiting supplier order. */
    public static D decide(String orderId, boolean approve) {
        String[] summary = new String[1];
        D order = edit(d -> {
            D o = d.ds("orders").stream().filter(x -> x.s("id").equals(orderId) && x.s("status").equals("awaiting_approval")).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("order not found or already decided"));
            o.set("status", approve ? "paid_simulated" : "rejected", "decided_at", Py.iso());
            if (!approve) {
                log(d, "Owner rejected " + o.s("id") + " (" + o.s("material") + "). Nothing paid.", "reject", "order_id", o.s("id"));
                return o;
            }
            String note = "", what = o.s("quantity") + " " + o.s("material");
            if (!o.s("po_id").startsWith("LST-")) {
                try {
                    Purchasing.markPaid(Disk.path("data/output"), o.s("po_id"));
                } catch (IllegalArgumentException e) {
                    note = " (PO state: " + Py.msg(e) + ")";
                }
            }
            outbox(d, o.s("id"), o.d("contact"), "Payment confirmation (SIMULATED): " + o.s("supplier") + " — " + what + ", MYR " + o.s("total_myr") + ", ref " + o.s("po_id")
                    + ". Please confirm delivery date. Thank you!", "payment confirmation to supplier");
            summary[0] = "Enterprise Buddy: you approved " + o.s("po_id") + " — " + what + " from " + o.s("supplier") + ", MYR " + o.s("total_myr") + " (simulated payment).\nWhy: "
                    + String.join(" ", Py.first(o.strs("why"), 3)) + "\nVerify: " + String.join(", ", Py.last(o.strs("sources"), 2));
            log(d, "Owner approved payment for " + o.s("id") + " — MYR " + o.s("total_myr") + " (simulated)" + note + ". Confirmation prepared.", "paid", "order_id", o.s("id"));
            return o;
        });
        if (approve) {
            String tg = telegram(summary[0]);  // outside the lock: it may take seconds
            edit(d -> d.ll("outbox").add(D.of("id", "M" + Py.hex(6), "order_id", orderId, "at", Py.iso(), "to", "Owner (you)", "channel", "telegram", "purpose", "owner payment summary", "text", summary[0],
                    "status", "telegram " + tg)));
        }
        return order;
    }

    /** Turns on auto-reorder for an ingredient: its drafted purchase order if there is one, else the chosen listing. */
    public static D createRule(String bid, String material, D listing, String productId) {
        return edit(d -> {
            for (D r : d.ds("rules")) if (r.s("business_id").equals(bid) && r.s("material").equalsIgnoreCase(material)) return r.set("enabled", true);
            D po = !bid.equals(Workspace.SAMPLE) ? null : purchaseOrders().stream().filter(p -> p.ds("lines").stream().anyMatch(l -> l.s("material").equalsIgnoreCase(material))).findFirst().orElse(null);
            if (po != null && listing.b("source_url") && !po.s("source_url").equals(listing.s("source_url"))) po = null;  // the owner chose a different supplier
            D rule = D.of("id", "R" + Py.hex(5), "business_id", bid, "name", material + " — auto-reorder", "material", material,
                    "trigger", productId.isEmpty() ? D.of("type", "schedule", "weekday", "Mon", "time", "09:00") : D.of("type", "low_stock", "product_id", productId),
                    "contact", D.of("channel", "whatsapp", "name", (po != null ? po.s("supplier_name") : listing.s("supplier", "Supplier")) + " (demo contact)", "phone", "60110000009"),
                    "enabled", true, "last_fired", null);
            if (po != null) rule.put("po_id", po.s("order_id"));
            else if (listing.b("unit_price")) {
                D l = new D();
                for (String k : List.of("supplier", "source_url", "unit_price", "pack", "retrieved_at")) l.put(k, listing.get(k));
                rule.put("listing", l.set("packs", 1));
            } else throw new IllegalArgumentException("No supplier with a listed price for this ingredient yet — ask for a quote first.");
            d.ll("rules").add(rule);
            log(d, "Auto-reorder turned on for " + material, "info", "rule_id", rule.s("id"));
            return rule;
        });
    }

    public static D updateRule(String id, D patch) {
        return edit(d -> {
            D r = d.ds("rules").stream().filter(x -> x.s("id").equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown rule"));
            if (patch.containsKey("enabled")) r.put("enabled", patch.b("enabled"));
            for (String k : List.of("channel", "name", "phone")) if (patch.d("contact").containsKey(k)) r.dd("contact").put(k, cut(patch.d("contact").s(k), 80));
            if (patch.b("packs") && r.b("listing")) r.d("listing").put("packs", Math.max(1, Math.min(Py.intg(patch.get("packs")), 999)));
            if (List.of("low_stock", "schedule", "every_days").contains(patch.d("trigger").s("type"))) {
                D t = new D(patch.d("trigger"));
                t.keySet().retainAll(List.of("type", "product_id", "weekday", "time", "days"));
                r.put("trigger", t);
            }
            log(d, "Rule " + r.s("name") + " updated", "info", "rule_id", id);
            return r;
        });
    }

    // ------------------------------------------------------------ auto-posting schedule
    private static D autopostConfig(D d, String bid) {
        D cfg = D.of("enabled", true, "every_days", 2, "time", "12:30", "focus", "rotate", "platforms", List.of("Instagram"), "last_at", null, "count", 0);
        cfg.putAll(d.d("autopost").d(bid));
        return cfg;
    }

    public static D autopost(String bid) {
        D d = load(), cfg = autopostConfig(d, bid);
        OffsetDateTime now = Py.now(), last = Py.when(cfg.get("last_at")), next = null;
        for (D s : d.d("autopost_plan").ds(bid)) {
            OffsetDateTime t = Py.when(s.get("at"));
            if (s.s("status").equals("planned") && t != null && !t.isBefore(now.withSecond(0).withNano(0)) && (next == null || t.isBefore(next))) next = t;
        }
        if (next == null) {
            next = at(last == null ? now : last.plusDays(Math.max(1, cfg.i("every_days"))), cfg.s("time"), "12:30");
            if (last == null && next.isBefore(now)) next = next.plusDays(1);
        }
        return cfg.set("next_at", cfg.b("enabled") ? Py.iso(next) : null);
    }

    public static D setAutopost(String bid, D patch) {
        edit(d -> {
            D cfg = autopostConfig(d, bid);
            if (patch.containsKey("enabled")) cfg.put("enabled", patch.b("enabled"));
            if (patch.b("every_days")) cfg.put("every_days", Math.max(1, Math.min(14, Py.intg(patch.get("every_days")))));
            if (Py.full("([01]?\\d|2[0-3]):[0-5]\\d.*", patch.s("time"))) cfg.put("time", cut(patch.s("time"), 5));
            if (List.of("rotate", "best_seller", "slow_seller").contains(patch.s("focus"))) cfg.put("focus", patch.s("focus"));
            if (patch.get("platforms") instanceof List) cfg.put("platforms", platforms(patch.l("platforms")));
            for (String k : List.of("last_at", "count", "last_post_id", "last_error")) if (patch.containsKey(k)) cfg.put(k, patch.get(k));
            d.dd("autopost").put(bid, cfg);
            log(d, "Auto-post " + (cfg.b("enabled") ? "on" : "off") + " for " + bid + ": every " + cfg.s("every_days") + " day(s) at " + cfg.s("time"), "post");
            return null;
        });
        return autopost(bid);
    }

    /** Only known platforms; Instagram when none is left. */
    public static List<String> platforms(List<?> in) {
        List<String> out = in.stream().map(Py::s).filter(PLATFORMS::contains).toList();
        return out.isEmpty() ? List.of("Instagram") : out;
    }

    // ------------------------------------------------------------ social posting
    /** A file the owner uploaded. */
    public static D upload(String name, byte[] data, String context, String bid) {
        if (!List.of(".jpg", ".jpeg", ".png", ".webp", ".gif", ".mp4", ".mov", ".webm").contains(ext(name))) throw new IllegalArgumentException("Upload a photo (jpg/png/webp) or a short video (mp4/mov/webm).");
        return saveMedia(name, data, context, bid);
    }

    private static String ext(String name) {
        return name.contains(".") ? name.substring(name.lastIndexOf('.')).toLowerCase(Locale.ROOT) : "";
    }

    static D saveMedia(String name, byte[] data, String context, String bid) {
        String ext = ext(name);
        String id = "MD" + Py.hex(8);
        Path path = Disk.path("data/output/media/" + id + ext);
        Disk.writeBytes(path, data);
        D rec = D.of("id", id, "file", Disk.rel(path), "name", cut(name, 120), "kind", List.of(".mp4", ".mov", ".webm").contains(ext) ? "video" : "image", "context", cut(context, 1000),
                "business_id", bid, "uploaded_at", Py.iso());
        edit(d -> d.ll("media").add(rec));
        return rec;
    }

    /** Publishes now (SIMULATED), or schedules when scheduled_for is set. */
    public static D addPost(D in) {
        return edit(d -> {
            D post = D.of("id", "SP" + Py.hex(6), "created_at", Py.iso());
            post.putAll(in);
            String on = String.join(", ", post.strs("platforms"));
            if (post.b("scheduled_for")) {
                if (Py.when(post.get("scheduled_for")) == null) throw new IllegalArgumentException("That schedule time is not valid.");
                post.put("status", "scheduled");
                log(d, "Scheduled post for " + post.s("scheduled_for") + " on " + on, "post", "post_id", post.s("id"));
            } else {
                post.set("status", "posted_simulated", "posted_at", Py.iso());
                log(d, "Posted (simulated) to " + on + ": " + cut(post.s("caption"), 60) + "…", "post", "post_id", post.s("id"));
            }
            d.ll("posts").add(post);
            return post;
        });
    }

    public static D publishNow(String id) {
        return edit(d -> {
            D p = d.ds("posts").stream().filter(x -> x.s("id").equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown post"));
            if (p.s("status").equals("scheduled")) {
                p.set("status", "posted_simulated", "posted_at", Py.iso());
                log(d, "Posted now (ignoring schedule) to " + String.join(", ", p.strs("platforms")), "post", "post_id", id);
            }
            return p;
        });
    }

    public static void publishDue() {
        synchronized (Store.LOCK) {
            D d = load();
            boolean changed = false;
            for (D p : d.ds("posts")) {
                OffsetDateTime t = p.s("status").equals("scheduled") ? Py.when(p.get("scheduled_for")) : null;
                if (t == null || t.isAfter(Py.now())) continue;
                p.set("status", "posted_simulated", "posted_at", Py.iso());
                log(d, "Scheduled post published (simulated) to " + String.join(", ", p.strs("platforms")), "post", "post_id", p.s("id"));
                changed = true;
            }
            if (changed) save(d);
        }
    }
}
