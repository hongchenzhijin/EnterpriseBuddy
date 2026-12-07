package com.enterprisebuddy.console;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import static com.enterprisebuddy.util.Py.cut;

/**
 * Repetitive tasks. Each card has an editable prompt and is either AI-automated (run by the agent with read-only tools, three at
 * a time) or manual. Once a day the cards plus the business's state become today's concrete checklist.
 */
public final class Tasks {
    private Tasks() {}

    private static final ExecutorService POOL = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "tasks");
        t.setDaemon(true);
        return t;
    });
    private static final String FILE = "tasks.json";

    private static final String[][] COMMON = {
            {"Daily sales & cash summary", "Give me today's short sales summary from my latest brief: revenue, best and worst seller, gross margin, and anything unusual.", "ai"},
            {"Low stock check", "Which ingredients and products are running low or below my low level? Use the inventory app data and the stock command. List what to reorder first.", "ai"},
            {"Unanswered customer messages", "Read data/workspace/inbox.json. List customer messages that still need a reply (last message from the customer), oldest first, with a one-line suggested reply using menu prices only.", "ai"},
            {"Supplier price watch", "Run the prices command and tell me which of my ingredients got cheaper or dearer and what that means for my costs. One bullet per change.", "ai"},
            {"Profit report", "Write my profit report from the latest brief and data/output/business_snapshot.json (period totals and per-product figures): revenue, cost of goods, gross profit and margin, top and bottom product by profit, and one action for next week. Do not add up sales rows yourself.", "ai"},
            {"Plan this week's social posts", "Suggest 3 social posts for this week (what to show, which day, which product) based on what is overstocked or selling slowly. Drafts only.", "ai"},
            {"Pay suppliers and bills", "Pay any approved purchase orders and unpaid expenses yourself (Enterprise Buddy never pays).", "manual"},
            {"Recount stock", "Count ingredients and products and update the counts in Automations → Ingredients.", "manual"}};
    private static final String[][] STUDENT = {
            {"Fit selling around my classes", "I am a student. Suggest a selling schedule for this week that avoids lecture and exam times and keeps prep under 1 hour a day. If you do not know my timetable, give a template and tell me what to fill in.", "ai"},
            {"Study-business balance check", "Block study hours before tests and assignments; skip selling on exam days.", "manual"}};
    private static final String[][] SMALL = {
            {"Monthly cash-flow check", "Check my recorded expenses (paid / unpaid) against revenue and tell me if cash will be tight this month. Use toolkit numbers only.", "ai"},
            {"Staff roster", "Confirm helper shifts for the week and food-handler certificates.", "manual"}};

    private static D load() {
        return Store.objOr(Store.file(FILE));
    }

    private static <T> T edit(Function<D, T> change) {
        synchronized (Store.LOCK) {
            D d = load();
            T out = change.apply(d);
            Store.write(FILE, d);
            return out;
        }
    }

    private static D card(String title, String prompt, String mode) {
        return D.of("id", "K" + Py.hex(6), "title", title, "prompt", prompt, "mode", mode, "status", "idle", "result", "", "last_run", null);
    }

    /** The cards of a business; the student / small-business ones join once the owner has said which they are. */
    public static List<D> tasks(String bid, String ownerType) {
        return edit(d -> {
            if (d.get(bid) == null) for (String[] t : COMMON) d.ll(bid).add(card(t[0], t[1], t[2]));
            if (!ownerType.isEmpty() && !d.dd("_typed").s(bid).equals(ownerType)) {
                for (String[] t : ownerType.equals("student") ? STUDENT : SMALL) if (d.ds(bid).stream().noneMatch(x -> x.s("title").equals(t[0]))) d.ll(bid).add(card(t[0], t[1], t[2]));
                d.d("_typed").put(bid, ownerType);
            }
            return d.ds(bid);
        });
    }

    public static D upsert(String bid, D in) {
        return edit(d -> {
            String mode = List.of("ai", "manual").contains(in.s("mode")) ? in.s("mode") : null;
            D t = d.dds(bid).stream().filter(x -> x.s("id").equals(in.s("id"))).findFirst().orElse(null);
            if (t == null) {
                t = card(cut(in.s("title", "New task"), 80), cut(in.s("prompt"), 1500), mode == null ? "ai" : mode);
                d.ll(bid).add(t);
                return t;
            }
            if (in.get("title") != null) t.put("title", cut(in.s("title"), 80));
            if (in.get("prompt") != null) t.put("prompt", cut(in.s("prompt"), 1500));
            if (mode != null) t.put("mode", mode);
            if (List.of("idle", "done").contains(in.s("status"))) {
                t.put("status", in.s("status"));
                if (in.s("status").equals("done") && t.s("mode").equals("manual")) t.put("last_run", Py.iso());
            }
            return t;
        });
    }

    public static void delete(String bid, String id) {
        edit(d -> d.dds(bid).removeIf(x -> x.s("id").equals(id)));
    }

    private static void set(String bid, String id, Object... kv) {
        edit(d -> {
            for (D t : d.ds(bid)) if (t.s("id").equals(id)) t.set(kv);
            return null;
        });
    }

    public record Result(boolean ok, String text) {}

    /** Queues the AI cards among ids; returns how many. */
    public static int run(String bid, List<String> ids, Function<D, Result> runner) {
        List<D> rows = load().ds(bid).stream().filter(t -> ids.contains(t.s("id")) && t.s("mode").equals("ai") && !List.of("running", "queued").contains(t.s("status"))).toList();
        for (D t : rows) {
            String id = t.s("id");
            set(bid, id, "status", "queued", "result", "");
            POOL.execute(Space.carry(() -> {
                set(bid, id, "status", "running");
                Result r;
                try {
                    r = runner.apply(t);
                } catch (RuntimeException e) {
                    r = new Result(false, "Failed: " + Py.msg(e));
                }
                set(bid, id, "status", r.ok ? "done" : "error", "result", r.text, "last_run", Py.iso());
            }));
        }
        return rows.size();
    }

    /** After a restart nothing is running any more. */
    public static void recover() {
        edit(d -> {
            for (String k : d.keySet()) {
                if (d.get(k) instanceof List) for (D t : d.ds(k)) if (List.of("running", "queued").contains(t.s("status"))) t.put("status", "idle");
            }
            D daily = d.d("_daily");
            for (String b : daily.keySet()) if (daily.d(b).s("status").equals("running")) daily.d(b).put("status", "idle");
            return null;
        });
    }

    // ------------------------------------------------------------ daily list
    private static D blank() {
        return D.of("date", null, "status", "idle", "items", new ArrayList<>());
    }

    public static D daily(String bid) {
        D d = load().d("_daily").d(bid);
        return d.isEmpty() ? blank() : d;
    }

    private static void setDaily(String bid, Object... kv) {
        edit(d -> {
            D all = d.dd("_daily");
            if (all.get(bid) == null) all.put(bid, blank());
            return all.d(bid).set(kv);
        });
    }

    /** Starts writing today's list in the background; runner gets the previous list. False when already running. */
    public static boolean generateDaily(String bid, Function<D, List<D>> runner) {
        D cur;
        synchronized (Store.LOCK) {
            cur = daily(bid);
            if (cur.s("status").equals("running")) return false;
            setDaily(bid, "status", "running", "error", "");
        }
        POOL.execute(Space.carry(() -> {
            try {
                List<D> rows = new ArrayList<>();
                for (D t : runner.apply(cur)) {
                    if (!t.b("title") || rows.size() >= 12) continue;
                    rows.add(D.of("id", "Y" + Py.hex(6), "title", cut(t.s("title"), 160), "detail", cut(t.s("detail"), 400), "routine", cut(t.s("routine"), 80),
                            "priority", t.s("priority").equals("high") ? "high" : "normal", "ask", cut(t.s("ask"), 400), "done", false));
                }
                if (rows.isEmpty()) throw new IllegalStateException("The agent returned no tasks — press Regenerate to try again.");
                setDaily(bid, "status", "done", "date", Py.today(), "items", rows, "generated_at", Py.iso(), "error", "");
            } catch (RuntimeException e) {
                setDaily(bid, "status", "error", "error", cut(Py.msg(e), 300), "failed_on", Py.today());
            }
        }));
        return true;
    }

    public static void toggleDaily(String bid, String itemId, boolean done) {
        edit(d -> {
            for (D t : d.d("_daily").d(bid).ds("items")) if (t.s("id").equals(itemId)) t.put("done", done);
            return null;
        });
    }
}
