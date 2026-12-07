package com.enterprisebuddy.console;

import com.enterprisebuddy.agent.Muse;
import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.enterprisebuddy.util.Py.cut;

/**
 * Social content autopilot and calendar. While auto-posting is on, the next slots are planned ahead; the AI writes each caption
 * when its slot is due and the owner can abort any slot before that. Posting is SIMULATED; photos are drawn by Muse.
 */
public final class Social {
    private Social() {}

    private static final int PLAN_AHEAD = 3, EVENT_DELAY_MIN = 30;

    // ------------------------------------------------------------ content plan (slots)
    public static List<D> plan(String bid) {
        List<D> out = new ArrayList<>(Automations.load().d("autopost_plan").ds(bid));
        out.sort(Comparator.comparing(s -> s.s("at")));
        return out;
    }

    private static boolean planned(D s) {
        return s.s("status").equals("planned");
    }

    private static boolean future(D s) {
        OffsetDateTime t = Py.when(s.get("at"));
        return t != null && t.isAfter(Py.now());
    }

    static D addSlot(String bid, String kind, OffsetDateTime at, String topic, String context, String reason, String ref) {
        return Automations.edit(d -> {
            List<D> slots = d.dd("autopost_plan").dds(bid);
            if (!ref.isEmpty()) for (D x : slots) if (x.s("ref").equals(ref) && planned(x)) return x;
            D s = D.of("id", "PS" + Py.hex(6), "kind", kind, "at", Py.isoMin(at), "topic", cut(topic, 120), "context", cut(context, 600), "reason", cut(reason, 160), "ref", ref, "status", "planned", "created_at", Py.iso());
            slots.add(s);
            Automations.log(d, "Planned " + kind + " post for " + s.s("at").replace("T", " ") + ": " + topic + (reason.isEmpty() ? "" : " (" + reason + ")"), "post");
            return s;
        });
    }

    public static D setSlot(String bid, String sid, Object... kv) {
        return Automations.edit(d -> {
            D s = d.d("autopost_plan").ds(bid).stream().filter(x -> x.s("id").equals(sid)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown planned post"));
            s.set(kv);
            if (D.of(kv).s("status").equals("cancelled")) Automations.log(d, "Owner aborted planned post " + sid + " (" + s.s("topic") + ")", "post");
            return s;
        });
    }

    /** What to post about: the menu, else the items named in the business type. */
    public static List<String> topics(String bid) {
        List<String> menu = Settings.shopMenu(bid).stream().map(m -> m.s("item")).toList();
        if (!menu.isEmpty()) return menu;
        D b = Workspace.biz(bid);
        String[] parts = b.s("type").trim().split("\\s+[—–-]\\s+");
        List<String> out = new ArrayList<>();
        for (String x : parts[parts.length > 1 ? 1 : 0].split(",|\\band\\b")) {
            String t = Py.rstrip(x.trim(), ".");
            if (!t.isEmpty() && out.size() < 6) out.add(t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1));
        }
        return out.isEmpty() ? List.of(b.s("name", "Our products")) : out;
    }

    private static void drop(String bid, java.util.function.Predicate<D> which) {
        Automations.edit(d -> d.dd("autopost_plan").dds(bid).removeIf(s -> s.s("kind").equals("scheduled") && planned(s) && future(s) && which.test(s)));
    }

