package com.enterprisebuddy.server;

import com.enterprisebuddy.agent.Assistant;
import com.enterprisebuddy.agent.Ilmu;
import com.enterprisebuddy.agent.Run;
import com.enterprisebuddy.agent.Runs;
import com.enterprisebuddy.console.AppData;
import com.enterprisebuddy.console.Automations;
import com.enterprisebuddy.console.Dashboard;
import com.enterprisebuddy.console.Inbox;
import com.enterprisebuddy.console.Money;
import com.enterprisebuddy.console.Settings;
import com.enterprisebuddy.console.Social;
import com.enterprisebuddy.console.Store;
import com.enterprisebuddy.console.Tasks;
import com.enterprisebuddy.console.Workspace;
import com.enterprisebuddy.shopee.ShopAgent;
import com.enterprisebuddy.shopee.ShopApi;
import com.enterprisebuddy.toolkit.Places;
import com.enterprisebuddy.toolkit.Toolkit;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.io.IOException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.cut;
import static com.enterprisebuddy.util.Py.f2;

/** Every /api route the pages use. A route returns the JSON to send; a problem is thrown and becomes {"error": ...}. */
final class Routes {
    private Routes() {}

    /** JSON with a status other than 200. */
    record Reply(Object body, int status) {}

    private static Reply error(int status, String why) {
        return new Reply(D.of("error", why), status);
    }

    /** 404 when there is nothing to show. */
    private static Object found(Object v, String what) {
        return v == null ? error(404, "unknown " + what) : v;
    }

    private static void needAi() {
        if (!Ilmu.ready()) throw new IllegalStateException(Ilmu.NOT_READY);
    }

    private static Object result(D out, int failStatus) {
        return out.b("error") ? new Reply(out, failStatus) : out;
    }

    private static Object done(D r) {
        return r.b("ok") ? r : new Reply(r, 400);
    }

    private static Path choices() {
        return Disk.path("data/output/supplier_order_choices.json");
    }

