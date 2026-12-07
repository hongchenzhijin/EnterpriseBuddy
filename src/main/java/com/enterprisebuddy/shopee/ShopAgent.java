package com.enterprisebuddy.shopee;

import com.enterprisebuddy.shopee.Sim.ShopeeError;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.enterprisebuddy.shopee.Modules.rm;

/**
 * The Shopee agent's approval queue. Nothing is written to the shop until the owner approves a proposal (or sets that action type to
 * auto). On approval the action is re-checked against live data, executed, read back to verify, and logged. Settings, proposals and
 * the log live in data/shopee/agent.json.
 */
public final class ShopAgent {
    private ShopAgent() {}

    private static final String SOURCE = "enterprise_buddy_agent";
    private static final Map<String, List<String>> EDITABLE = Map.of("send_chat_message", List.of("text"), "reply_comment", List.of("comment"), "update_item", List.of("item_name", "description"),
            "offer_partial_refund", List.of("amount"), "update_price", List.of("price"), "update_stock", List.of("add"), "dispute_return", List.of("reason"));
    private static final Space.Own<Map<String, D>> CACHE = new Space.Own<>(ConcurrentHashMap::new);

    private static double time() {
        return System.currentTimeMillis() / 1000.0;
    }

    // ------------------------------------------------------------ store
    private static D load() {
        D d = Disk.jsonOr(Disk.path("data/shopee/agent.json")), s = d.dd("settings"), policy = new D();
        for (String k : List.of("ship_orders", "handle_buyer_cancellation", "update_price", "update_stock", "update_item", "boost_item", "unlist_item", "send_chat_message", "reply_comment", "accept_return", "offer_partial_refund",
                "dispute_return")) policy.put(k, "approval");
        D th = D.of("ship_deadline_hours", 24, "stuck_tracking_hours", 48, "target_margin", 0.25, "min_margin", 0.1, "sales_drop_pct", 30, "conversion_drop_pct", 30, "rating_drop", 0.3, "max_price_change_pct", 20);
        policy.putAll(s.d("policy"));
        th.putAll(s.d("thresholds"));
        s.set("policy", policy, "lead_time_days", s.i("lead_time_days", 7), "thresholds", th);
        d.ll("proposals");
        d.ll("log");
        d.dd("rejected");
        return d;
    }

    private static void save(D d) {
        double old = time() - 14 * Sim.DAY;
        List<D> keep = d.ds("proposals").stream().filter(p -> p.s("status").equals("pending") || p.f("updated_at") > old).toList();
        d.set("proposals", Py.last(keep, 600), "log", Py.last(d.ds("log"), 400));
        Disk.write(Disk.path("data/shopee/agent.json"), Json.pretty(d));
    }

    private static void log(D d, String kind, String text, String by) {
        d.ll("log").add(D.of("ts", time(), "sim_ts", Sim.now(), "kind", kind, "text", text, "by", by));
    }

    public static synchronized D settings() {
        return load().d("settings");
    }

    public static synchronized D updateSettings(D patch) {
        D d = load(), s = d.d("settings"), policy = patch.d("policy"), th = patch.d("thresholds");
        if (patch.get("lead_time_days") != null) s.put("lead_time_days", Math.max(1, Math.min(60, Py.intg(patch.get("lead_time_days")))));
        for (String k : policy.keySet()) if (s.d("policy").containsKey(k) && List.of("approval", "auto", "disabled").contains(policy.s(k))) s.d("policy").put(k, policy.s(k));
        for (String k : th.keySet()) if (s.d("thresholds").containsKey(k)) s.d("thresholds").put(k, Py.flt(th.get(k)));
        save(d);
        return s;
    }

