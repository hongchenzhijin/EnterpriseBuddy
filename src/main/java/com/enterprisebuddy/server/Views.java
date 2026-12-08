package com.enterprisebuddy.server;

import com.enterprisebuddy.agent.Assistant;
import com.enterprisebuddy.agent.Run;
import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.console.AppData;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Dashboard;
import com.enterprisebuddy.console.Inbox;
import com.enterprisebuddy.console.ReorderRule;
import com.enterprisebuddy.console.Settings;
import com.enterprisebuddy.console.Social;
import com.enterprisebuddy.console.Store;
import com.enterprisebuddy.console.Tasks;
import com.enterprisebuddy.console.Workspace;
import com.enterprisebuddy.shopee.ShopAgent;
import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.toolkit.Places;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Env;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.cut;
import static com.enterprisebuddy.util.Py.f2;

/** What the pages show: data combined from several parts of the app. */
final class Views {
    private Views() {}

    static final String ALL = Workspace.ALL, SAMPLE = Workspace.SAMPLE, SHOPEE = "urbannest-lifestyle";

    private static boolean owned(D x, String bid) {
        return bid.equals(ALL) || x.s("business_id", SAMPLE).equals(bid);
    }

    static D pick(D d, String... keys) {
        D out = new D();
        for (String k : keys) out.put(k, d.get(k));
        return out;
    }

    private static Path output(String name) {
        return Disk.path("data/output/" + name);
    }

    static List<D> rows(Path p) {
        return Disk.exists(p) && Json.parse(Disk.text(p)) instanceof List<?> l ? D.of("x", l).ds("x") : new ArrayList<>();
    }

    private static List<Run> runs(String bid) {
        return Runs.all().stream().filter(r -> bid.equals(ALL) || r.s("business_id").equals(bid)).toList();
    }

    // ------------------------------------------------------------ businesses, roadmap, activity
    static D overview(D b) {
        String bid = b.s("id");
        List<D> convs = Workspace.conversations(bid);
        long waiting = runs(bid).stream().filter(r -> r.state().equals("planned")).flatMap(r -> r.plan().ds("plan_items").stream()).filter(i -> i.b("requires_approval")).count();
        D out = b.with("conversations", convs.size(), "last_activity", convs.isEmpty() ? b.get("created_at") : convs.get(0).get("updated_at"), "awaiting_approval", waiting, "collected_count", b.l("collected").size());
        if (b.b("uses_sample_data")) {
            D m = Disk.jsonOr(output("business_snapshot.json")).d("metrics");
            if (!m.isEmpty()) out.put("metrics", D.of("revenue", m.get("net_revenue"), "margin_pct", m.get("gross_margin_pct"), "units", m.get("units_sold")));
            Runs.Budget g = Runs.budget();
            out.put("budget", D.of("budget", f2(g.budget()), "paid", f2(g.paid()), "remaining", f2(g.budget() - g.paid())));
        }
        return out;
    }

    static D collected(String bid) {
        D b = bid.equals(ALL) ? D.of("collected", new ArrayList<>(new TreeSet<>(Workspace.businesses().stream().flatMap(x -> x.strs("collected").stream()).toList())), "area", "") : Workspace.business(bid);
        if (b == null) return D.of("error", "unknown business");
        List<D> places = new ArrayList<>(), scraped = new ArrayList<>();
        for (String rel : b.strs("collected")) {
            D d = Disk.jsonOr(Disk.path(rel));
            if (d.isEmpty()) continue;
            if (rel.startsWith("data/output/places/")) places.add(D.of("path", rel, "query", d.get("query"), "kind", d.get("kind"), "radius_m", d.get("radius_m"), "count", d.get("count")));
            if (rel.startsWith("data/output/scraped/")) scraped.add(d);
        }
        return D.of("business_id", bid, "area", b.s("area"), "places", places, "scraped", scraped, "choices", rows(output("supplier_order_choices.json")).stream().filter(c -> owned(c, bid)).toList(),
                "has_listings", b.b("uses_sample_data") || bid.equals(ALL));
    }

    /** The roadmap, with steps ticked automatically when the app can see they happened. */
    static D roadmap(String bid) {
        D rm = Workspace.roadmap(bid), b = Workspace.biz(bid), a = Automations.load(), col = collected(bid), manual = b.d("roadmap_status");
        boolean sample = b.b("uses_sample_data");
        D auto = D.of("competitors", col.ds("places").stream().anyMatch(p -> p.s("kind").equals("competitors")), "suppliers", col.b("scraped") || col.b("choices") || sample,
                "firstorder", a.ds("orders").stream().anyMatch(o -> o.s("status").equals("paid_simulated") && o.s("business_id").equals(bid)) || sample && Runs.budget().paid() > 0,
                "launch", a.ds("posts").stream().anyMatch(p -> p.s("status").equals("posted_simulated") && p.s("business_id").equals(bid)),
                "autopilot", a.ds("rules").stream().anyMatch(r -> r.b("enabled") && r.s("business_id").equals(bid)),
                "today", runs(bid).stream().anyMatch(r -> r.s("request").toLowerCase(Locale.ROOT).contains("attention")));
        for (D s : rm.ds("steps")) if (!manual.containsKey(s.s("id")) && auto.b(s.s("id"))) s.set("status", "done", "auto", true);
        return rm.set("done", rm.ds("steps").stream().filter(s -> s.s("status").equals("done")).count());
    }