    // ------------------------------------------------------------ GET
    static Object get(String path, D q) throws IOException {
        String bid = q.s("business_id", Workspace.SAMPLE);
        boolean all = bid.equals(Workspace.ALL);
        switch (path) {
            case "/api/status": {
                List<Run> live = Runs.live();
                Run first = live.isEmpty() ? null : live.get(0);
                return D.of("cli", Ilmu.ready(), "model", Ilmu.MODEL, "busy", first == null ? null : first.id(), "elapsed_s", first == null || !first.b("started_ms") ? null : (System.currentTimeMillis() - first.lng("started_ms")) / 1000,
                        "active", live.stream().map(Run::id).toList(), "running", live.stream().filter(r -> !r.b("queued")).count(), "queued", live.stream().filter(r -> r.b("queued")).count(), "max_parallel", Runs.MAX_PARALLEL);
            }
            case "/api/businesses": return D.of("businesses", Workspace.businesses().stream().map(Views::overview).toList());
            case "/api/inbox": {
                D out = Inbox.threads(bid);
                out.ds("threads").forEach(t -> t.put("auto_state", Assistant.autoState(t.s("id"))));
                return out;
            }
            case "/api/tasks": return D.of("tasks", Tasks.tasks(bid, Workspace.biz(bid).s("owner_type")));
            case "/api/settings": return D.of("app", Settings.app(), "connections", all ? List.of() : Settings.connections(bid), "shop_menu", all ? List.of() : Settings.shopMenu(bid), "business_id", bid);
            case "/api/shop/info": {
                D b = Workspace.business(bid);
                if (b == null) return error(404, "unknown shop");
                return D.of("business", Views.pick(b, "id", "name", "emoji", "type", "area"), "open", Settings.connected(bid, "shop"), "menu", Settings.shopMenu(bid).stream().map(m -> Views.pick(m, "item", "price", "note")).toList(),
                        "shops", Workspace.businesses().stream().map(x -> D.of("id", x.s("id"), "name", x.s("name"), "emoji", x.s("emoji"))).toList());
            }
            case "/api/sales": return D.of("sales", Settings.sales(bid));
            case "/api/money": return Money.ledger(bid);
            case "/api/alerts": return D.of("alerts", Views.alerts(bid));
            case "/api/whatsapp/chats": return Views.whatsappChats(bid);
            case "/api/autopost": {
                if (!all) Social.ensurePlan(bid);
                return Automations.autopost(bid).with("plan", Py.last(Social.plan(bid).stream().filter(s -> !s.s("status").equals("posted") || s.s("posted_at").compareTo(Py.today()) >= 0).toList(), 12), "events", Social.events(bid));
            }
            case "/api/calendar": return D.of("events", Social.calendar(bid));
            case "/api/suggestions":
                try {
                    return D.of("suggestions", AppData.suggestions(bid));
                } catch (RuntimeException e) {  // the welcome screen falls back to generic prompts
                    return D.of("suggestions", List.of(), "error", Py.msg(e));
                }
            case "/api/appdata": return AppData.dataset(bid, q.s("name"));
            case "/api/dashboard": return all ? Dashboard.all() : Dashboard.business(bid);
            case "/api/search": return D.of("results", Views.search(q.s("q"), q.s("business_id", Workspace.ALL)));
            case "/api/todos": {
                Map<String, String> names = new HashMap<>();
                Workspace.businesses().forEach(b -> names.put(b.s("id"), b.s("name")));
                return D.of("todos", Workspace.todos(bid).stream().map(t -> t.with("business", names.getOrDefault(t.s("business_id"), ""))).toList());
            }
            case "/api/checkpoints": return D.of("checkpoints", Workspace.checkpoints(bid));
            case "/api/daily": return Assistant.daily(bid, false).with("today", Py.today(), "cli", Ilmu.ready());
            case "/api/pulse": return Views.pulse(bid);
            case "/api/orders": return D.of("orders", Inbox.orders(bid, q.b("all") ? null : "pending"));
            case "/api/linkedin/bootstrap": return Views.linkedin(bid);
            case "/api/linkedin/posts": return D.of("posts", Views.linkedinPosts(bid));
            case "/api/recruiting": return Inbox.recruiting(bid);
            case "/api/pins": return D.of("pins", Workspace.pins(bid));
            case "/api/instagram/feed": return Views.instagram(bid);
            case "/api/ingredients": return D.of("ingredients", Views.ingredients(bid));
            case "/api/map-layers": return Views.mapLayers(q.s("business_id", Workspace.ALL));
            case "/api/automations": return Views.automations(bid);
            case "/api/roadmap": return Views.roadmap(bid);
            case "/api/activity": return D.of("rows", Views.activity(bid));
            case "/api/conversations": {
                Map<String, Long> live = Runs.live().stream().collect(Collectors.groupingBy(r -> r.s("conversation_id"), Collectors.counting()));
                return D.of("conversations", Workspace.conversations(q.b("business_id") ? q.s("business_id") : null).stream().map(c -> c.with("running", live.getOrDefault(c.s("id"), 0L))).toList());
            }
            case "/api/guides": return D.of("guides", Runs.guides());
            case "/api/listings": {
                Path p = Disk.path("data/output/supplier_listings.json");
                return Disk.exists(p) ? Disk.json(p) : D.of("listings", List.of(), "missing", true);
            }
            case "/api/choices": return Views.rows(choices());
            case "/api/nearby": {
                String query = cut(q.s("q"), 200), kind = q.s("kind", "competitors");
                int radius = Math.max(300, Math.min(q.i("radius", 2000), 5000));
                D res = Places.nearby(query, kind, radius);
                if (res.b("error")) return new Reply(res, 502);
                if (Workspace.business(q.s("business_id")) != null) Workspace.addCollected(q.s("business_id"), List.of(Disk.rel(Places.cacheFile(query, kind, radius))));
                return res;
            }
            case "/api/geocode": {
                D g = Views.geocode(q.s("address"), q.s("q"));
                return g == null ? error(404, "not found") : g;
            }
            case "/api/runs": return Runs.all().stream().sorted((a, b) -> b.s("created_at").compareTo(a.s("created_at"))).map(r -> Views.pick(r, "run_id", "request", "mode", "state", "created_at")).toList();
            default:
        }
        Matcher m;
        if ((m = at("/api/inbox/(T\\w+)", path)) != null) {
            D th = Inbox.thread(m.group(1), true);
            return found(th == null ? null : th.set("auto_state", Assistant.autoState(th.s("id"))), "thread");
        }
        if ((m = at("/api/channels/(\\w+)/thread", path)) != null) {
            D th = Inbox.threadFor(m.group(1), q.s("handle"), bid);
            return th == null ? D.of("messages", List.of()) : th;
        }
        if ((m = at("/api/conversations/([\\w-]+)", path)) != null) {
            D c = Workspace.conversation(m.group(1));
            if (c == null) return error(404, "unknown conversation");
            List<Object> runs = new ArrayList<>();
            for (D t : c.ds("turns")) {
                Run r = Runs.get(t.s("run_id"));
                runs.add(r != null ? Json.parse(r.json()) : D.of("run_id", t.s("run_id"), "request", t.s("request"), "state", "missing", "events", List.of()));
            }
            return c.set("runs", runs);
        }
        if ((m = at("/api/businesses/([\\w-]+)/collected", path)) != null) return Views.collected(m.group(1));
        if ((m = at("/api/(plan|run)/([\\w-]+)", path)) != null) {
            Run r = Runs.get(m.group(2));
            if (r == null) return missingRun();
            D run = Json.obj(r.json());
            return m.group(1).equals("run") ? run : run.d("plan").isEmpty() ? error(404, "plan not ready") : run.d("plan");
        }
        return error(404, "not found");
    }