    /** Keeps three scheduled slots planned while auto-posting is on. */
    public static void ensurePlan(String bid) {
        synchronized (Store.LOCK) {
            D cfg = Automations.autopost(bid);
            if (!cfg.b("enabled")) return;
            List<String> tp = topics(bid);
            if (plan(bid).stream().anyMatch(s -> s.s("kind").equals("scheduled") && planned(s) && future(s) && !tp.contains(s.s("topic")))) drop(bid, s -> !tp.contains(s.s("topic")));
            List<D> sl = plan(bid).stream().filter(s -> s.s("kind").equals("scheduled")).toList(), up = sl.stream().filter(s -> List.of("planned", "cancelled").contains(s.s("status")) && future(s)).toList();
            if (up.size() >= PLAN_AHEAD) return;
            int step = Math.max(1, cfg.i("every_days"));
            OffsetDateTime now = Py.now(), t = Automations.at(now, cfg.s("time"), "12:30");
            if (!up.isEmpty()) t = up.stream().map(s -> Py.when(s.get("at"))).max(Comparator.naturalOrder()).get().plusDays(step);
            else if (!t.isAfter(now)) t = t.plusDays(1);
            for (int i = 0; i < PLAN_AHEAD - up.size(); i++, t = t.plusDays(step)) {
                addSlot(bid, "scheduled", t, tp.get((sl.size() + i) % tp.size()), "", "every " + cfg.s("every_days") + " day(s) at " + cfg.s("time"), "");
            }
        }
    }

    /** The schedule changed: drop future scheduled slots and plan again. */
    public static void replan(String bid) {
        drop(bid, s -> true);
        ensurePlan(bid);
    }

    public static List<D> due(String bid) {
        return plan(bid).stream().filter(s -> planned(s) && !future(s)).toList();
    }

    // ------------------------------------------------------------ events and menu updates become posts
    public static List<D> events(String bid) {
        List<D> rows = new ArrayList<>(Automations.load().ds("events"));
        rows.removeIf(e -> !bid.equals(Workspace.ALL) && !e.s("business_id").equals(bid));
        rows.sort(Comparator.comparing(e -> e.s("date") + e.s("time")));
        return rows;
    }

    public static D addEvent(String bid, String title, String date, String time, String note) {
        String name = cut(title.trim(), 120);
        if (name.isEmpty()) throw new IllegalArgumentException("Give the event a name.");
        OffsetDateTime day = Py.when(cut(date, 10));
        if (day == null) throw new IllegalArgumentException("Pick the event date.");
        D e = D.of("id", "EV" + Py.hex(6), "business_id", bid, "title", name, "date", cut(date, 10), "time", cut(time, 5), "note", cut(note, 300), "created_at", Py.iso());
        Automations.edit(d -> d.ll("events").add(e));
        String when = (e.s("date") + " " + e.s("time")).trim();
        addSlot(bid, "event", Py.now().plusMinutes(EVENT_DELAY_MIN), name, ("Announce our event: " + name + " on " + when + ". " + e.s("note")).trim(), "new event", "event:" + e.s("id"));
        OffsetDateTime before = Automations.at(day.minusDays(1), Automations.autopost(bid).s("time"), "12:30");
        if (before.isAfter(Py.now().plusHours(2))) {
            addSlot(bid, "event", before, name, ("Reminder: our event " + name + " is tomorrow (" + when + "). " + e.s("note")).trim(), "event reminder", "event-reminder:" + e.s("id"));
        }
        return e;
    }

    public static boolean deleteEvent(String id) {
        return Automations.edit(d -> {
            D plans = d.d("autopost_plan");
            for (String b : plans.keySet()) for (D s : plans.ds(b)) if (s.s("ref").endsWith(":" + id) && planned(s)) s.put("status", "cancelled");
            return d.dds("events").removeIf(e -> e.s("id").equals(id));
        });
    }