    static List<D> activity(String bid) {
        List<D> out = new ArrayList<>();
        for (Run r : runs(bid)) {
            for (D e : r.events()) {
                if (e.s("kind").equals("done")) continue;
                out.add(D.of("t", e.s("t"), "kind", e.s("kind"), "department", e.s("department"), "text", cut(e.s("text"), 4000), "evidence", e.l("evidence"), "run_id", r.id(), "conversation_id", r.get("conversation_id"),
                        "request", cut(r.s("request"), 80)));
            }
        }
        out.sort(Comparator.comparing((D x) -> x.s("t")).reversed());
        return Py.first(out, 800);
    }

    /** Searches chat titles, the owner's messages, Enterprise Buddy's answers and plan steps. */
    static List<D> search(String query, String bid) {
        String q = query.trim().toLowerCase(Locale.ROOT);
        List<D> hits = new ArrayList<>();
        if (q.length() < 2) return hits;
        for (D c : Workspace.conversations(bid.equals(ALL) ? null : bid)) {
            D best = c.s("title").toLowerCase(Locale.ROOT).contains(q) ? D.of("where", "title", "text", c.s("title"), "run_id", null) : null;
            D conv = best == null ? Workspace.conversation(c.s("id")) : null;
            for (D t : conv == null ? List.<D>of() : conv.ds("turns")) {
                Run r = Runs.get(t.s("run_id"));
                List<String[]> fields = new ArrayList<>(List.of(new String[]{"you asked", t.s("request")}, new String[]{"Enterprise Buddy", r == null ? "" : r.s("answer")}));
                if (r != null) r.plan().ds("plan_items").forEach(i -> fields.add(new String[]{"plan step", i.s("item_id") + " " + i.s("title") + ": " + i.s("details")}));
                for (String[] f : fields) {
                    int k = f[1].toLowerCase(Locale.ROOT).indexOf(q), a = Math.max(0, k - 50);
                    if (k < 0) continue;
                    best = D.of("where", f[0], "text", (a > 0 ? "…" : "") + f[1].substring(a, Math.min(f[1].length(), k + q.length() + 80)).replace("\n", " ") + "…", "run_id", t.s("run_id"));
                    break;
                }
                if (best != null) break;
            }
            if (best == null) continue;
            D hit = pick(c, "business_id", "title", "updated_at").set("conversation_id", c.s("id"));
            best.forEach(hit::put);
            hits.add(hit);
        }
        return Py.first(hits, 30);
    }

    // ------------------------------------------------------------ notifications
    private static String sig(Object x) {
        return Py.hash("MD5", Json.sorted(x).getBytes(StandardCharsets.UTF_8)).substring(0, 12);
    }

    private static List<Object> ids(List<D> rows, String field) {
        return new ArrayList<>(rows.stream().map(r -> List.of(r.s("id"), r.s(field))).toList());
    }

    /** A cheap fingerprint per menu page: n = things waiting for the owner, sig changes whenever the page's content changes. */
    static D pulse(String bid) {
        List<Run> runs = runs(bid);
        Map<String, Run> latest = new HashMap<>();
        for (Run r : runs) latest.merge(r.s("conversation_id"), r, (x, y) -> y.s("created_at").compareTo(x.s("created_at")) >= 0 ? y : x);
        // plans waiting for review, and questions that are still the last turn of their chat
        long waiting = runs.stream().filter(r -> r.state().equals("planned") && (r.plan().b("plan_items") || r.plan().b("questions") && latest.get(r.s("conversation_id")) == r)).count();
        D box = Inbox.threads(bid), av = automations(bid);
        String lastEvent = runs.stream().filter(r -> !r.events().isEmpty()).map(r -> r.events().get(r.events().size() - 1).s("t")).max(Comparator.naturalOrder()).orElse("");
        D out = D.of("chat", D.of("sig", sig(runs.stream().sorted(Comparator.comparing(Run::id)).map(r -> List.of(r.id(), r.state())).toList()), "n", waiting),
                "requests", D.of("sig", sig(ids(box.ds("threads"), "updated_at")), "n", box.get("unread")),
                "automations", D.of("sig", sig(List.of(Py.first(av.ds("log"), 1), ids(av.ds("orders"), "status"), ids(av.ds("posts"), "status"))), "n", av.ds("orders").stream().filter(o -> o.s("status").equals("awaiting_approval")).count()),
                "activity", D.of("sig", sig(lastEvent)));
        if (!bid.equals(ALL)) {
            D d = Tasks.daily(bid);
            out.put("daily", D.of("sig", sig(List.of(d.s("date"), d.s("status"), d.s("generated_at"))), "n", d.s("date").equals(Py.today()) ? d.ds("items").stream().filter(t -> !t.b("done")).count() : 0));
            out.put("roadmap", D.of("sig", sig(List.of(ids(roadmap(bid).ds("steps"), "status"), ids(Workspace.todos(bid), "done"), ids(Workspace.checkpoints(bid), "id"), ids(av.ds("rules"), "enabled")))));
        }
        if (bid.equals(SHOPEE)) {
            List<D> pend = ShopAgent.proposals("pending", null);
            D last = Sim.get("SELECT MAX(id) m FROM events");
            out.put("shopee", D.of("sig", sig(List.of(ids(pend, "id"), last == null ? "" : last.s("m"))), "n", pend.size()));
        }
        return out;
    }