    // ------------------------------------------------------------ proposals
    /**
     * Dedupes by key, refreshes pending ones (never overwriting the owner's edits), expires what the module no longer emits, and
     * respects rejections for the rest of the simulated day.
     */
    private static void sync(String module, List<D> drafts) {
        List<String> auto = new ArrayList<>();
        synchronized (ShopAgent.class) {
            D d = load(), policy = d.d("settings").d("policy");
            String day = Sim.dateKey(Sim.now());
            Set<String> keys = new HashSet<>();
            for (D dr : drafts) {
                String k = dr.s("dedupe_key"), mode = policy.s(dr.s("action_type"));
                keys.add(k);
                if (d.d("rejected").s(k).equals(day) || mode.equals("disabled")) continue;
                List<D> same = d.ds("proposals").stream().filter(p -> p.s("dedupe_key").equals(k)).toList();
                D cur = same.stream().filter(p -> p.s("status").equals("pending")).findFirst().orElse(null);
                if (cur != null) {
                    D params = new D(dr.d("params"));
                    for (String f : cur.strs("edited_fields")) if (cur.d("params").containsKey(f)) params.put(f, cur.d("params").get(f));
                    for (String f : List.of("title", "target", "expected_impact", "rationale", "evidence", "risk", "drafted_by", "sensitive")) cur.put(f, dr.get(f));
                    cur.set("params", params, "updated_at", time());
                } else if (same.stream().noneMatch(p -> List.of("executed", "running").contains(p.s("status")) && p.f("updated_at") > time() - 600)) {
                    cur = dr.with("id", "SP" + Py.hex(8), "module", module, "status", "pending", "created_at", time(), "updated_at", time(), "sim_created", Sim.now(), "edited_fields", new ArrayList<>());
                    d.ll("proposals").add(cur);
                }
                if (cur != null && mode.equals("auto") && !cur.b("sensitive")) auto.add(cur.s("id"));
            }
            for (D p : d.ds("proposals")) {
                if (p.s("module").equals(module) && p.s("status").equals("pending") && !keys.contains(p.s("dedupe_key")))
                    p.set("status", "expired", "updated_at", time(), "result", "No longer needed — the situation changed.");
            }
            save(d);
        }
        for (String id : auto) decide(id, true, new D(), "auto policy");
    }

    /** status and module may be null for any. Pending ones come first, then the newest. */
    public static List<D> proposals(String status, String module) {
        List<D> out;
        synchronized (ShopAgent.class) {
            out = new ArrayList<>(load().ds("proposals"));
        }
        out.removeIf(p -> status != null && !p.s("status").equals(status) || module != null && !p.s("module").equals(module));
        out.sort(Comparator.comparing((D p) -> !p.s("status").equals("pending")).thenComparing(p -> -p.f("updated_at")));
        return out;
    }

    private static boolean orderIs(String sn, String status) {
        D o = Sim.order(sn);
        return o != null && o.s("order_status").equals(status);
    }

    /** Why the action no longer makes sense, or null. */
    private static String stale(String type, D p) {
        switch (type) {
            case "ship_orders" -> {
                List<String> ok = p.strs("order_sn_list").stream().filter(sn -> orderIs(sn, "READY_TO_SHIP")).toList();
                if (ok.isEmpty()) return "None of these orders are ready to ship any more.";
                p.put("order_sn_list", ok);
            }
            case "handle_buyer_cancellation" -> {
                if (!orderIs(p.s("order_sn"), "IN_CANCEL")) return "The cancellation request is no longer pending.";
            }
            case "reply_comment" -> {
                if (Sim.count("comments WHERE comment_id = ? AND reply IS NULL", p.lng("comment_id")) == 0) return "This review already has a reply.";
            }
            case "accept_return", "offer_partial_refund" -> {
                D r = Sim.returnOf(p.s("return_sn"));
                if (r == null || !r.s("status").equals("REQUESTED")) return "The return request is no longer open.";
            }
            case "send_chat_message" -> {
                if (!p.b("conversation_id")) return null;
                long cid = p.lng("conversation_id"), answered = p.lng("reply_to_message_id");
                boolean newer = answered > 0 && Sim.count("messages WHERE conversation_id = ? AND sender = 'buyer' AND message_id > ?", cid, answered) > 0;
                if (newer || Sim.count("conversations WHERE conversation_id = ? AND awaiting_reply = 1", cid) == 0) return "The conversation moved on (already answered or new messages) — the draft is stale.";
            }
            default -> { }
        }
        return null;
    }

    private record Outcome(String text, boolean ok) {}

