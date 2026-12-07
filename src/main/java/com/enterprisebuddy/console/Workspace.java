package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.cut;

/** Businesses, saved conversations, to-dos, checkpoints, pins and the roadmap (JSON files in data/workspace). */
public final class Workspace {
    private Workspace() {}

    public static final String ALL = "all", SAMPLE = "campus-crumb";

    private static D defaultBusiness() {
        return D.of("id", SAMPLE, "name", "Campus Crumb", "emoji", "🍪", "type", "Campus snack seller — cookies, muffins, buns, granola bars, iced lemon tea",
                "area", "Universiti Malaya, Kuala Lumpur", "description", "Student-run snack business (SYNTHETIC demo data: September sales, stock, suppliers, purchase orders).",
                "uses_sample_data", true);
    }

    // ------------------------------------------------------------ businesses
    public static List<D> businesses() {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("businesses.json");
            if (rows.isEmpty()) {
                rows = Py.list(defaultBusiness().set("created_at", Py.iso(), "collected", new ArrayList<>()));
                Store.write("businesses.json", rows);
            }
            return rows;
        }
    }

    /** The business, or null. */
    public static D business(String bid) {
        return businesses().stream().filter(b -> b.s("id").equals(bid)).findFirst().orElse(null);
    }

    /** The business, or an empty object. */
    public static D biz(String bid) {
        D b = business(bid);
        return b == null ? new D() : b;
    }

    /** Changes one business and saves; null when it does not exist. */
    public static D edit(String bid, Consumer<D> change) {
        synchronized (Store.LOCK) {
            List<D> rows = businesses();
            D hit = rows.stream().filter(b -> b.s("id").equals(bid)).findFirst().orElse(null);
            if (hit != null) {
                change.accept(hit);
                Store.write("businesses.json", rows);
            }
            return hit;
        }
    }

    public static D addBusiness(String name, String type, String area, String description, String emoji) {
        synchronized (Store.LOCK) {
            List<D> rows = businesses();
            String base = Py.or(cut(Py.strip(Py.sub("[^a-z0-9]+", "-", name.toLowerCase(Locale.ROOT)), "-"), 40), "business"), id = base;
            for (int n = 2; business(id) != null || id.equals(ALL); n++) id = base + "-" + n;
            D b = D.of("id", id, "name", cut(name, 80), "emoji", cut(Py.or(emoji, "🏪"), 8), "type", cut(type, 160), "area", cut(area, 160),
                    "description", cut(description, 500), "uses_sample_data", false, "created_at", Py.iso(), "collected", new ArrayList<>());
            rows.add(b);
            Store.write("businesses.json", rows);
            return b;
        }
    }

    public static boolean removeBusiness(String bid) {
        synchronized (Store.LOCK) {
            List<D> rows = businesses();
            if (!rows.removeIf(b -> b.s("id").equals(bid) && !b.b("uses_sample_data"))) return false;
            Store.write("businesses.json", rows);
            for (D c : conversations(bid)) deleteConversation(c.s("id"));
            return true;
        }
    }

    public static D setGoal(String bid, String goal) {
        return edit(bid, b -> b.set("goal", cut(goal.trim(), 300), "goal_asked", true));
    }

    public static D setOwnerType(String bid, String type) {
        if (!List.of("student", "small_business").contains(type)) return null;
        return edit(bid, b -> b.put("owner_type", type));
    }

    public static final List<String> SELL_FIELDS = List.of("product", "category", "style", "customers", "channel", "area", "budget", "price_range", "quantity",
            "start_when", "experience", "special");
    private static final Map<String, String> SELL_LABELS = Map.ofEntries(Map.entry("product", "What they sell"), Map.entry("category", "Category"), Map.entry("style", "Style / genre / type"),
            Map.entry("customers", "Target customers"), Map.entry("channel", "Sell online or offline"), Map.entry("area", "Where"), Map.entry("budget", "Starting budget (MYR)"),
            Map.entry("price_range", "Price range in mind"), Map.entry("quantity", "Expected quantity"), Map.entry("start_when", "When to start"),
            Map.entry("experience", "Skills / experience"), Map.entry("special", "Special requirements"));

    public static D setSellingProfile(String bid, D prof) {
        return edit(bid, b -> {
            D p = new D();
            for (String k : SELL_FIELDS) p.put(k, cut(prof.s(k), 300));
            b.put("selling_profile", p.set("updated_at", Py.iso()));
        });
    }

    /** Saves answers the owner gave to the agent's questions: owner_type, goal or selling-profile fields (merged). */
    public static D remember(String bid, D answers) {
        return edit(bid, b -> {
            for (String key : answers.keySet()) {
                String value = cut(answers.s(key).trim(), 300);
                if (value.isEmpty()) continue;
                if (key.equals("owner_type") && List.of("student", "small_business").contains(value)) b.put("owner_type", value);
                else if (key.equals("goal")) b.set("goal", value, "goal_asked", true);
                else if (SELL_FIELDS.contains(key)) b.dd("selling_profile").set(key, value, "updated_at", Py.iso());
            }
        });
    }

    public static String sellingText(D p) {
        return SELL_FIELDS.stream().filter(p::b).map(k -> "- " + SELL_LABELS.get(k) + ": " + p.s(k)).collect(Collectors.joining("\n"));
    }

    public static void addCollected(String bid, List<String> paths) {
        edit(bid, b -> {
            for (String p : paths) if (!b.ll("collected").contains(p)) b.ll("collected").add(p);
        });
    }

    /** What every prompt says about the business. */
    public static String businessContext(String bid) {
        List<String> ctx = new ArrayList<>();
        if (bid.equals(ALL)) {
            ctx.add("The owner is asking about ALL their businesses together:");
            for (D b : businesses()) {
                ctx.add("- " + b.s("name") + " (" + b.s("type") + "), area: " + b.s("area")
                        + (b.b("uses_sample_data") ? " — has Enterprise Buddy sample data (brief/stock/po commands)" : " — new, no sales data yet"));
            }
            ctx.add("Compare them, say which needs attention first, and only use toolkit numbers for the business that has sample data.");
            return String.join("\n", ctx);
        }
        D b = business(bid) == null ? defaultBusiness() : business(bid);
        ctx.add("Business: " + b.s("name") + " — " + b.s("type") + ". Location/area: " + b.s("area") + ".");
        ctx.add("About: " + b.s("description"));
        if (b.s("owner_type").equals("student")) {
            ctx.add("The owner is a STUDENT running this alongside their studies. Keep plans small, cheap and low-risk (small test batches, little stock, no big spending), "
                    + "fit selling and prep around lectures, assignments and exam weeks, mention the academic side where relevant (timetable, exam periods, campus rules, "
                    + "Student Affairs permission), and suggest steps that take under about an hour a day. In any plan, include at least one item about fitting the "
                    + "business around their timetable and exam weeks, and mention the academic trade-off in the Summary.");
        }
        if (b.b("goal")) ctx.add("OWNER'S GOAL: " + b.s("goal") + ". Every plan must move the business toward this goal; say how each step helps and how to measure progress against it.");
        List<String> done = todos(bid).stream().filter(t -> t.b("done")).map(t -> t.s("title")).toList();
        if (!done.isEmpty()) ctx.add("Already done by the owner (do not suggest again): " + String.join("; ", Py.last(done, 12)) + ".");
        D sp = b.d("selling_profile");
        if (SELL_FIELDS.stream().anyMatch(sp::b)) {
            ctx.add("SELLING PROFILE from the owner's form (use it to make every plan specific — e.g. traditional costume → search for traditional fabric suppliers such as "
                    + "songket/batik/kain sellers, not generic modern clothing; match budget, quantity and channel; do not exceed the budget):\n" + sellingText(sp));
        }
        if (b.s("owner_type").equals("small_business")) {
            ctx.add("The owner runs this as a SMALL BUSINESS (their main work). Plan for steady operations: cash flow, supplier reliability, staff, compliance and growth.");
        }
        List<String> unknown = new ArrayList<>();
        if (!b.b("owner_type")) unknown.add("whether the owner is a student or a small business");
        if (!b.b("goal")) unknown.add("the owner's goal");
        if (!b.b("uses_sample_data") && !sp.b("product")) unknown.add("exactly what they will sell");
        if (!unknown.isEmpty()) ctx.add("NOT KNOWN YET: " + String.join("; ", unknown) + ". Ask about these ONLY if the current request needs them (see Step 0).");
        ctx.add(b.b("uses_sample_data") ? "This is the business whose data the toolkit commands brief/stock/po list/suppliers/verify read."
                : "This business is NEW: Enterprise Buddy has NO sales, stock or purchase-order data for it. Do NOT use brief, stock, po list or verify (those belong to Campus Crumb). "
                + "Use nearby (with this business's area), guide, scrape, market, web search and reading web pages; quote researched prices only with their source URL.");
        ctx.add("Default area for map lookups: \"" + b.s("area") + "\".");
        return String.join("\n", ctx);
    }

    // ------------------------------------------------------------ to-do list from approved plan steps
    /** Edits the rows of a list file and saves. */
    private static <T> T rows(String file, Function<List<D>, T> change) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows(file);
            T out = change.apply(rows);
            Store.write(file, rows);
            return out;
        }
    }

    private static List<D> of(String file, String bid) {
        List<D> rows = Store.rows(file);
        if (!bid.equals(ALL)) rows.removeIf(r -> !r.s("business_id").equals(bid));
        return rows;
    }

    private static D byId(List<D> rows, String id) {
        return rows.stream().filter(r -> r.s("id").equals(id)).findFirst().orElse(null);
    }

    public static List<D> todos(String bid) {
        return of("todos.json", bid);
    }

    public static List<D> addTodos(String bid, String cid, List<D> items) {
        rows("todos.json", rows -> {
            for (D it : Py.first(items, 30)) {
                if (rows.stream().anyMatch(t -> Py.eq(t.get("run_id"), it.get("run_id")) && Py.eq(t.get("item_id"), it.get("item_id")))) continue;
                rows.add(D.of("id", "D" + Py.hex(6), "business_id", bid, "conversation_id", cid, "run_id", it.get("run_id"), "item_id", it.get("item_id"), "title", cut(it.s("title"), 200),
                        "details", cut(it.s("details"), 600), "department", cut(it.s("department"), 40), "category", cut(it.s("category"), 20), "guide_ids", it.l("guide_ids"),
                        "done", false, "created_at", Py.iso()));
            }
            return null;
        });
        return todos(bid);
    }

    public static D setTodoDue(String id, String due) {
        return rows("todos.json", rows -> {
            D t = byId(rows, id);
            if (t != null) t.put("due", due.isEmpty() ? null : cut(due, 10));
            return t;
        });
    }

    /** done null flips the tick. */
    public static void toggleTodo(String id, Object done, boolean delete) {
        rows("todos.json", rows -> {
            if (delete) rows.removeIf(t -> t.s("id").equals(id));
            D t = byId(rows, id);
            if (t != null) {
                boolean v = done == null ? !t.b("done") : Py.truthy(done);
                t.set("done", v, "done_at", v ? Py.iso() : null);
            }
            return null;
        });
    }

    // ------------------------------------------------------------ checkpoints and pins
    public static List<D> checkpoints(String bid) {
        List<D> rows = of("checkpoints.json", bid);
        rows.sort(Comparator.comparing((D c) -> c.s("at")).reversed());
        return rows;
    }

    public static D addCheckpoint(String bid, D cp) {
        D c = D.of("id", "C" + Py.hex(6), "business_id", bid, "at", Py.iso());
        for (String k : List.of("title", "summary", "stage", "source", "ref", "icon", "by")) c.put(k, cut(cp.s(k), 500));
        rows("checkpoints.json", rows -> rows.add(c));
        return c;
    }

    public static void deleteCheckpoint(String id) {
        rows("checkpoints.json", rows -> rows.removeIf(c -> c.s("id").equals(id)));
    }

    public static List<D> pins(String bid) {
        List<D> rows = of("pins.json", bid);
        java.util.Collections.reverse(rows);
        return rows;
    }

    public static D addPin(D p) {
        D pin = D.of("id", "N" + Py.hex(6), "at", Py.iso());
        for (String k : List.of("business_id", "conversation_id", "run_id", "item_id", "kind", "title", "excerpt", "note")) pin.put(k, cut(p.s(k), 600));
        rows("pins.json", rows -> rows.add(pin));
        return pin;
    }

    public static void editPin(String id, String note, boolean delete) {
        rows("pins.json", rows -> {
            if (delete) rows.removeIf(p -> p.s("id").equals(id));
            D p = byId(rows, id);
            if (p != null) p.put("note", cut(note, 600));
            return null;
        });
    }

    // ------------------------------------------------------------ roadmap
    private static D step(String id, String icon, String title, String detail, String ask, String tab, String... guides) {
        D s = D.of("id", id, "icon", icon, "title", title, "detail", detail);
        if (ask != null) s.put("ask", ask);
        if (guides.length > 0) s.put("guides", List.of(guides));
        if (tab != null) s.put("tab", tab);
        return s;
    }

    private static List<D> startSteps() {
        return Py.list(
                step("idea", "💡", "Decide what to sell and who will buy it", "Pick 2–3 items students want, that you can make well and cheaply.", "Help me decide what to sell to students near {area}. Suggest 3 options with reasons.", null),
                step("competitors", "🧭", "Check who already sells near you", "See real food places on the map, what they sell and where the gap is.", "Who are my competitors near {area} and what gap can I fill?", "map"),
                step("menu", "💰", "Set your menu and prices", "Price from your ingredient cost and what nearby sellers charge.", "Suggest a starter menu with prices, with sources for any prices you quote.", null),
                step("ssm", "🧾", "Register your business (SSM)", "Online at ezBiz; from RM30.", null, null, "ssm-registration"),
                step("foodsafety", "🩺", "Food handler course + typhoid jab", "Needed for you and every helper.", null, null, "food-handler"),
                step("permit", "🏫", "Get permission to sell (campus or council)", "Campus: Student Affairs. Outside: your council licence.", null, null, "campus-permission", "council-licence"),
                step("suppliers", "📦", "Find suppliers and compare prices", "Compare listed prices, online vs in-shop buying.", "Find suppliers for my ingredients near {area} and compare prices.", "suppliers"),
                step("firstorder", "🛒", "Buy your first stock", "Approve a purchase order; you pay the supplier yourself.", null, "automations", "pay-supplier-po"),
                step("launch", "📣", "Launch on social media", "Upload photos; Enterprise Buddy writes captions and hashtags and posts on schedule.", null, "automations", "post-campaign"),
                step("autopilot", "🔁", "Turn on auto-reorder and track sales", "Let Enterprise Buddy draft supplier orders when stock runs low — you approve payment.", null, "automations"));
    }

    private static List<D> runSteps() {
        return Py.list(
                step("today", "📊", "Check what needs attention today", "Low stock, stale counts, data problems.", "What needs my attention today?", null),
                step("recount", "🔢", "Recount stale stock", "Counts older than 7 days block reorder maths.", null, null, "recount-stock"),
                step("firstorder", "🛒", "Restock low items", "Approve the purchase orders that cover low stock.", "Can I afford to restock everything this week?", "automations"),
                step("autopilot", "🔁", "Turn on auto-reorder", "Orders drafted when stock runs low or on a schedule; you approve payment.", null, "automations"),
                step("competitors", "🧭", "Know your competitors", "Real nearby food places on the map.", "Who are my competitors near {area} and what gap can I fill?", "map"),
                step("launch", "📣", "Promote slow sellers", "Post photos with SEO captions on a schedule.", "Draft a TikTok post for the granola bar.", "automations"),
                step("help", "👥", "Get a part-time helper", "Job ad, interview kit, food-handler rules.", "I need a part-time helper on Fridays.", null, "hire-helper", "food-handler"));
    }

    public static D roadmap(String bid) {
        D b = business(bid);
        if (b == null) return D.of("steps", List.of());
        List<D> steps = b.b("uses_sample_data") ? runSteps() : startSteps();
        steps.addAll(b.ds("roadmap_custom"));
        for (D s : steps) {
            if (s.b("ask")) s.put("ask", s.s("ask").replace("{area}", b.s("area", "my area")));
            s.put("status", b.d("roadmap_status").s(s.s("id"), s.s("status", "todo")));
        }
        return D.of("business_id", bid, "journey", b.b("uses_sample_data") ? "Run and grow" : "Start your business", "steps", steps);
    }

    public static void setStep(String bid, String stepId, String state) {
        edit(bid, b -> b.dd("roadmap_status").put(stepId, List.of("todo", "doing", "done").contains(state) ? state : "todo"));
    }

    public static void addSteps(String bid, List<D> items) {
        edit(bid, b -> {
            for (D it : Py.first(items, 20)) {
                b.ll("roadmap_custom").add(D.of("id", "c" + Py.hex(6), "icon", "📌", "title", cut(it.s("title"), 160), "detail", cut(it.s("detail"), 400),
                        "guides", it.l("guides").stream().filter(g -> g instanceof String).limit(3).toList(), "from_chat", true));
            }
        });
    }

    // ------------------------------------------------------------ conversations
    private static Path convPath(String cid) {
        if (!Py.full("[\\w-]{4,64}", Py.s(cid))) throw new IllegalArgumentException("bad conversation id");
        return Store.file("conversations/" + cid + ".json");
    }

    /** Newest first; bid null lists every business. */
    public static List<D> conversations(String bid) {
        List<D> out = new ArrayList<>();
        for (Path f : Disk.glob(Store.file("conversations"), "*.json")) {
            D c = Store.obj(f);
            if (c == null || bid != null && !c.s("business_id").equals(bid)) continue;
            D r = new D();
            for (String k : List.of("id", "business_id", "title", "created_at", "updated_at")) r.put(k, c.get(k));
            out.add(r.set("turns", c.l("turns").size()));
        }
        out.sort(Comparator.comparing((D c) -> c.s("updated_at")).reversed());
        return out;
    }

    public static D conversation(String cid) {
        return Store.obj(convPath(cid));
    }

    public static D newConversation(String bid, String title) {
        D c = D.of("id", Py.fmt(Py.now(), "MMddHHmmss") + "-" + Py.hex(4), "business_id", bid, "title", Py.or(title, "New chat"), "created_at", Py.iso(), "updated_at", Py.iso(), "turns", new ArrayList<>());
        Store.write(convPath(c.s("id")), c);
        return c;
    }

    public static void saveConversation(D c) {
        Store.write(convPath(c.s("id")), c.set("updated_at", Py.iso()));
    }

    public static void addTurn(String cid, String runId, String request) {
        synchronized (Store.LOCK) {
            D c = conversation(cid);
            if (c == null) throw new IllegalArgumentException("unknown conversation");
            c.ll("turns").add(D.of("run_id", runId, "request", request, "at", Py.iso()));
            if (List.of("", "New chat").contains(c.s("title"))) c.put("title", cut(request, 60) + (request.length() > 60 ? "…" : ""));
            saveConversation(c);
        }
    }

    public static D rename(String cid, String title) {
        synchronized (Store.LOCK) {
            D c = conversation(cid);
            if (c != null) saveConversation(c.set("title", Py.or(cut(title, 80), c.s("title"))));
            return c;
        }
    }

    public static void deleteConversation(String cid) {
        synchronized (Store.LOCK) {
            Disk.delete(convPath(cid));
        }
    }

    /** A short memory of the last four turns so follow-up questions have context. */
    public static String historyText(String cid, Function<String, D> runs) {
        D c = conversation(cid);
        if (c == null || !c.b("turns")) return "";
        List<String> lines = new ArrayList<>(List.of("Earlier in this conversation (most recent last):"));
        for (D t : Py.last(c.ds("turns"), 4)) {
            D r = runs.apply(t.s("run_id"));
            if (r == null) r = new D();
            D plan = r.d("plan");
            lines.add("- Owner asked: " + t.s("request"));
            String answer = r.s("answer", plan.s("understanding"));
            if (!answer.isEmpty()) lines.add("  Enterprise Buddy answered: " + cut(answer, 600));
            String items = plan.ds("plan_items").stream().limit(8).map(i -> i.s("item_id") + " " + i.s("title") + " [" + i.s("status") + "]").collect(Collectors.joining("; "));
            if (!items.isEmpty()) lines.add("  Plan items: " + items);
            if (plan.b("questions")) lines.add("  Enterprise Buddy asked the owner: " + plan.ds("questions").stream().map(q -> q.s("question")).collect(Collectors.joining("; ")));
        }
        return String.join("\n", lines);
    }
}