    /** Urgent things to do now: serious dashboard problems and high-priority items on the AI's daily list. */
    static List<D> alerts(String bid) {
        List<D> out = new ArrayList<>(), probs;
        try {
            probs = bid.equals(ALL) ? Dashboard.all().ds("top_problems") : Dashboard.business(bid).ds("problems");
        } catch (RuntimeException e) {
            probs = List.of();
        }
        for (D p : probs) {
            if (!p.s("level").equals("critical") && !(p.s("level").equals("warning") && p.s("title").contains("waiting"))) continue;
            String owner = p.s("business_id", bid);
            out.add(pick(p, "level", "title", "action", "ask", "tab", "drawer").set("id", "p:" + owner + ":" + cut(p.s("title"), 60), "detail", p.s("detail"), "business_id", owner, "business", p.s("business", Workspace.biz(bid).s("name")),
                    "by", "Enterprise Buddy checks"));
        }
        int n = 0;
        for (D b : bid.equals(ALL) ? Workspace.businesses() : List.of(Workspace.biz(bid).with("id", bid))) {
            D d = Tasks.daily(b.s("id"));
            for (D it : d.s("date").equals(Py.today()) ? d.ds("items") : List.<D>of()) {
                if (!it.s("priority").equals("high") || it.b("done") || n++ >= 3) continue;
                out.add(D.of("id", "d:" + b.s("id") + ":" + it.s("id"), "level", "warning", "title", it.s("title"), "detail", it.s("why", it.s("detail")), "action", "Open Today", "tab", "daily", "business_id", b.s("id"), "business", b.s("name"),
                        "by", "Enterprise Buddy AI (today's list)"));
            }
        }
        out.sort(Comparator.comparingInt(a -> a.s("level").equals("critical") ? 0 : 1));
        return Py.first(out, 8);
    }

    // ------------------------------------------------------------ automations and ingredients
    private static List<D> newestFirst(List<D> rows) {
        List<D> out = new ArrayList<>(rows);
        Collections.reverse(out);
        return out;
    }

    static D automations(String bid) {
        D a = Automations.load();
        List<D> rules = new ArrayList<>(), orders = newestFirst(a.ds("orders").stream().filter(o -> owned(o, bid)).toList());
        for (D r : a.ds("rules")) {
            if (!bid.equals(ALL) && !r.s("business_id").equals(bid)) continue;
            D ex = Automations.explain(r), line = ex.d("line");
            ReorderRule.Answer due = ReorderRule.of(r).due(Py.now());
            rules.add(r.with("preview", D.of("total_myr", ex.get("total"), "why", ex.l("why"), "quantity", line.get("packs"), "pack", line.get("pack_size")), "status_text", due.why(), "would_fire", due.yes()));
        }
        Set<String> mine = orders.stream().map(o -> o.s("id")).collect(Collectors.toSet());
        Map<String, D> owner = new HashMap<>();  // a log line belongs to the business of the rule, order or post it mentions
        for (String k : List.of("rules", "orders", "posts")) a.ds(k).forEach(x -> owner.put(x.s("id"), x));
        List<D> log = a.ds("log").stream().filter(l -> owned(owner.getOrDefault(l.s("rule_id", l.s("order_id", l.s("post_id"))), new D()), bid)).toList();
        return D.of("rules", rules, "orders", orders, "outbox", newestFirst(a.ds("outbox").stream().filter(m -> mine.contains(m.s("order_id"))).toList()), "posts", newestFirst(a.ds("posts").stream().filter(x -> owned(x, bid)).toList()),
                "media", newestFirst(a.ds("media").stream().filter(x -> owned(x, bid)).toList()), "log", Py.first(newestFirst(log), 300), "last_check", a.get("last_check"),
                "telegram_configured", !Env.get("TELEGRAM_BOT_TOKEN").isEmpty() && !Env.get("TELEGRAM_CHAT_ID").isEmpty());
    }

    private static List<D> listings() {
        return Disk.jsonOr(output("supplier_listings.json")).ds("listings");
    }