    static Reply missingRun() {
        return new Reply(D.of("error", "unknown run", "state", "missing", "message", "This run was interrupted (the server restarted before it could be saved). Nothing was changed — press Retry."), 404);
    }

    static Matcher at(String pattern, String path) {
        Matcher m = Py.re(pattern).matcher(path);
        return m.matches() ? m : null;
    }

    // ------------------------------------------------------------ Shopee
    static Object shopee(String method, String path, D q, D body) {
        if (path.startsWith("/api/shopee/")) {
            ShopApi.Reply r = ShopApi.handle(method, path.substring("/api/shopee".length()), q, body);
            return r == null ? error(404, "not found") : new Reply(r.body(), r.status());
        }
        String p = path.substring("/api/shopee-agent".length());
        boolean post = method.equals("POST");
        try {
            if (p.equals("/overview")) return ShopAgent.overview();
            if (p.equals("/report")) return ShopAgent.isModule(q.s("module", "orders")) ? ShopAgent.runModule(q.s("module", "orders")) : error(404, "unknown module");
            if (p.equals("/run") && post) {
                ShopAgent.runAll();
                return ShopAgent.overview();
            }
            if (p.equals("/proposals")) return D.of("proposals", Py.first(ShopAgent.proposals(q.b("status") ? q.s("status") : null, q.b("module") ? q.s("module") : null), 200));
            if (p.equals("/settings")) return post ? ShopAgent.updateSettings(body) : ShopAgent.settings();
            Matcher m = at("/proposals/(SP[0-9a-f]{8})/(approve|reject)", p);
            if (m != null && post) {
                D r = ShopAgent.decide(m.group(1), m.group(2).equals("approve"), body.d("edits"), "owner");
                Runs.audit("action", "shopee_" + m.group(2), "proposal", m.group(1), "status", r.s("status"));
                return r;
            }
        } catch (IllegalArgumentException e) {
            return error(409, Py.msg(e));
        }
        return error(404, "not found");
    }