    private static Outcome execute(String type, D p) {
        long id = p.lng("item_id");
        String sn = p.s("return_sn");
        switch (type) {
            case "ship_orders" -> {
                List<String> sns = p.strs("order_sn_list"), bad = new ArrayList<>();
                for (String o : sns) {
                    Sim.ship(o, SOURCE, "pickup");
                    if (!orderIs(o, "PROCESSED")) bad.add(o);
                }
                return new Outcome("Arranged " + sns.size() + " shipment(s); tracking numbers assigned." + (bad.isEmpty() ? "" : " Not verified: " + String.join(", ", bad)), bad.isEmpty());
            }
            case "handle_buyer_cancellation" -> {
                String st = Sim.handleCancellation(p.s("order_sn"), p.s("operation", "ACCEPT"), SOURCE);
                return new Outcome("Order " + p.s("order_sn") + " is now " + st + ".", List.of("CANCELLED", "READY_TO_SHIP").contains(st));
            }
            case "update_price" -> {
                Sim.updatePrice(id, p.ds("price_list"), SOURCE);
                Map<Long, Double> live = Sim.models(id).stream().collect(Collectors.toMap(m -> m.lng("model_id"), m -> m.f("price")));
                return new Outcome("Prices now " + p.ds("price_list").stream().limit(4).map(x -> rm(live.get(x.lng("model_id")))).collect(Collectors.joining(", ")) + ".",
                        p.ds("price_list").stream().allMatch(x -> Math.abs(live.get(x.lng("model_id")) - x.f("original_price")) < 0.011));
            }
            case "update_stock" -> {
                int before = Sim.models(id).stream().mapToInt(m -> m.i("stock")).sum(), add = p.ds("stock_list").stream().mapToInt(x -> x.i("add")).sum();
                Sim.updateStock(id, p.ds("stock_list").stream().map(x -> D.of("model_id", x.get("model_id"), "add", x.i("add"))).toList(), SOURCE);
                return new Outcome("Added " + add + " units.", Sim.models(id).stream().mapToInt(m -> m.i("stock")).sum() == before + add);
            }
            case "update_item" -> {
                Sim.updateItem(id, D.of("item_name", p.get("item_name"), "description", p.get("description")), SOURCE);
                D it = Sim.item(id);
                return new Outcome("Listing updated.", (!p.b("item_name") || it.s("item_name").equals(p.s("item_name").trim())) && (!p.b("description") || it.s("description").equals(p.s("description").trim())));
            }
            case "unlist_item" -> {
                Sim.updateItem(id, D.of("item_status", "UNLIST"), SOURCE);
                return new Outcome("Listing paused.", Sim.item(id).s("item_status").equals("UNLIST"));
            }
            case "boost_item" -> {
                for (Object i : p.l("item_id_list")) Sim.boost(Py.lng(i), SOURCE);
                return new Outcome("Boost started for 4 hours.", p.l("item_id_list").stream().allMatch(i -> Sim.item(Py.lng(i)).lng("boost_until") > Sim.now()));
            }
            case "send_chat_message" -> {
                long mid = p.b("conversation_id") ? Sim.sellerSend(p.lng("conversation_id"), p.s("text"), SOURCE) : Sim.messageBuyer(p.lng("to_id"), p.s("text"), SOURCE);
                return new Outcome("Message sent.", Sim.count("messages WHERE message_id = ?", mid) == 1);
            }
            case "reply_comment" -> {
                Sim.replyComment(p.lng("comment_id"), p.s("comment"), SOURCE);
                return new Outcome("Reply posted.", Sim.count("comments WHERE comment_id = ? AND reply IS NOT NULL", p.lng("comment_id")) == 1);
            }
            case "accept_return" -> {
                D r = Sim.acceptReturn(sn, SOURCE);
                return new Outcome("Refund " + rm(r.f("refund_amount")) + " approved.", Sim.returnOf(sn).s("status").equals("REFUND_PAID"));
            }
            case "offer_partial_refund" -> {
                Sim.offerRefund(sn, p.f("amount"), SOURCE);
                return new Outcome("Partial refund " + rm(p.f("amount")) + " offered.", Sim.returnOf(sn).s("status").equals("PROCESSING"));
            }
            case "dispute_return" -> {
                Sim.disputeReturn(sn, p.s("reason", "Item was sent in good condition"), SOURCE);
                return new Outcome("Dispute raised with Shopee.", Sim.returnOf(sn).s("status").equals("JUDGING"));
            }
            default -> throw new IllegalArgumentException("unknown action " + type);
        }
    }

    private static D pending(D d, String id) {
        D p = d.ds("proposals").stream().filter(x -> x.s("id").equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("unknown proposal"));
        if (!p.s("status").equals("pending")) throw new IllegalArgumentException("this proposal is already " + p.s("status"));
        return p;
    }

    private static void edit(D proposal, D params, D edits) {
        for (String f : EDITABLE.getOrDefault(proposal.s("action_type"), List.of())) {
            Object v = edits.get(f);
            if (v == null || "".equals(v)) continue;
            if (f.equals("price")) for (D x : params.ds("price_list")) x.put("original_price", Py.flt(v));
            else if (f.equals("add")) for (D x : params.ds("stock_list")) x.put("add", Py.intg(v));
            else params.put(f, v);
            proposal.ll("edited_fields").add(f);
        }
    }