    static List<D> ingredients(String bid) {
        List<D> out = new ArrayList<>();
        if (bid.equals(ALL)) {
            for (D b : Workspace.businesses()) ingredients(b.s("id")).forEach(i -> out.add(i.with("business_id", b.s("id"), "business", b.s("name"))));
            return out;
        }
        Map<String, List<String>> mats = new LinkedHashMap<>();
        if (Workspace.biz(bid).b("uses_sample_data")) Disk.csv(Disk.path("data/sample/materials.csv")).forEach(r -> mats.computeIfAbsent(r.s("material_name"), k -> new ArrayList<>()).add(r.s("product_id")));
        Automations.stock(bid).keySet().forEach(m -> mats.computeIfAbsent(m, k -> new ArrayList<>()));
        List<D> all = listings(), rules = Automations.load().ds("rules").stream().filter(r -> r.s("business_id").equals(bid)).toList();
        mats.forEach((m, pids) -> {
            List<D> opts = all.stream().filter(l -> l.s("material").equals(m)).sorted(Comparator.comparing((D l) -> !l.s("recommended").equals("yes")).thenComparing(l -> -l.f("score", -1))).toList();
            D rule = rules.stream().filter(r -> r.s("material").equalsIgnoreCase(m)).findFirst().orElse(null), r = rule == null ? new D() : rule, st = Automations.stockOf(bid, m);
            if (st == null) st = new D();
            D po = r.b("po_id") ? Automations.po(r.s("po_id")) : null;
            String url = st.s("supplier_url", r.d("listing").s("source_url", po == null ? "" : po.s("source_url")));
            D chosen = opts.stream().filter(o -> o.s("source_url").equals(url)).findFirst().orElse(opts.isEmpty() ? null : opts.get(0));
            double min = st.f("threshold");
            out.add(D.of("material", m, "products", pids, "options", opts, "rule", rule, "stock", st, "low", !st.isEmpty() && st.f("qty") <= (min == 0 ? -1 : min), "chosen_url", chosen == null ? null : chosen.s("source_url"),
                    "phone", st.s("phone", r.d("contact").s("phone"))));
        });
        return out;
    }

    private static D ingredient(String bid, String material) {
        return ingredients(bid).stream().filter(i -> i.s("material").equals(material)).findFirst().orElse(null);
    }

    /** The price to order at: the current listed price unless it is unconfirmed, then the researched one. */
    private static Object price(D o) {
        return !o.s("price_method").contains("unconfirmed") && o.b("listed_price_now") ? o.get("listed_price_now") : o.get("saved_price");
    }

    static D setIngredient(String bid, D body) {
        String mat = body.s("material"), url = body.s("supplier_url");
        D ing = ingredient(bid, mat);
        if (ing == null) throw new IllegalArgumentException("unknown ingredient");
        D patch = new D();
        for (String k : List.of("qty", "threshold", "supplier_url", "phone")) if (body.get(k) != null) patch.put(k, body.get(k));
        D st = Automations.setStock(bid, mat, patch);
        Automations.edit(d -> {
            D rule = d.ds("rules").stream().filter(r -> r.s("business_id").equals(bid) && r.s("material").equalsIgnoreCase(mat)).findFirst().orElse(null);
            if (rule == null) return null;
            if (body.get("phone") != null) rule.dd("contact").put("phone", cut(body.s("phone"), 40));
            D opt = url.isEmpty() ? null : ing.ds("options").stream().filter(o -> o.s("source_url").equals(url)).findFirst().orElse(null), po = rule.b("po_id") ? Automations.po(rule.s("po_id")) : null;
            if (opt != null && !(po != null && po.s("source_url").equals(url))) {
                if (Py.truthy(price(opt))) {
                    rule.remove("po_id");
                    rule.put("listing", D.of("supplier", opt.s("supplier"), "source_url", url, "pack", opt.s("price_unit", "pack"), "unit_price", price(opt), "retrieved_at", opt.s("retrieved_at"), "packs", 1));
                }
                rule.dd("contact").put("name", opt.s("supplier"));
            }
            Automations.log(d, "Ingredient settings changed: " + mat, "info", "rule_id", rule.s("id"));
            return null;
        });
        return st;
    }

    /** Switches on auto-reorder for one ingredient, using the supplier the owner chose (or the first one with a price). */
    static D createRule(String bid, String material) {
        D ing = ingredient(bid, material);
        if (ing == null) throw new IllegalArgumentException("unknown ingredient");
        List<D> priced = ing.ds("options").stream().filter(o -> Py.truthy(price(o))).toList();
        D best = priced.stream().filter(o -> o.s("source_url").equals(ing.s("chosen_url"))).findFirst().orElse(priced.isEmpty() ? null : priced.get(0));
        D rule = Automations.createRule(bid, material, best == null ? null : D.of("supplier", best.s("supplier"), "source_url", best.s("source_url"), "pack", best.s("price_unit", "pack"), "unit_price", price(best),
                "retrieved_at", best.s("retrieved_at")), ing.l("products").isEmpty() ? null : ing.strs("products").get(0));
        D st = ing.d("stock");
        if (!st.b("phone")) return rule;  // else the owner already typed the supplier's number on the ingredient row
        return Automations.updateRule(rule.s("id"), D.of("contact", D.of("phone", st.s("phone"), "name", Py.sub("\\s*\\((listed on [^)]*|demo contact)\\)", "", rule.d("contact").s("name")))));
    }