    // ------------------------------------------------------------ POST
    static Object post(String path, Object sent) throws IOException {
        D body = sent instanceof D d ? d : new D();
        String bid = body.s("business_id", Workspace.SAMPLE);
        switch (path) {
            case "/api/ask": {
                String text = cut(body.s("text").trim(), 4000);
                if (text.isEmpty()) return error(400, "Please type a request.");
                needAi();
                Runs.Started s = Runs.start(text, body.s("conversation_id"), bid, body.s("mode"), body.s("style"));
                return D.of("run_id", s.run().id(), "conversation_id", s.run().s("conversation_id"), "queued", s.queued());
            }
            case "/api/approve", "/api/reject": {
                Run run = Runs.get(body.s("run_id"));
                if (run == null || run.plan().isEmpty()) return error(404, "unknown run or plan not ready");
                boolean approve = path.equals("/api/approve");
                Runs.decide(run, approve ? body.d("decisions") : new D(), approve && body.b("all"), approve && body.b("auto"), body.d("edits"));
                return D.of("ok", true);
            }
            case "/api/customers/fetch-reviews": return Views.fetchReviews(bid);
            case "/api/customers/winback": {
                boolean auto = Views.winbackAuto(bid, body.get("auto"));
                return Views.winback(bid, body.b("send"), body.get("only") == null ? null : body.strs("only"), Math.max(1, body.i("days", 7))).set("auto", auto);
            }
            case "/api/settings": return D.of("app", Settings.saveApp(body));
            case "/api/connections": {
                D c = AppData.connect(bid, body.s("app"), body.b("connected"), body.s("handle"));
                Runs.audit("action", "connection", "app", c.s("id"), "connected", c.b("connected"), "business_id", bid);
                return c;
            }
            case "/api/shop/menu": return Workspace.business(bid) == null ? error(404, "unknown business") : D.of("shop_menu", Settings.saveShopMenu(bid, body.onlyDicts("items")));
            case "/api/shop/order": return shopOrder(bid, body);
            case "/api/sales": {
                D row = Settings.addSale(bid, body);
                Runs.audit("action", "sale_recorded", "business_id", bid, "sale", row.s("id"));
                return row;
            }
            case "/api/money": {
                D row = Money.addEntry(bid, body);
                Runs.audit("action", "money_entry", "business_id", bid, "direction", row.get("direction"), "amount", row.get("amount"));
                return row;
            }
            case "/api/inventory": return done(AppData.execute(bid, body.with("type", body.b("remove") ? "remove_ingredient" : "add_ingredient")));
            case "/api/orders/manual": return done(AppData.execute(bid, body.with("type", "record_order")));
            case "/api/customers": return done(AppData.execute(bid, body.with("type", body.b("delete") ? "delete_customer" : "record_customer")));
            case "/api/autopost":
                Automations.setAutopost(bid, body);
                Social.replan(bid);
                return Automations.autopost(bid);
            case "/api/autopost/run":
                needAi();
                Runs.POOL.submit(() -> Assistant.autopost(bid, null));
                return D.of("started", true);
            case "/api/events": return Social.addEvent(bid, body.s("title"), body.s("date"), body.s("time"), body.s("note"));
            case "/api/businesses": {
                if (body.s("name").isBlank()) return error(400, "Give the business a name.");
                D b = Workspace.addBusiness(body.s("name").trim(), body.s("type"), body.s("area"), body.s("description"), body.s("emoji", "🏪"));
                Runs.audit("action", "business_added", "business_id", b.s("id"));
                return b;
            }
            case "/api/channels/linkedin/candidates": {
                int n = Inbox.addCandidates(sent instanceof List<?> l ? D.of("x", l).onlyDicts("x") : body.onlyDicts("candidates"));
                Inbox.scan();
                return D.of("added", n);
            }
            case "/api/linkedin/profile":
                if (Workspace.business(bid) == null) return error(404, "unknown business");
                Settings.saveLinkedinProfile(bid, body.d("company"));
                Runs.audit("action", "linkedin_profile", "business_id", bid);
                return Views.linkedin(bid);
            case "/api/linkedin/apply": return apply(body);
            case "/api/recruiting/job": return Inbox.saveJob(body);
            case "/api/recruiting/scan": return D.of("new", Inbox.scan());
            case "/api/recruiting/draft": return result(Assistant.recruitDraft(body.s("job_id"), body.s("handle")), 404);
            case "/api/recruiting/contact": return Inbox.contactCandidate(body.s("job_id"), body.s("handle"), body.s("text"), bid);
            case "/api/pins": return Workspace.addPin(body);
            case "/api/ingredients/set": return Views.setIngredient(bid, body);
            case "/api/tasks": return Tasks.upsert(bid, body);
            case "/api/daily/regenerate":
                needAi();
                return Assistant.daily(bid, true);
            case "/api/daily/toggle":
                Tasks.toggleDaily(bid, body.s("id"), body.b("done"));
                return Tasks.daily(bid);
            case "/api/tasks/run": {
                needAi();
                List<String> ids = body.b("all") ? Tasks.tasks(bid, Workspace.biz(bid).s("owner_type")).stream().filter(t -> t.s("mode").equals("ai")).map(t -> t.s("id")).toList() : body.strs("ids");
                return D.of("queued", Tasks.run(bid, ids, t -> Assistant.runTask(bid, t)));
            }
            case "/api/automations/rule/create": return Views.createRule(bid, body.s("material"));
            case "/api/automations/check": return D.of("created", Automations.check(body.b("rule_id") ? body.s("rule_id") : null));
            case "/api/automations/rule": return Automations.updateRule(body.s("id"), body.d("patch"));
            case "/api/automations/decide": {
                D o = Automations.decide(body.s("order_id"), body.b("approve"));
                Runs.audit("action", "auto_order_decision", "order_id", o.s("id"), "status", o.s("status"), "simulated", true);
                return o;
            }
            case "/api/media": {
                String data = body.s("data");
                byte[] raw = Base64.getMimeDecoder().decode(data.substring(data.lastIndexOf(',') + 1));
                return raw.length == 0 ? error(400, "No file received (max 20 MB).") : Automations.upload(body.s("name", "upload.jpg"), raw, body.s("context"), bid);
            }
            case "/api/posts/generate":
                needAi();
                return result(Assistant.generatePost(body), 502);
            case "/api/posts": return addPost(body);
            case "/api/roadmap/status": {
                String step = body.s("step_id"), state = body.s("status");
                Workspace.setStep(bid, step, state);
                D rm = Views.roadmap(bid);
                if (state.equals("done")) rm.ds("steps").stream().filter(s -> s.s("id").equals(step)).findFirst().ifPresent(s -> Assistant.jobDone(bid, s.s("title"), s.s("detail"), "milestone", "step:" + step));
                return rm;
            }
            case "/api/roadmap/add":
                Workspace.addSteps(bid, body.onlyDicts("items"));
                return Views.roadmap(bid);
            case "/api/conversations": return bid.equals(Workspace.ALL) || Workspace.business(bid) != null ? Workspace.newConversation(bid, "") : error(404, "unknown business");
            case "/api/todos/add": return D.of("todos", Workspace.addTodos(bid, body.s("conversation_id"), body.onlyDicts("items")));
            case "/api/checkpoints/add": return Workspace.addCheckpoint(bid, D.of("title", body.s("title"), "summary", body.s("summary"), "icon", "📌", "source", "saved by you", "ref", body.s("ref"), "by", "owner"));
            case "/api/grow": {
                needAi();
                D out = Assistant.growIdeas(bid);
                return out.b("ideas") ? out : new Reply(out.set("error", "No ideas came back — try again."), 502);
            }
            case "/api/scrape": {
                Toolkit.Out out;
                synchronized (Runs.EXEC_LOCK) {
                    out = Toolkit.run(List.of("scrape"));
                }
                Runs.audit("action", "scrape_suppliers", "exit", out.exit());
                return D.of("exit", out.exit(), "output", Py.tail(out.text(), 3000));
            }
            case "/api/supplier-choice": return supplierChoice(bid, body);
            case "/api/reset": return Runs.live().isEmpty() ? D.of("restored", reset()) : error(409, "busy");
            default: return postById(path, bid, body);
        }
    }