    /** Approves (and executes) or rejects a pending proposal; returns it updated. */
    public static D decide(String id, boolean approve, D edits, String by) {
        String type;
        D params;
        synchronized (ShopAgent.class) {
            D d = load(), p = pending(d, id);
            if (!approve) {
                p.set("status", "rejected", "updated_at", time(), "decided_by", by);
                d.d("rejected").put(p.s("dedupe_key"), Sim.dateKey(Sim.now()));
                log(d, "reject", "Rejected: " + p.s("title"), by);
                save(d);
                return p;
            }
            type = p.s("action_type");
            if (d.d("settings").d("policy").s(type).equals("disabled")) throw new IllegalArgumentException("this action type is disabled in the Shopee agent settings");
            params = Json.obj(Json.dumps(p.d("params")));
            edit(p, params, edits);
            p.set("params", params, "status", "running", "updated_at", time());
            save(d);
        }
        String status = "failed";
        Outcome out;
        try {
            out = Sim.consistent(() -> {
                String why = stale(type, params);
                return why == null ? execute(type, params) : new Outcome("\0" + why, false);
            });
            if (out.text.startsWith("\0")) {
                status = "expired";
                out = new Outcome(out.text.substring(1), false);
            } else if (out.ok) status = "executed";
        } catch (ShopeeError e) {
            out = new Outcome("Shopee rejected it: " + e.getMessage(), false);
        } catch (RuntimeException e) {
            out = new Outcome("Error: " + Py.msg(e), false);
        }
        synchronized (ShopAgent.class) {
            D d = load(), p = d.ds("proposals").stream().filter(x -> x.s("id").equals(id)).findFirst().orElseThrow();
            p.set("status", status, "result", out.text, "verified", out.ok, "updated_at", time(), "decided_by", by, "params", params);
            log(d, status, p.s("title") + " — " + out.text, by);
            save(d);
            return p;
        }
    }

    // ------------------------------------------------------------ running the modules
    private static D run(String module, ShopData data) {
        Modules.Result r = Modules.run(module, data, settings());
        sync(module, r.proposals());
        CACHE.get().put(module, r.report());
        return r.report();
    }

    public static D runModule(String module) {
        D rep = run(module, ShopData.load());
        return rep.with("pending", proposals("pending", module));
    }

    public static void runAll() {
        ShopData data = ShopData.load();
        for (D m : Modules.LIST) run(m.s("id"), data);
    }

    public static boolean isModule(String id) {
        return Modules.LIST.stream().anyMatch(m -> m.s("id").equals(id));
    }

    public static D overview() {
        List<D> pend = proposals("pending", null), log;
        synchronized (ShopAgent.class) {
            log = new ArrayList<>(Py.last(load().ds("log"), 40));
        }
        Collections.reverse(log);
        return D.of("shop", Sim.shopInfo(), "performance", Sim.performance(), "sim", Sim.state(), "modules", Modules.LIST.stream().map(m -> m.with("pending", pend.stream().filter(p -> p.s("module").equals(m.s("id"))).count(),
                "headline", CACHE.get().getOrDefault(m.s("id"), new D()).s("headline"))).toList(), "pending", pend.size(), "sensitive", pend.stream().filter(p -> p.b("sensitive")).count(), "log", log);
    }

    /** Plain-text report for the chat agent. module may be null for all. */
    public static String brief(String module) {
        ShopData data = ShopData.load();
        D perf = data.perf;
        List<String> out = new ArrayList<>(List.of("Shopee shop UrbanNest Lifestyle — simulated time " + Sim.stamp(data.now, "EEE dd MMM HH:mm") + ". Rating " + perf.s("shop_rating") + "★, chat response " + perf.s("chat_response_rate")
                + "%, late shipment " + perf.s("late_shipment_rate") + "%, preparation " + perf.s("preparation_time_days") + " days."));
        for (D m : Modules.LIST) {
            if (module != null && !module.equals(m.s("id"))) continue;
            D rep = run(m.s("id"), data);
            out.add("\n## " + rep.s("title") + " — " + rep.s("headline") + "\n" + rep.s("summary"));
            for (D k : rep.ds("kpis")) out.add("- " + k.s("label") + ": " + k.s("value"));
            for (D f : Py.first(rep.ds("findings"), 6)) out.add("- [" + f.s("severity") + "] " + f.s("title") + " — " + f.s("detail"));
        }
        List<D> pend = proposals("pending", module);
        if (!pend.isEmpty()) out.add("\nPending proposals the owner can approve (use `shopee-approve <id>` as execute_command):");
        for (D p : Py.first(pend, 15)) out.add("- " + p.s("id") + " [" + p.s("module") + (p.b("sensitive") ? ", sensitive" : "") + "] " + p.s("title") + " — " + Py.cut(p.s("expected_impact"), 160));
        out.add("[evidence] data/shopee/shopee.db");
        return String.join("\n", out);
    }
}