    /** After the shop menu is saved: new items and price changes get an announcement slot. */
    static void menuChanged(String bid, List<D> before, List<D> after) {
        if (!Automations.autopost(bid).b("enabled")) return;
        Set<String> old = new HashSet<>(), now = new HashSet<>();
        for (D m : before) old.add(m.s("item").toLowerCase(Locale.ROOT));
        for (D m : after) {
            String key = m.s("item").toLowerCase(Locale.ROOT), price = Py.f2(m.f("price"));
            now.add(key);
            D o = before.stream().filter(x -> x.s("item").equalsIgnoreCase(key)).findFirst().orElse(null);
            OffsetDateTime at = Py.now().plusMinutes(EVENT_DELAY_MIN);
            if (o == null) addSlot(bid, "event", at, m.s("item"), "New on our menu: " + m.s("item") + " at MYR " + price + ".", "new menu item", "menu:new:" + key);
            else if (Math.abs(o.f("price") - m.f("price")) >= 0.01) addSlot(bid, "event", at, m.s("item"), "Price update: " + m.s("item") + " is now MYR " + price + ".", "menu price change", "menu:price:" + key + ":" + m.s("price"));
        }
        if (!now.equals(old)) replan(bid);
    }

    // ------------------------------------------------------------ poster image
    private static final String[][] PALETTES = {{"#243b32", "#e6ece2", "#f2c14e"}, {"#7a2e2e", "#fbe9e7", "#f6bd60"}, {"#1d4e89", "#e5eefa", "#f9c74f"}, {"#5b3a29", "#f6efe6", "#e9a03b"},
            {"#2d6a4f", "#e9f5ee", "#ffb703"}, {"#3d2c8d", "#ece9fb", "#f4a261"}};

    private static List<String> wrap(String text, int chars, int max) {
        List<String> lines = new ArrayList<>();
        String cur = "";
        for (String w : Py.words(text)) {
            if (!cur.isEmpty() && cur.length() + 1 + w.length() > chars) {
                lines.add(cur);
                cur = w;
            } else cur = (cur + " " + w).trim();
        }
        if (!cur.isEmpty()) lines.add(cur);
        return Py.first(lines, max);
    }

    private static String text(int x, int y, int size, String weight, String fill, String t) {
        return "<text x=\"" + x + "\" y=\"" + y + "\" font-size=\"" + size + "\" font-weight=\"" + weight + "\" fill=\"" + fill + "\">" + Py.esc(t) + "</text>";
    }