    /** Routes with an id in the address. */
    private static Object postById(String path, String bid, D body) {
        Matcher m;
        if ((m = at("/api/runs/([\\w-]+)/app/(\\d{1,3})/(undo|run)", path)) != null) {
            Run run = Runs.get(m.group(1));
            return run == null ? error(404, "unknown action") : Runs.appAction(run, Integer.parseInt(m.group(2)), m.group(3).equals("undo"));
        }
        if ((m = at("/api/runs/([\\w-]+)/stop", path)) != null) return Runs.stop(m.group(1)) ? D.of("ok", true) : error(409, "This run is not running.");
        if ((m = at("/api/automations/outbox/(M\\w+)/send", path)) != null) return Views.sendToDemoWhatsapp(m.group(1));
        if ((m = at("/api/money/(M\\w+)/delete", path)) != null) return D.of("deleted", Money.deleteEntry(m.group(1)) != null);
        if ((m = at("/api/sales/(S\\w+)/delete", path)) != null) return D.of("deleted", Settings.deleteSale(m.group(1)));
        if ((m = at("/api/events/(EV\\w+)/delete", path)) != null) return D.of("deleted", Social.deleteEvent(m.group(1)));
        if ((m = at("/api/autopost/slot/(PS\\w+)", path)) != null) {
            String act = body.s("action");
            D s = Social.setSlot(bid, m.group(1), "status", act.equals("cancel") ? "cancelled" : "planned");
            if (act.equals("now")) {
                needAi();
                Runs.POOL.submit(() -> Assistant.autopost(bid, s));
            }
            return s;
        }
        if ((m = at("/api/channels/(\\w+)/incoming", path)) != null) {
            D th = Inbox.incoming(m.group(1), body.d("contact"), body.s("text"), bid);
            if (body.b("auto_new") && th.l("messages").size() == 1 && !th.d("contact").s("kind").equals("supplier")) th = Inbox.setAuto(th.s("id"), true);
            Assistant.kick(th);
            return D.of("thread_id", th.s("id"), "messages", th.get("messages"));
        }
        if ((m = at("/api/inbox/(T\\w+)/(reply|suggest|order|auto)", path)) != null) {
            String tid = m.group(1);
            switch (m.group(2)) {
                case "reply": return body.s("text").isBlank() ? error(400, "Write a reply first.") : Inbox.reply(tid, body.s("text"), "owner");
                case "suggest":
                    needAi();
                    return result(Assistant.suggestReply(tid), 502);
                case "order": return result(Assistant.orderFromThread(tid), 404);
                default: {
                    D th = Inbox.setAuto(tid, body.b("on"));
                    Assistant.kick(th);
                    return D.of("auto_reply", th.get("auto_reply"), "auto_state", Assistant.autoState(tid));
                }
            }
        }
        if ((m = at("/api/orders/(O\\w+)/status", path)) != null) {
            D o = Inbox.setOrderStatus(m.group(1), body.s("status"));
            if (o.s("status").equals("done")) {
                String owner = o.s("business_id", Workspace.SAMPLE);
                Assistant.jobDone(owner, "Completed customer order " + o.s("id") + " (order #" + Inbox.orders(owner, "done").size() + " delivered)",
                        o.ds("items").stream().map(i -> i.s("qty") + "x " + i.s("item")).collect(Collectors.joining(", ")) + " · MYR " + o.s("total"), "customer order", "order:" + o.s("id"));
            }
            return o;
        }
        if ((m = at("/api/businesses/([\\w-]+)/(selling-profile|remember|profile|goal|delete)", path)) != null) {
            String id = m.group(1);
            return switch (m.group(2)) {
                case "selling-profile" -> found(Workspace.setSellingProfile(id, body), "business");
                case "remember" -> found(Workspace.remember(id, body.d("answers")), "business");
                case "profile" -> found(Workspace.setOwnerType(id, body.s("owner_type")), "business or type");
                case "goal" -> found(Workspace.setGoal(id, body.s("goal")), "business");
                default -> Workspace.removeBusiness(id) ? D.of("ok", true) : error(400, "This business can't be deleted.");
            };
        }
        if ((m = at("/api/pins/(N\\w+)/(note|delete)", path)) != null) {
            Workspace.editPin(m.group(1), body.get("note") == null ? null : body.s("note"), m.group(2).equals("delete"));
            return D.of("ok", true);
        }
        if ((m = at("/api/posts/([\\w-]+)/publish-now", path)) != null) return Automations.publishNow(m.group(1));
        if ((m = at("/api/tasks/(K\\w+)/delete", path)) != null) {
            Tasks.delete(bid, m.group(1));
            return D.of("ok", true);
        }
        if ((m = at("/api/todos/([\\w-]+)/due", path)) != null) return found(Workspace.setTodoDue(m.group(1), body.s("due")), "task");
        if ((m = at("/api/todos/(D\\w+)/(toggle|delete)", path)) != null) {
            D before = todo(m.group(1));
            Workspace.toggleTodo(m.group(1), body.get("done"), m.group(2).equals("delete"));
            D t = todo(m.group(1));
            if (before != null && t != null && t.b("done") && !before.b("done")) Assistant.jobDone(t.s("business_id"), t.s("title"), t.s("details"), "to-do", "todo:" + t.s("id"));
            return D.of("ok", true);
        }
        if ((m = at("/api/checkpoints/(C\\w+)/delete", path)) != null) {
            Workspace.deleteCheckpoint(m.group(1));
            return D.of("ok", true);
        }
        if ((m = at("/api/conversations/([\\w-]+)/(rename|delete)", path)) != null) {
            if (m.group(2).equals("rename")) return found(Workspace.rename(m.group(1), body.s("title").trim()), "conversation");
            Workspace.deleteConversation(m.group(1));
            return D.of("ok", true);
        }
        return error(404, "not found");
    }

