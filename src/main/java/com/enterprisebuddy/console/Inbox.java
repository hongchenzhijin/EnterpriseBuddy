package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.Function;

import static com.enterprisebuddy.util.Py.cut;

/**
 * Online Requests (WhatsApp / Instagram / LinkedIn / shop chats), customer orders and the recruiting matcher.
 * The demo apps plug in through /api/channels (docs/DEMO_CHANNELS_API.md). Nothing here contacts a real person.
 */
public final class Inbox {
    private Inbox() {}

    public static final List<String> CHANNELS = List.of("whatsapp", "instagram", "linkedin", "shop");
    public static final List<String> DAYS = List.of("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun");

    private static D candidate(String handle, String name, String headline, String skills, String days, String location, int pay, String certs) {
        return D.of("handle", handle, "name", name + " (synthetic)", "headline", headline, "skills", Settings.tags(skills, 40, 20), "availability", Settings.tags(days, 3, 7),
                "location", location, "expected_pay", pay, "certs", Settings.tags(certs, 40, 9), "source", "synthetic seed", "profile_url", "/linkedin/in/" + handle);
    }

    private static D fresh() {
        if (!Space.now().demo) return D.of("threads", new ArrayList<>(), "jobs", new ArrayList<>(), "candidates", new ArrayList<>(), "matches", new ArrayList<>(), "log", new ArrayList<>(), "wa_sample_clients_v1", true);
        D d = D.of("threads", new ArrayList<>(), "jobs", new ArrayList<>(), "candidates", Py.list(
                candidate("nurul-izzah-demo", "Nurul Izzah", "Food Science student, UM · part-time barista", "customer service,food handling,cashier,barista", "Wed,Fri,Sat", "Universiti Malaya, Kuala Lumpur", 13, "food handler,typhoid"),
                candidate("jason-tan-demo", "Jason Tan", "Accounting student · weekend market helper", "cashier,inventory,social media", "Sat,Sun", "Petaling Jaya, Selangor", 12, ""),
                candidate("priya-r-demo", "Priya R.", "Culinary diploma · baking assistant", "baking,food handling,packing,customer service", "Mon,Fri", "Bangsar, Kuala Lumpur", 15, "food handler"),
                candidate("amir-h-demo", "Amir Hakimi", "Engineering student, UM · delivery rider", "delivery,customer service", "Tue,Thu,Fri", "Universiti Malaya, Kuala Lumpur", 14, "typhoid"),
                candidate("mei-ling-demo", "Lim Mei Ling", "Marketing student · TikTok content creator", "social media,photography,customer service", "Fri,Sat", "Kuala Lumpur", 18, "")),
                "matches", new ArrayList<>(), "log", new ArrayList<>());
        D th = threadIn(d, Workspace.SAMPLE, "whatsapp", D.of("handle", "60120000101", "name", "Hafiz (demo customer)"));
        th.ll("messages").add(message("them", "Hi Campus Crumb! Can I order 2 chocolate chip cookies and 1 iced lemon tea for pickup at 3pm today?", null));
        th.put("unread", 1);
        return d;
    }

    /** 22 synthetic WhatsApp customers (chats and confirmed orders), added once. */
    private static void seedWhatsapp(D d) {
        OffsetDateTime now = Py.now();
        for (D c : Disk.jsonOr(Disk.path("data/seed/whatsapp_clients.json")).ds("clients")) {
            if (find(d, "whatsapp", c.s("phone"), Workspace.SAMPLE) != null) continue;
            OffsetDateTime last = now.minusMinutes(c.i("minutes_ago"));
            List<D> msgs = new ArrayList<>();
            int n = c.l("messages").size();
            for (D m : c.ds("messages")) {
                D x = message(m.s("from"), m.s("text"), m.s("from").equals("me") ? "auto" : null);
                msgs.add(x.set("at", Py.iso(last.minusMinutes(2L * (n - 1 - msgs.size())))));
            }
            String tid = "T" + Py.hex(7), at = Py.iso(last);
            d.ll("threads").add(D.of("id", tid, "business_id", Workspace.SAMPLE, "channel", "whatsapp", "contact", D.of("handle", c.s("phone"), "name", c.s("name")), "unread", c.i("unread"),
                    "auto_reply", true, "synthetic", true, "messages", msgs, "updated_at", at));
            D o = c.d("order");
            if (!o.isEmpty()) {
                d.ll("orders").add(D.of("id", "O" + Py.hex(6), "status", o.s("status"), "created_at", at, "updated_at", at, "business_id", Workspace.SAMPLE, "thread_id", tid, "channel", "whatsapp",
                        "customer", c.s("name"), "phone", c.s("phone"), "items", o.l("items"), "total", o.s("total"), "fulfilment", o.s("fulfilment"), "when", o.s("when"), "notes", "",
                        "source", "auto-reply (sample chat)", "synthetic", true));
            }
        }
    }