    /** A 1080x1080 branded poster: business name, headline, price or date, call to action. */
    static String poster(String bid, String headline, String sub, String tag) {
        D b = Workspace.biz(bid);
        String[] c = PALETTES[Money.pick(bid, PALETTES.length)];
        String area = b.s("area").split(",")[0];
        StringBuilder s = new StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"1080\" height=\"1080\" viewBox=\"0 0 1080 1080\" font-family=\"Arial, Helvetica, 'DejaVu Sans', sans-serif\">"
                + "<rect width=\"1080\" height=\"1080\" fill=\"" + c[1] + "\"/><rect width=\"1080\" height=\"210\" fill=\"" + c[0] + "\"/><circle cx=\"1050\" cy=\"870\" r=\"250\" fill=\"" + c[2] + "\"/>");
        s.append(text(70, 125, 58, "bold", c[1], cut(b.s("name", "Our shop"), 28)));
        if (!tag.isEmpty()) {
            s.append("<rect x=\"70\" y=\"270\" width=\"").append(tag.length() * 26 + 50).append("\" height=\"60\" rx=\"28\" fill=\"").append(c[2]).append("\"/>").append(text(95, 312, 34, "bold", c[0], tag.toUpperCase(Locale.ROOT)));
        }
        int y = 465;
        for (String l : wrap(headline, 15, 3)) {
            s.append(text(70, y, 96, "bold", c[0], l));
            y += 112;
        }
        for (String l : wrap(sub, 30, 2)) {
            s.append(text(70, y, 48, "normal", c[0], l));
            y += 60;
        }
        s.append("<rect y=\"950\" width=\"1080\" height=\"130\" fill=\"").append(c[0]).append("\"/>").append(text(70, 1026, 36, "normal", c[1], cut("Order by DM or our online shop" + (area.isEmpty() ? "" : " · " + area), 56)));
        return s + "</svg>";
    }

    /** Enough for Muse to retry; a button press must answer within Firebase Hosting's 60 seconds. */
    public static final int DRAW_S = 150, DRAW_CLICK_S = 50;

    /** Saves the picture for a post: a photo drawn by Muse, or the branded poster when Muse is off or fails. Slow: never call it while holding a lock. */
    public static D imageFor(String bid, String headline, String sub, String tag, int timeoutS) {
        String source = "branded poster";
        D rec = null;
        if (Muse.ready()) {
            try {
                Muse.Picture p = Muse.draw(photoPrompt(bid, headline, sub), timeoutS);
                source = "AI photo by Muse";
                rec = Automations.saveMedia("muse" + p.ext(), p.data(), headline + " — " + source + " (an illustration: not evidence of ingredients, portions or events)", bid);
            } catch (IOException | RuntimeException e) {
                source = "branded poster (Muse could not draw a photo)";
                Runs.audit("action", "muse_failed", "business_id", bid, "error", cut(Py.msg(e), 300));
            }
        }
        if (rec == null) rec = Automations.saveMedia("poster.svg", poster(bid, headline, sub, tag).getBytes(StandardCharsets.UTF_8), headline + " — " + source, bid);
        return rec.with("image_source", source);
    }

    /** Prices and dates stay in the caption: the photo has no text that could be wrong. */
    private static String photoPrompt(String bid, String headline, String sub) {
        String detail = Py.search("(?i)^\\s*(myr|rm)\\s*\\d", sub) ? "" : sub;
        return "Professional social media photo for a small Malaysian business (" + cut(Workspace.biz(bid).s("type", "small shop"), 200) + "). Subject: " + headline + ". " + (detail.isEmpty() ? "" : "Context: " + detail + ". ")
                + "The subject is the clear hero: realistic, appealing, honest portion and size, bright natural light, shallow depth of field, warm Malaysian setting, square composition. "
                + "No text, letters, numbers, prices, logos, watermarks or recognisable faces. No alcohol or pork.";
    }

    /** Draws the pictures for the create_post actions before they run, all at the same time, and notes each one in its action. */
    public static void drawFor(String bid, List<D> actions, int timeoutS) {
        try (ExecutorService each = Executors.newVirtualThreadPerTaskExecutor()) {
            for (D a : actions) {
                a.remove("_image");
                if (a.s("type").equals("create_post") && !a.s("caption").isBlank() && !bid.equals(Workspace.ALL)) each.submit(Space.carry(() -> {
                    a.put("_image", imageFor(bid, topic(a), cut(a.s("subtitle"), 80), "New post", timeoutS));
                }));
            }
        }
    }

    private static String topic(D spec) {
        return cut(spec.s("topic", spec.s("caption").trim().split("\n")[0]), 80);
    }

    /** "#tag" strings from a list or a line of text. */
    public static List<String> hashtags(Object v) {
        List<String> out = new ArrayList<>();
        for (Object t : v instanceof List<?> l ? l : Py.words(Py.s(v))) if (!Py.s(t).isBlank() && out.size() < 15) out.add(Py.s(t).startsWith("#") ? Py.s(t) : "#" + Py.s(t));
        return out;
    }

    /** A post the owner asked for in chat, with the picture from drawFor: {post, image, image_source}. */
    public static D createPost(String bid, D spec) {
        String caption = spec.s("caption").trim();
        if (caption.isEmpty()) throw new IllegalArgumentException("The post needs a caption.");
        String topic = topic(spec);
        OffsetDateTime at = Py.when(spec.get("when"));
        if (at != null && !at.isAfter(Py.now())) at = null;
        D img = spec.d("_image");
        if (img.isEmpty()) throw new IllegalStateException("The picture for this post could not be saved. Try again.");
        D post = Automations.addPost(D.of("business_id", bid, "media_ids", List.of(img.s("id")), "caption", caption, "hashtags", hashtags(spec.get("hashtags")), "platforms", Automations.platforms(spec.l("platforms")),
                "topic", topic, "from_chat", true, "scheduled_for", at == null ? null : Py.iso(at)));
        return D.of("post", post, "image", "/files/" + img.s("file"), "image_source", img.s("image_source"));
    }

    public static boolean deletePost(String id) {
        return Automations.edit(d -> {
            boolean gone = d.dds("posts").removeIf(p -> p.s("id").equals(id));
            if (gone) Automations.log(d, "Post " + id + " removed by the owner (Undo)", "post");
            return gone;
        });
    }

    // ------------------------------------------------------------ calendar
    private static void add(List<D> out, D b, String when, String kind, String title, String time, String status, String ref, String tab) {
        if (when.isEmpty()) return;
        out.add(D.of("date", cut(when, 10), "time", cut(time, 5), "kind", kind, "title", cut(title, 120), "status", status, "ref", ref, "tab", tab, "business_id", b.s("id"), "business", b.s("name")));
    }

    private static String hhmm(String iso) {
        return iso.length() >= 16 ? iso.substring(11, 16) : "";
    }

    /** Every dated thing in one list. */
    public static List<D> calendar(String bid) {
        List<D> out = new ArrayList<>();
        D a = Automations.load();
        for (D b : Workspace.businesses()) {
            String id = b.s("id");
            if (!bid.equals(Workspace.ALL) && !bid.equals(id)) continue;
            for (D s : a.d("autopost_plan").ds(id)) add(out, b, s.s("at"), "post", (s.s("kind").equals("event") ? "Event post: " : "Post: ") + s.s("topic"), hhmm(s.s("at")), s.s("status"), s.s("id"), "automations");
            for (D p : a.ds("posts")) {
                if (!p.s("business_id").equals(id) || p.b("auto")) continue;
                String when = p.s("scheduled_for", p.s("posted_at", p.s("created_at")));
                add(out, b, when, "post", "Post: " + cut(p.s("caption"), 60), hhmm(when), p.s("status"), p.s("id"), "automations");
            }
            for (D e : a.ds("events")) if (e.s("business_id").equals(id)) add(out, b, e.s("date"), "event", e.s("title"), e.s("time"), "", e.s("id"), "automations");
            for (D o : a.ds("orders")) {
                if (o.s("business_id").equals(id)) add(out, b, o.s("created_at"), "reorder", "Supplier order: " + o.s("quantity") + " " + o.s("material") + " · MYR " + o.s("total_myr"), hhmm(o.s("created_at")), o.s("status"), o.s("id"), "inventory");
            }
            for (D o : Inbox.orders(id, null)) {
                add(out, b, o.s("created_at"), "order", o.s("customer") + " · MYR " + o.s("total") + (o.b("when") ? " · " + o.s("when") : ""), hhmm(o.s("created_at")), o.s("status"), o.s("id"), "orders");
            }
            D days = new D();
            for (D r : Money.ledger(id).ds("entries")) days.dd(r.s("date")).put(r.s("direction"), days.dd(r.s("date")).f(r.s("direction")) + r.f("amount"));
            for (String day : days.keySet()) {
                D v = days.d(day);
                add(out, b, day, "money", "In MYR " + Py.f2(v.f("in")) + (v.f("out") != 0 ? " · out MYR " + Py.f2(v.f("out")) : ""), "", "", day, "money");
            }
            for (D t : Workspace.todos(id)) {
                add(out, b, t.s("due", t.b("done") ? t.s("done_at") : t.s("created_at")), "todo", t.s("title"), "", t.b("done") ? "done" : t.b("due") ? "due" : "added", t.s("id"), "roadmap");
            }
            for (D c : Workspace.checkpoints(id)) add(out, b, c.s("at"), "checkpoint", "Checkpoint: " + c.s("title"), "", "", c.s("id"), "roadmap");
        }
        out.sort(Comparator.comparing((D e) -> e.s("date")).thenComparing(e -> e.s("time")));
        return out;
    }
}