    private static D todo(String id) {
        D t = Workspace.todos(Workspace.ALL).stream().filter(x -> x.s("id").equals(id)).findFirst().orElse(null);
        return t == null ? null : new D(t);
    }

    private static Object shopOrder(String bid, D body) {
        if (Workspace.business(bid) == null) return error(404, "unknown shop");
        if (!Settings.connected(bid, "shop")) return error(403, "This shop is not taking online orders right now.");
        Settings.Cart cart = Settings.priceCart(bid, body.onlyDicts("cart"));
        String name = cut(body.s("name").trim(), 60), when = cut(body.s("when"), 40), note = cut(body.s("note"), 200), how = body.s("fulfilment").equals("delivery") ? "delivery" : "pickup", total = f2(cart.total());
        if (cart.lines().isEmpty()) return error(400, "Your cart is empty.");
        if (name.isEmpty()) return error(400, "Please give a name for the order.");
        D th = Inbox.incoming("shop", D.of("handle", "shop-" + cut(Py.sub("[^\\p{L}\\p{N}_]+", "-", name.toLowerCase(Locale.ROOT)), 30), "name", name),
                "🛒 New online order: " + cart.lines().stream().map(x -> x.s("qty") + "× " + x.s("item")).collect(Collectors.joining(", ")) + " — MYR " + total + ", " + how + (when.isEmpty() ? "" : " " + when)
                        + (note.isEmpty() ? "" : ". Note: " + note), bid);
        D o = Inbox.addOrder(D.of("business_id", bid, "thread_id", th.s("id"), "channel", "shop", "customer", name, "phone", cut(body.s("phone"), 20), "items", cart.lines(), "total", total, "fulfilment", how,
                "address", how.equals("delivery") ? cut(body.s("address"), 160) : "", "when", when, "notes", note, "source", "online shop", "payment", "pay on pickup/delivery (simulated)"));
        Runs.audit("action", "shop_order", "business_id", bid, "order", o.s("id"), "total", o.s("total"));
        return D.of("order", Views.pick(o, "id", "items", "total", "fulfilment", "when", "status"));
    }