    public static D load() {
        synchronized (Store.LOCK) {
            D d = Store.obj(Store.file("inbox.json"));
            if (d == null) d = fresh();
            if (!d.b("wa_sample_clients_v1")) {
                seedWhatsapp(d);
                save(d.set("wa_sample_clients_v1", true));
            }
            return d;
        }
    }

    private static void save(D d) {
        Store.write("inbox.json", d);
    }

    /** Runs a change on the inbox and saves it. */
    public static <T> T edit(Function<D, T> change) {
        synchronized (Store.LOCK) {
            D d = load();
            T out = change.apply(d);
            save(d);
            return out;
        }
    }

    private static D message(String from, String text, String by) {
        D m = D.of("id", "m" + Py.hex(6), "from", from, "text", cut(text.trim(), 2000), "at", Py.iso());
        if (by != null) m.put("by", by);
        return m;
    }

    private static D find(D d, String channel, String handle, String bid) {
        return d.ds("threads").stream().filter(t -> t.s("channel").equals(channel) && t.d("contact").s("handle").equals(handle) && t.s("business_id").equals(bid)).findFirst().orElse(null);
    }

    private static D threadIn(D d, String bid, String channel, D contact) {
        String handle = cut(contact.s("handle", contact.s("name", "unknown")), 80);
        D th = find(d, channel, handle, bid);
        if (th == null) {
            th = D.of("id", "T" + Py.hex(7), "business_id", bid, "channel", channel, "contact", D.of("handle", handle, "name", cut(contact.s("name", handle), 80)), "messages", new ArrayList<>(),
                    "unread", 0, "updated_at", Py.iso());
            d.ll("threads").add(th);
        }
        return th;
    }