    /** Sends a prepared supplier message into the demo WhatsApp instead of real WhatsApp. */
    static D sendToDemoWhatsapp(String msgId) {
        D a = Automations.load();
        D m = a.ds("outbox").stream().filter(x -> x.s("id").equals(msgId)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown message"));
        D o = a.ds("orders").stream().filter(x -> x.s("id").equals(m.s("order_id"))).findFirst().orElse(new D());
        String bid = o.s("business_id", SAMPLE), name = o.s("supplier", m.s("to", "Supplier")), digits = Py.sub("\\D", "", o.d("contact").s("phone"));
        String handle = digits.isEmpty() ? "supplier-" + cut(Py.sub("[^\\p{L}\\p{N}_]+", "-", name.toLowerCase(Locale.ROOT)), 40) : digits;
        D th = Inbox.outreach("whatsapp", D.of("handle", handle, "name", name), m.s("text"), bid, "enterprise_buddy");
        String tid = th.s("id");
        Inbox.edit(d -> {
            d.ds("threads").stream().filter(t -> t.s("id").equals(tid)).forEach(t -> {
                t.dd("contact").put("kind", "supplier");
                t.put("unread", 0);
            });
            return null;
        });
        Automations.edit(d -> {
            d.ds("outbox").stream().filter(x -> x.s("id").equals(msgId)).forEach(x -> x.set("status", "sent via demo WhatsApp", "sent_at", Py.iso(), "thread_id", tid));
            Automations.log(d, "Sent to " + m.s("to") + " on demo WhatsApp: " + m.s("purpose"), "order", "order_id", m.get("order_id"));
            return null;
        });
        Runs.audit("action", "supplier_message_sent", "outbox", msgId, "thread", tid, "channel", "demo whatsapp");
        return D.of("thread_id", tid, "url", "/whatsapp/?business_id=" + bid + "&chat=" + tid);
    }

    // ------------------------------------------------------------ demo apps
    static D whatsappChats(String bid) {
        List<D> orders = Inbox.orders(bid, null), out = new ArrayList<>();
        Inbox.load().ds("threads").stream().filter(t -> t.s("channel").equals("whatsapp") && t.s("business_id").equals(bid)).sorted(Comparator.comparing((D t) -> t.s("updated_at")).reversed()).forEach(t ->
                out.add(D.of("id", t.s("id"), "name", t.d("contact").s("name"), "phone", t.d("contact").s("handle"), "kind", t.d("contact").s("kind", "customer"), "auto_reply", t.b("auto_reply") && !t.b("owner_needed"), "unread", t.i("unread"),
                        "auto_state", Assistant.autoState(t.s("id")),
                        "messages", t.ds("messages").stream().map(m -> D.of("id", m.get("id"), "from", m.s("from").equals("them") ? "c" : "a", "by", m.s("by"), "text", m.s("text"), "ts", m.get("at"))).toList(),
                        "orders", orders.stream().filter(o -> o.s("thread_id").equals(t.s("id"))).map(o -> pick(o, "id", "total", "status", "items", "fulfilment", "when")).toList())));
        D b = Workspace.biz(bid);
        return D.of("business", D.of("id", bid, "name", b.get("name"), "area", b.get("area")), "chats", out, "connected", Settings.connected(bid, "whatsapp"), "menu", Settings.shopMenu(bid));
    }

    private static String avatar(D b) {
        return "data:image/svg+xml;utf8," + Py.quote("<svg xmlns='http://www.w3.org/2000/svg' width='128' height='128'><rect width='128' height='128' fill='#f5d76e'/><text x='64' y='84' font-size='64' text-anchor='middle'>"
                + Py.esc(b.s("emoji", "🏪")) + "</text></svg>");
    }

    private static String ago(Object ts) {
        OffsetDateTime t = Py.when(ts);
        if (t == null) return "RECENTLY";
        long m = Duration.between(t, Py.now()).toMinutes(), n = m < 60 ? m : m < 1440 ? m / 60 : m / 1440;
        return m < 1 ? "JUST NOW" : n + (m < 60 ? " MINUTE" : m < 1440 ? " HOUR" : " DAY") + (n > 1 ? "S" : "") + " AGO";
    }

    static D instagram(String bid) {
        D a = Automations.load(), known = Workspace.business(bid), b = known == null ? Workspace.biz(SAMPLE) : known;
        String name = cut(Py.sub("[^a-z0-9]+", "", b.s("name").toLowerCase(Locale.ROOT)), 24) + ".my", face = avatar(b);
        Map<String, D> media = new HashMap<>();
        a.ds("media").forEach(m -> media.put(m.s("id"), m));
        List<D> posts = new ArrayList<>();
        a.ds("posts").stream().filter(x -> x.s("status").equals("posted_simulated") && x.strs("platforms").contains("Instagram") && x.s("business_id", SAMPLE).equals(b.s("id")))
                .sorted(Comparator.comparing((D x) -> x.s("posted_at")).reversed()).forEach(x -> {
                    String file = x.strs("media_ids").stream().filter(media::containsKey).map(i -> "/files/" + media.get(i).s("file")).findFirst().orElse(face), tags = String.join(" ", x.strs("hashtags"));
                    posts.add(D.of("id", x.s("id"), "author", name, "avatar", face, "image", file, "caption", x.s("caption").trim() + (tags.isEmpty() ? "" : "\n\n" + tags), "likes", 0, "isLiked", false, "isSaved", false,
                            "timeAgo", ago(x.get("posted_at")), "commentsCount", 0));
                });
        D next = Social.plan(b.s("id")).stream().filter(s -> s.s("status").equals("planned")).findFirst().orElse(null);
        return D.of("seller", D.of("username", name, "name", b.s("name"), "avatar", face, "bio", b.s("type") + "\n📍 " + b.s("area") + "\n📩 DM to order", "postsCount", posts.size(), "followersCount", "1.2K", "followingCount", 180,
                "verified", false), "posts", posts, "autopost_on", Automations.autopost(b.s("id")).b("enabled"), "next_post", next == null ? null : pick(next, "at", "topic"));
    }

    static List<D> linkedinPosts(String bid) {
        List<D> people = Inbox.load().ds("candidates");
        return Inbox.recruiting(bid).ds("jobs").stream().filter(j -> j.b("active")).map(j -> {
            String days = String.join(", ", j.strs("days")), pay = j.s("pay_min") + "–" + j.s("pay_max");
            String text = "We're hiring at " + Workspace.biz(j.s("business_id")).s("name", "our shop") + "! 🙌\n\nLooking for a " + j.s("title") + " near " + j.s("area") + ".\n\n🔹 Days: " + Py.or(days, "flexible") + "\n🔹 Pay: MYR " + pay
                    + " / hour\n🔹 Skills: " + String.join(", ", j.strs("skills")) + "\n🔹 Food handler course + typhoid jab supported before your first shift\n\nStudents welcome — shifts fit around classes. Hit Easy Apply 👇\n\n"
                    + "#Hiring #PartTimeJob #StudentJobs #KualaLumpurJobs";
            OffsetDateTime made = Py.when(j.get("created_at"));
            return D.of("id", "bf_" + j.s("id"), "createdAt", made == null ? 0 : made.toInstant().toEpochMilli(), "body", text, "media", null,
                    "job", D.of("title", j.s("title"), "department", "Operations", "location", j.s("area"), "workplace", "On-site", "employmentType", "Part-time", "salary", "RM " + j.s("pay_min") + " – " + j.s("pay_max") + " / hour",
                            "experience", "Entry · students welcome", "enterprise_buddy_job_id", j.s("id")),
                    "keywords", Py.first(j.strs("skills"), 6), "reactions", D.of("like", 12, "celebrate", 3, "love", 1, "insightful", 0), "myReaction", null, "comments", new ArrayList<>(), "reposts", 0, "reposted", false,
                    "applicants", people.stream().filter(c -> c.s("applied_job").equals(j.s("id"))).count(), "byAgent", true, "fromEnterpriseBuddy", true);
        }).toList();
    }

    /** The business's LinkedIn company page: defaults from its profile, overridden by what the owner edited. */
    static D linkedin(String bid) {
        D known = Workspace.business(bid), b = known == null ? Workspace.biz(SAMPLE) : known;
        String type = b.s("type"), name = b.s("name", "the shop");
        boolean food = Py.search("(?i)food|chicken|ayam|kuih|snack|cake|cookie|drink|tea|coffee|nasi|bakery|cafe|café", type);
        List<String> parts = java.util.Arrays.stream(type.split(",|\\band\\b|[—–-]")).map(String::trim).filter(x -> !x.isEmpty()).limit(4).toList();
        D company = D.of("name", b.s("name", "My business"), "tagline", type, "industry", food ? "Food & Beverages" : "Retail", "location", b.s("area"), "hq", b.s("area"), "followers", 120, "size", "1-10 employees", "onLinkedIn", 1,
                "website", "", "founded", (int) Py.num(cut(b.s("created_at", "2026"), 4), 2026), "overview", b.s("description", type) + "\n\nRecruiting and messages on this page are managed by Enterprise Buddy.",
                "specialties", parts.isEmpty() ? List.of("Small business") : parts, "industryTags", food ? List.of("Food & Beverages", "Retail") : List.of("Retail", "E-commerce"));
        Settings.linkedinProfile(b.s("id", bid)).forEach(company::put);
        return D.of("business_id", b.get("id"), "company", company, "editable", List.of("tagline", "industry", "location", "hq", "website", "size", "founded", "overview", "specialties", "industryTags", "followers"),
                "accounts", Workspace.businesses().stream().map(x -> D.of("id", x.s("id"), "name", x.s("name"), "type", x.s("type"))).toList(), "viewer", D.of("name", "Owner of " + name, "headline", "Founder at " + name));
    }

    // ------------------------------------------------------------ map
    private static D geo(String query) {
        try {
            return query.isBlank() ? null : Places.geocode(query, "my");
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Where the few suppliers that publish a real address are; looked up once, then cached. */
    static synchronized List<D> warehouses() {
        Path cache = output("places/supplier_geo.json");
        if (Disk.exists(cache)) return rows(cache);
        List<D> all = listings(), out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (D l : all) {
            String addr = Py.tail(l.s("address_found"), 120), who = l.s("supplier");
            if (addr.isEmpty() || who.toLowerCase(Locale.ROOT).contains("listed on") || !seen.add(who)) continue;
            Matcher m = Py.find("(\\d{5}\\s*,?\\s*[A-Za-z .]+(?:,\\s*[A-Za-z .]+)?)$", addr);
            D g = geo(addr);
            if (g == null && m != null) g = geo(m.group(1));
            if (g == null) continue;
            out.add(D.of("name", who, "materials", new ArrayList<>(new TreeSet<>(all.stream().filter(x -> x.s("supplier").equals(who)).map(x -> x.s("material")).toList())), "address", addr, "lat", g.get("lat"), "lon", g.get("lon"),
                    "source_url", l.s("source_url"), "directions_url", "https://www.google.com/maps/dir/?api=1&destination=" + g.s("lat") + "," + g.s("lon")));
        }
        Disk.write(cache, Json.pretty(out));
        return out;
    }

    static D mapLayers(String bid) {
        List<D> bs = bid.equals(ALL) ? Workspace.businesses() : Workspace.business(bid) == null ? List.of() : List.of(Workspace.business(bid)), comp = new ArrayList<>(), shops = new ArrayList<>(), centers = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (D b : bs) {
            for (String rel : b.strs("collected")) {
                if (!rel.startsWith("data/output/places/") || rel.endsWith("supplier_geo.json")) continue;
                D d = Disk.jsonOr(Disk.path(rel));
                for (D p : d.ds("places")) {
                    if (!seen.add(p.s("name") + Py.round(p.f("lat"), 4))) continue;
                    D pl = p.with("business", b.s("name"), "business_emoji", b.s("emoji"));
                    if (d.s("kind").equals("competitors")) comp.add(pl);
                    else if (Py.search("supermarket|wholesale|greengrocer|butcher|bakery supplies|frozen food|general|department store|kitchen|packaging", p.s("category"))) shops.add(pl);
                }
            }
            D g = geo(b.s("area"));
            if (g != null) centers.add(D.of("name", b.s("name"), "emoji", b.s("emoji"), "lat", g.get("lat"), "lon", g.get("lon"), "area", b.s("area")));
        }
        return D.of("competitors", comp, "supply_shops", shops, "chosen", rows(output("supplier_order_choices.json")).stream().filter(c -> owned(c, bid) && c.s("mode").equals("offline") && c.d("pickup").b("lat")).toList(),
                "warehouses", warehouses(), "businesses", centers);
    }

    /** Finds a place on the map: the exact text first, then broader (dropping the most specific part). */
    static D geocode(String address, String q) throws IOException {
        List<String> tries = new ArrayList<>();
        for (String x : List.of(address, q)) {
            List<String> parts = java.util.Arrays.stream(x.split(",")).map(String::trim).filter(p -> !p.isEmpty()).toList();
            for (int i = 0; i < parts.size(); i++) tries.add(String.join(", ", parts.subList(i, parts.size())));
        }
        for (String t : tries.stream().distinct().limit(4).toList()) {
            D g = Places.geocode(cut(t, 200), "my");
            if (g != null) return g.with("matched_query", t, "approximate", !t.equals(tries.get(0)));
        }
        return null;
    }

    // ------------------------------------------------------------ the Shopee demo shop as a business
    static void ensureShopeeBusiness() {
        synchronized (Store.LOCK) {
            if (Workspace.business(SHOPEE) == null) {
                List<D> rows = new ArrayList<>(Workspace.businesses());
                rows.add(D.of("id", SHOPEE, "name", "UrbanNest Lifestyle", "emoji", "🏠", "type", "Shopee shop — mugs, tees, gadgets and home essentials", "area", "Shah Alam, Selangor",
                        "description", "Shopee Malaysia shop (SYNTHETIC demo world) connected live: orders, buyers, chats and reviews flow in, and the Shopee agent proposes actions you approve.", "uses_sample_data", false,
                        "shopee_shop", true, "owner_type", "small_business", "created_at", Py.iso(), "collected", new ArrayList<>()));
                Store.write("businesses.json", rows);
            }
            if (!Settings.connected(SHOPEE, "shopee")) Settings.setConnection(SHOPEE, "shopee", true, "urbannest.my");
        }
    }

    /** Pulls reviews from every connected marketplace; the Shopee shop's come from its live world. */
    static D fetchReviews(String bid) {
        D added = new D();
        if (Workspace.biz(bid).b("shopee_shop") && Settings.connected(bid, "shopee")) {
            List<D> live = Sim.all("SELECT c.comment_id, c.rating_star, c.comment, c.create_time, c.buyer_username, c.reply, i.item_name FROM comments c JOIN items i ON i.item_id = c.item_id ORDER BY c.create_time DESC LIMIT 500");
            synchronized (Store.LOCK) {
                List<D> rows = Store.rows("reviews.json");
                Set<String> have = rows.stream().filter(r -> r.s("business_id").equals(bid)).map(r -> r.s("id")).collect(Collectors.toSet());
                int before = rows.size();
                for (D c : live) {
                    if (!have.add("SC" + c.s("comment_id"))) continue;
                    rows.add(D.of("id", "SC" + c.s("comment_id"), "business_id", bid, "platform", "shopee", "item", cut(c.s("item_name"), 60), "rating", c.get("rating_star"), "text", c.s("comment", "(stars only)"),
                            "date", Sim.dateKey(c.lng("create_time")), "customer", c.s("buyer_username"), "replied", c.b("reply"), "synthetic", true));
                }
                Store.write("reviews.json", rows);
                added.put("Shopee", rows.size() - before);
            }
        }
        for (String[] app : new String[][]{{"shopee", "Shopee"}, {"grabfood", "GrabFood"}, {"foodpanda", "foodpanda"}}) {
            if (added.containsKey(app[1]) || !Settings.connected(bid, app[0])) continue;
            int before = Store.rows("reviews.json").size();
            AppData.seedReviews(bid, app[0]);
            added.put(app[1], Store.rows("reviews.json").size() - before);
        }
        List<D> revs = AppData.reviews(bid);
        Runs.audit("action", "fetch_reviews", "business_id", bid, "added", added);
        return D.of("added", added, "new", added.values().stream().mapToLong(Py::lng).sum(), "total", revs.size(),
                "note", added.isEmpty() ? "No marketplace is connected — connect Shopee, GrabFood or foodpanda in Settings to pull reviews." : "",
                "average", revs.isEmpty() ? null : Py.round(revs.stream().mapToDouble(r -> r.f("rating")).average().orElse(0), 2));
    }

    private static List<D> newProducts(String bid) {
        if (!Workspace.biz(bid).b("shopee_shop")) return Py.last(Settings.shopMenu(bid), 3).stream().map(m -> D.of("name", m.s("item"), "price", m.f("price"), "emoji", "")).toList();
        return Sim.all("SELECT i.item_name, i.emoji, (SELECT MIN(m.price) FROM models m WHERE m.item_id = i.item_id) price FROM items i WHERE i.item_status = 'NORMAL' ORDER BY i.create_time DESC, i.item_id DESC LIMIT 3").stream()
                .map(r -> D.of("name", String.join(" ", Py.first(Py.words(r.s("item_name")), 5)), "price", r.f("price"), "emoji", r.s("emoji"))).toList();
    }

    static boolean winbackAuto(String bid, Object on) {
        synchronized (Store.LOCK) {
            D log = Store.objOr(Store.file("winback.json"));
            if (on != null) {
                log.dd("_auto").put(bid, Py.truthy(on));
                Store.write("winback.json", log);
            }
            return log.d("_auto").b(bid);
        }
    }

    private static final Space.Own<Object> WINBACK = new Space.Own<>(Object::new);

    /**
     * Customers who bought before but not in the last days: a friendly "need a new order?" message. send = false only previews;
     * send = true sends them (Shopee chat for Shopee buyers, the demo WhatsApp for the rest).
     */
    static D winback(String bid, boolean send, List<String> only, int days) {
        synchronized (WINBACK.get()) {
            D b = Workspace.biz(bid), sentLog = Store.objOr(Store.file("winback.json")).d(bid);
            LocalDate today = b.b("shopee_shop") ? Sim.local(Sim.now()).toLocalDate() : Py.now().toLocalDate();
            String cutoff = today.minusDays(days).toString(), asked = Py.now().toLocalDate().minusDays(days).toString();
            List<D> news = newProducts(bid), out = new ArrayList<>();
            String newsText = news.stream().map(n -> (n.b("emoji") ? n.s("emoji") + " " : "") + n.s("name") + " (RM" + f2(n.f("price")) + ")").collect(Collectors.joining(", "));
            for (D c : AppData.customers(bid)) {
                String last = cut(c.s("last_order"), 10), key = c.s("id", c.s("name").toLowerCase(Locale.ROOT));
                if (!c.b("orders") || last.isEmpty() || last.compareTo(cutoff) >= 0 || cut(sentLog.s(key), 10).compareTo(asked) >= 0) continue;  // recent buyer, or already asked
                long idle = ChronoUnit.DAYS.between(LocalDate.parse(last), today);
                out.add(D.of("key", key, "name", c.s("name"), "phone", c.s("phone"), "last_order", last, "days_idle", idle, "orders", c.get("orders"), "spent", c.get("spent"),
                        "channel", c.b("shopee_buyer_id") ? "shopee" : c.b("phone") ? "whatsapp" : null, "text", "Hi " + c.s("name", "there").split(" ")[0] + "! It's " + b.s("name", "us") + " 😊 It's been " + idle
                                + " days since your last order — need a new order? " + (newsText.isEmpty() ? "" : "We also have something new for you: " + newsText + ". ") + "Just reply here and we'll set it up for you!",
                        "shopee_buyer_id", c.get("shopee_buyer_id")));
            }
            out.sort(Comparator.comparingDouble((D x) -> -x.f("spent")).thenComparing(x -> x.f("days_idle")));
            int sent = 0;
            for (D x : send ? out : List.<D>of()) {
                if (!x.b("channel") || only != null && !only.contains(x.s("key"))) continue;
                try {
                    if (x.s("channel").equals("shopee")) Sim.messageBuyer(x.lng("shopee_buyer_id"), x.s("text"), "enterprise_buddy_winback");
                    else Inbox.outreach("whatsapp", D.of("handle", Py.or(Py.sub("\\D", "", x.s("phone")), x.s("name")), "name", x.s("name")), x.s("text"), bid, "winback");
                    sentLog.put(x.s("key"), Py.iso());
                    sent++;
                } catch (RuntimeException e) {
                    x.put("error", Py.msg(e));
                }
            }
            if (send) {
                synchronized (Store.LOCK) {
                    D log = Store.objOr(Store.file("winback.json"));
                    log.put(bid, sentLog);
                    Store.write("winback.json", log);
                }
                Runs.audit("action", "winback_sent", "business_id", bid, "sent", sent);
            }
            return D.of("business_id", bid, "days", days, "cutoff", cutoff, "new_products", news, "candidates", Py.first(out, 200), "count", out.size(), "sent", sent);
        }
    }

    /** Automatic win-back for the businesses that switched it on; runs every hour. */
    static void winbacks() {
        D on = Store.objOr(Store.file("winback.json")).d("_auto");
        for (String bid : on.keySet()) if (on.b(bid) && Workspace.business(bid) != null) winback(bid, true, null, 7);
    }
}