    /** Easy Apply on the demo LinkedIn. */
    private static D apply(D body) {
        String handle = cut(Py.strip(Py.sub("[^a-z0-9]+", "-", body.s("email", body.s("name", "applicant")).toLowerCase(Locale.ROOT)), "-"), 40);
        double pay = Py.num(body.get("expected_pay"), Double.NaN);
        D c = D.of("handle", handle, "name", cut(body.s("name"), 80), "headline", "Applied via Easy Apply" + (body.b("headline") ? " · " + cut(body.s("headline"), 80) : ""),
                "skills", java.util.Arrays.stream(body.s("skills").split(",")).map(String::trim).filter(x -> !x.isEmpty()).limit(12).toList(), "availability", body.strs("availability").stream().filter(Inbox.DAYS::contains).toList(),
                "location", cut(body.s("location"), 120), "certs", body.strs("certs").stream().filter(List.of("food handler", "typhoid")::contains).toList(), "profile_url", "", "about", "Resume: " + cut(body.s("resume", "not attached"), 200),
                "expected_pay", Double.isNaN(pay) ? null : pay, "source", "Easy Apply");
        Inbox.addCandidates(List.of(c));
        Inbox.edit(d -> {
            d.ds("candidates").stream().filter(x -> x.s("handle").equals(handle)).forEach(x -> x.put("applied_job", body.s("job_id")));
            return null;
        });
        int matches = Inbox.scan().size();
        Runs.audit("action", "linkedin_apply", "handle", handle);
        return D.of("ok", true, "handle", handle, "new_matches", matches);
    }