    private static D byId(D d, String list, String id) {
        return d.ds(list).stream().filter(x -> x.s("id").equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown " + list.substring(0, list.length() - 1)));
    }

    private static void channel(String c) {
        if (!CHANNELS.contains(c)) throw new IllegalArgumentException("unknown channel");
    }

    private static void logLine(D d, String text) {
        d.ll("log").add(D.of("at", Py.iso(), "text", text));
        d.put("log", Py.last(d.l("log"), 300));
    }

    // ------------------------------------------------------------ chats
    public static D incoming(String channel, D contact, String text, String bid) {
        channel(channel);
        if (text.isBlank()) throw new IllegalArgumentException("empty message");
        return edit(d -> {
            D th = threadIn(d, bid, channel, contact);
            th.ll("messages").add(message("them", text, null));
            return th.set("unread", th.i("unread") + 1, "updated_at", Py.iso());
        });
    }

    /** Starts or continues a chat from the shop's side. */
    public static D outreach(String channel, D contact, String text, String bid, String by) {
        channel(channel);
        return edit(d -> {
            D th = threadIn(d, bid, channel, contact);
            th.ll("messages").add(message("me", text, by));
            return th.set("updated_at", Py.iso());
        });
    }

    public static D reply(String tid, String text, String by) {
        return edit(d -> {
            D th = byId(d, "threads", tid);
            th.ll("messages").add(message("me", text, by));
            if (!by.equals("auto")) th.remove("owner_needed");
            return th.set("updated_at", Py.iso());
        });
    }

    /** Auto-reply steps back: sends the fixed message and marks the chat for the owner, unless the chat moved on since lastId. */
    public static boolean handOver(String tid, String lastId, String text, D need) {
        return edit(d -> {
            D th = byId(d, "threads", tid);
            List<D> m = th.ds("messages");
            if (!th.b("auto_reply") || m.isEmpty() || !m.get(m.size() - 1).s("id").equals(lastId)) return false;
            th.ll("messages").add(message("me", text, "auto"));
            th.set("owner_needed", need, "updated_at", Py.iso());
            return true;
        });
    }

    public static D threads(String bid) {
        List<D> rows = new ArrayList<>(load().ds("threads"));
        rows.removeIf(t -> !bid.equals(Workspace.ALL) && !t.s("business_id").equals(bid));
        rows.sort(Comparator.comparing((D t) -> t.s("updated_at")).reversed());
        List<D> out = new ArrayList<>();
        D by = new D();
        for (String c : CHANNELS) by.put(c, rows.stream().filter(t -> t.s("channel").equals(c)).mapToInt(t -> t.i("unread")).sum());
        for (D t : rows) {
            D r = new D();
            for (String k : List.of("id", "business_id", "channel", "contact", "unread", "updated_at")) r.put(k, t.get(k));
            List<Object> m = t.l("messages");
            out.add(r.set("last", m.isEmpty() ? null : m.get(m.size() - 1), "auto_reply", t.b("auto_reply"), "owner_needed", t.get("owner_needed")));
        }
        return D.of("threads", out, "unread", rows.stream().mapToInt(t -> t.i("unread")).sum(), "by_channel", by);
    }

    /** One chat, or null. */
    public static D thread(String tid, boolean markRead) {
        synchronized (Store.LOCK) {
            D d = load(), th = d.ds("threads").stream().filter(t -> t.s("id").equals(tid)).findFirst().orElse(null);
            if (th != null && markRead && th.i("unread") > 0) {
                th.put("unread", 0);
                save(d);
            }
            return th;
        }
    }

    public static D threadFor(String channel, String handle, String bid) {
        return find(load(), channel, handle, bid);
    }

    public static D setAuto(String tid, boolean on) {
        return edit(d -> {
            D th = byId(d, "threads", tid);
            th.remove("owner_needed");  // the owner has seen the chat and decided who answers
            return th.set("auto_reply", on);
        });
    }

    public static void setDraft(String tid, Object draft) {
        edit(d -> byId(d, "threads", tid).set("order_draft", draft));
    }

    // ------------------------------------------------------------ orders
    /** One open order per conversation: a second one updates the first. */
    public static D addOrder(D o) {
        return edit(d -> {
            if (o.b("thread_id")) {
                for (D old : d.dds("orders")) {
                    if (!old.s("thread_id").equals(o.s("thread_id")) || !old.s("status").equals("pending")) continue;
                    o.forEach((k, v) -> {
                        if (Py.truthy(v) || v instanceof Number) old.put(k, v);
                    });
                    return old.set("updated_at", Py.iso());
                }
            }
            D n = D.of("id", "O" + Py.hex(6), "status", "pending", "created_at", Py.iso());
            n.putAll(o);
            d.ll("orders").add(n);
            logLine(d, "New pending order " + n.s("id") + " from " + n.s("customer") + " (" + n.s("channel") + ") — MYR " + n.s("total"));
            return n;
        });
    }

    /** status null lists every order. */
    public static List<D> orders(String bid, String status) {
        List<D> rows = new ArrayList<>(load().ds("orders"));
        rows.removeIf(o -> !bid.equals(Workspace.ALL) && !o.s("business_id").equals(bid) || status != null && !o.s("status").equals(status));
        rows.sort(Comparator.comparing(o -> o.s("when_sort", o.s("created_at"))));
        return rows;
    }

    public static D setOrderStatus(String oid, String status) {
        return edit(d -> byId(d, "orders", oid).set("status", List.of("pending", "done", "cancelled").contains(status) ? status : "pending", "updated_at", Py.iso()));
    }

    // ------------------------------------------------------------ recruiting
    public static int addCandidates(List<D> cands) {
        return edit(d -> {
            int n = 0;
            for (D c : Py.first(cands, 200)) {
                if (!c.b("handle")) continue;
                D x = new D();
                for (String k : List.of("handle", "name", "headline", "skills", "availability", "location", "expected_pay", "certs", "profile_url", "about")) x.put(k, c.get(k));
                d.ds("candidates").removeIf(o -> o.s("handle").equals(c.s("handle")));
                d.ll("candidates").add(x.set("source", c.s("source").equals("Easy Apply") ? "Easy Apply" : "demo LinkedIn"));
                n++;
            }
            return n;
        });
    }

    /** A fixed, explainable score out of 100. */
    static D score(D job, D c) {
        List<String> want = job.strs("skills").stream().map(s -> s.trim().toLowerCase(Locale.ROOT)).filter(s -> !s.isEmpty()).toList(),
                have = c.strs("skills").stream().map(s -> s.toLowerCase(Locale.ROOT)).toList(), days = job.strs("days"), avail = c.strs("availability"),
                certs = c.strs("certs").stream().map(s -> s.toLowerCase(Locale.ROOT)).toList();
        List<String> hit = want.stream().filter(s -> have.stream().anyMatch(h -> h.contains(s) || s.contains(h))).toList(), dhit = days.stream().filter(avail::contains).toList();
        long skill = want.isEmpty() ? 20 : Py.round(40.0 * hit.size() / want.size()), day = days.isEmpty() ? 12 : Py.round(25.0 * dhit.size() / days.size());
        double lo = job.f("pay_min"), hi = job.b("pay_max") ? job.f("pay_max") : 999, pay = Py.num(c.get("expected_pay"), Double.NaN);
        int p = pay >= lo && pay <= hi ? 15 : pay <= hi + 2 ? 7 : 0;
        String loc = c.s("location").toLowerCase(Locale.ROOT);
        boolean near = false;
        for (String w : job.s("area").toLowerCase(Locale.ROOT).split("[ ,]+")) near |= w.length() > 3 && loc.contains(w);
        int l = near ? 10 : loc.contains("kuala lumpur") || loc.contains("selangor") ? 5 : 0, cert = (certs.contains("food handler") ? 5 : 0) + (certs.contains("typhoid") ? 5 : 0);
        return D.of("score", skill + day + p + l + cert, "why", List.of(
                "skills " + hit.size() + "/" + want.size() + " (" + Py.or(String.join(", ", hit), "none") + ") → " + skill + "/40",
                "available on " + Py.or(String.join(", ", dhit), "none of your days") + " → " + day + "/25",
                "expects MYR " + Py.str(c.get("expected_pay")) + "/h vs your MYR " + Py.fx(lo, 0) + "–" + Py.fx(hi, 0) + " → " + p + "/15",
                "location " + c.s("location") + " → " + l + "/10", "food handler/typhoid: " + Py.or(String.join(", ", certs), "none yet") + " → " + cert + "/10"));
    }

    public static D saveJob(D in) {
        D job = D.of("id", in.s("id", "J" + Py.hex(5)), "business_id", in.s("business_id", Workspace.SAMPLE), "title", cut(in.s("title", "Part-time helper"), 80),
                "skills", Settings.tags(in.l("skills"), 60, 12), "days", in.strs("days").stream().filter(DAYS::contains).toList(), "pay_min", in.b("pay_min") ? in.f("pay_min") : 12,
                "pay_max", in.b("pay_max") ? in.f("pay_max") : 15, "area", cut(in.s("area"), 120), "min_score", in.b("min_score") ? in.i("min_score") : 60,
                "active", Py.truthy(in.get("active", true)), "created_at", in.s("created_at", Py.iso()), "last_scan", null);
        edit(d -> {
            d.ds("jobs").removeIf(j -> j.s("id").equals(job.s("id")));
            d.ll("jobs").add(job);
            logLine(d, "Recruiting: searching for '" + job.s("title") + "'");
            return null;
        });
        scan();
        return job;
    }

    /** Re-scores all candidates for every active job; returns the new matches. */
    public static List<D> scan() {
        return edit(d -> {
            List<D> fresh = new ArrayList<>();
            for (D job : d.ds("jobs")) {
                if (!job.b("active")) continue;
                for (D c : d.ds("candidates")) {
                    D sc = score(job, c), m = d.ds("matches").stream().filter(x -> x.s("job_id").equals(job.s("id")) && x.s("handle").equals(c.s("handle"))).findFirst().orElse(null);
                    if (sc.i("score") >= job.i("min_score", 60)) {
                        if (m == null) {
                            m = D.of("job_id", job.s("id"), "handle", c.s("handle"), "found_at", Py.iso(), "status", "new");
                            d.ll("matches").add(m);
                            fresh.add(m);
                            logLine(d, "Recruiting: new match " + c.s("name") + " (" + sc.s("score") + "/100) for " + job.s("title"));
                        }
                        m.putAll(sc);
                    } else if (m != null && m.s("status").equals("new")) d.l("matches").remove(m);
                }
                job.put("last_scan", Py.iso());
            }
            return fresh;
        });
    }

    public static D recruiting(String bid) {
        D d = load();
        List<D> jobs = d.ds("jobs").stream().filter(j -> bid.equals(Workspace.ALL) || j.s("business_id").equals(bid)).toList(), matches = new ArrayList<>();
        for (D m : d.ds("matches")) {
            if (jobs.stream().noneMatch(j -> j.s("id").equals(m.s("job_id")))) continue;
            matches.add(m.with("candidate", d.ds("candidates").stream().filter(c -> c.s("handle").equals(m.s("handle"))).findFirst().orElse(new D())));
        }
        matches.sort(Comparator.comparing(m -> -m.i("score")));
        TreeSet<String> sources = new TreeSet<>();
        for (D c : d.ds("candidates")) sources.add(c.s("source"));
        return D.of("jobs", jobs, "matches", matches, "candidates_seen", d.l("candidates").size(), "sources", sources, "remote", false);
    }

    public static D contactCandidate(String jobId, String handle, String text, String bid) {
        return edit(d -> {
            D c = d.ds("candidates").stream().filter(x -> x.s("handle").equals(handle)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown candidate"));
            D th = threadIn(d, bid, "linkedin", D.of("handle", handle, "name", c.s("name")));
            th.ll("messages").add(message("me", text, "owner"));
            for (D m : d.ds("matches")) if (m.s("job_id").equals(jobId) && m.s("handle").equals(handle)) m.set("status", "contacted", "thread_id", th.s("id"));
            return th.set("updated_at", Py.iso());
        });
    }
}