    private static Object addPost(D body) {
        if (!body.b("caption")) return error(400, "Write or generate a caption first.");
        D post = Views.pick(body, "media_ids", "caption", "hashtags", "seo_keywords", "alt_text", "platforms", "scheduled_for", "business_id");
        if (post.b("scheduled_for")) {
            OffsetDateTime t = Py.when(post.get("scheduled_for"));
            if (t == null) return error(400, "Bad schedule time.");
            post.put("scheduled_for", Py.iso(t));
        }
        return Automations.addPost(post);
    }

    /** Where the owner decided to buy; Enterprise Buddy never places the order or pays. */
    private static Object supplierChoice(String bid, D body) {
        String mode = body.s("mode");
        if (!mode.equals("online") && !mode.equals("offline")) return error(400, "mode must be online or offline");
        D rec = D.of("at", Py.iso(), "material", cut(body.s("material"), 80), "supplier", cut(body.s("supplier"), 120), "source_url", cut(body.s("source_url"), 500), "mode", mode, "simulated", true, "business_id", cut(bid, 64),
                "note", "Owner buying choice. Enterprise Buddy does not place the order or pay; the owner orders on the supplier page or in person.");
        if (mode.equals("offline")) rec.put("pickup", Views.pick(body.d("pickup"), "name", "lat", "lon", "directions_url"));
        else if (body.d("delivery").b("name")) rec.put("delivery_location", Views.pick(body.d("delivery"), "query", "name", "lat", "lon"));
        else return error(400, "Online orders need a delivery location.");
        synchronized (Store.LOCK) {
            List<D> rows = Views.rows(choices());
            rows.add(rec);
            Disk.write(choices(), Json.pretty(rows));
        }
        Runs.audit("action", "supplier_choice", "material", rec.s("material"), "supplier", rec.s("supplier"), "mode", mode);
        return D.of("ok", true, "choice", rec);
    }

    /** "Reset demo state": the files approved actions change go back to the shipped ones; chats and run history are kept. */
    private static List<String> reset() {
        List<String> out = new ArrayList<>(), clear = List.of("data/output/supplier_order_choices.json", "data/workspace/automations.json", "data/workspace/inbox.json", "data/workspace/ingredient_stock.json");
        Path base = Disk.path("baseline");
        synchronized (Runs.EXEC_LOCK) {
            synchronized (Store.LOCK) {
                try (var files = java.nio.file.Files.walk(base)) {
                    for (Path p : files.filter(java.nio.file.Files::isRegularFile).sorted().toList()) {
                        String rel = base.relativize(p).toString().replace('\\', '/');
                        Disk.writeBytes(Disk.path(rel), Disk.bytes(p));
                        out.add(rel);
                    }
                } catch (IOException e) {
                    throw new IllegalStateException("the shipped demo files are missing: " + Py.msg(e));
                }
                for (String rel : clear) {
                    if (!Disk.exists(Disk.path(rel))) continue;
                    Disk.delete(Disk.path(rel));
                    out.add(rel + " (removed)");
                }
            }
        }
        Runs.audit("action", "reset_demo", "restored", out);
        return out;
    }
}
