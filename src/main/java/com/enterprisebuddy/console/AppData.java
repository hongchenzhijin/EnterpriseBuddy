package com.enterprisebuddy.console;

import com.enterprisebuddy.shopee.Sim;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.enterprisebuddy.util.Py.cut;
import static com.enterprisebuddy.util.Py.f2;

/**
 * Everything the chat agent can SEE and DO inside the app: snapshot() goes into every prompt, dataset() is one table of real data
 * the chat draws as a chart (numbers never come from the AI), execute() runs one in-app action the owner asked for and returns an
 * undo record. Nothing here moves money or messages anyone. Customers and reviews live here too. All data is SYNTHETIC.
 */
public final class AppData {
    private AppData() {}

    /** name → [title, default chart] */
    public static final Map<String, String[]> DATASETS = new LinkedHashMap<>();

    static {
        String[] t = {"kpis", "Key numbers", "table", "daily_revenue", "Daily revenue", "line", "weekday_revenue", "Average revenue by weekday", "bar", "product_sales", "Sales by product", "hbar",
                "product_profit", "Profit by product", "hbar", "orders_by_channel", "Customer orders by channel", "hbar", "expenses", "Expenses by category", "hbar", "stock_cover", "Days of stock left per product", "hbar",
                "orders", "Customer orders", "table", "customers", "Customers", "table", "sales_log", "Sales you recorded", "table", "reviews", "Customer reviews", "table", "review_ratings", "Average rating by product", "hbar",
                "shop_menu", "Online shop menu", "table", "connections", "Connected apps", "table", "businesses", "Your businesses compared", "table", "money_flow", "Money in and out", "table",
                "money_by_day", "Money in per day", "line", "money_out_by_category", "Where the money goes", "hbar", "money_in_by_method", "How customers pay you", "hbar", "inventory", "Inventory — ingredients", "table"};
        for (int i = 0; i < t.length; i += 3) DATASETS.put(t[i], new String[]{t[i + 1], t[i + 2]});
    }

    public static final Set<String> ACTIONS = new TreeSet<>(List.of("record_customer", "update_customer", "delete_customer", "record_sale", "set_menu_item", "connect_app", "disconnect_app", "complete_order",
            "set_goal", "record_money", "add_ingredient", "set_stock", "remove_ingredient", "record_order", "set_autopost", "create_post"));
    private static final List<String> FIELDS = List.of("name", "phone", "email", "notes", "tags", "birthday", "favourite");
    private static final String FORBIDDEN = "(?i)\\b(ic|nric|mykad|passport|bank|account no|card|cvv|password|pin|otp)\\b";

    // ------------------------------------------------------------ customers
    /** Saved customers merged with people seen in orders (orders count, total spent, last order). */
    public static List<D> customers(String bid) {
        Map<String, D> by = new LinkedHashMap<>();
        Map<String, Set<String>> channels = new LinkedHashMap<>();
        for (D c : Store.rows("customers.json")) if (c.s("business_id").equals(bid)) by.put(c.s("name").toLowerCase(Locale.ROOT), c.with("orders", 0, "spent", 0.0, "last_order", ""));
        for (D o : Inbox.orders(bid, null)) {
            if (o.s("status").equals("cancelled") || !o.b("customer")) continue;
            String key = o.s("customer").toLowerCase(Locale.ROOT);
            D c = by.computeIfAbsent(key, k -> D.of("id", null, "business_id", bid, "name", o.s("customer"), "phone", o.s("phone"), "notes", "", "tags", new ArrayList<>(), "source", "from orders",
                    "orders", 0, "spent", 0.0, "last_order", ""));
            bought(c, 1, o.f("total"), cut(o.s("created_at"), 10));
            channels.computeIfAbsent(key, k -> new TreeSet<>()).add(o.s("channel"));
            if (!c.b("phone") && o.b("phone")) c.put("phone", o.s("phone"));
        }
        for (D s : shopeeCustomers(bid)) {  // buyers of a connected Shopee shop
            String key = s.s("name").toLowerCase(Locale.ROOT);
            D old = by.get(key);
            if (old == null) by.put(key, s);
            else {
                bought(old, s.i("orders"), s.f("spent"), s.s("last_order"));
                old.put("shopee_buyer_id", s.get("shopee_buyer_id"));
            }
            channels.computeIfAbsent(key, k -> new TreeSet<>()).add("shopee");
        }
        by.forEach((k, c) -> c.put("channels", channels.getOrDefault(k, Set.of()).stream().filter(x -> !x.isEmpty()).collect(Collectors.joining(", "))));
        List<D> out = new ArrayList<>(by.values());
        out.sort(Comparator.comparing((D c) -> -c.f("spent")).thenComparing(c -> c.s("name")));
        return out;
    }

    private static void bought(D c, int orders, double spent, String last) {
        c.set("orders", c.i("orders") + orders, "spent", Py.round(c.f("spent") + spent, 2));
        if (last.compareTo(c.s("last_order")) > 0) c.put("last_order", last);
    }

    /** Everyone who bought from the connected (demo) Shopee shop. */
    private static List<D> shopeeCustomers(String bid) {
        List<D> out = new ArrayList<>();
        if (!Workspace.biz(bid).b("shopee_shop") || !Settings.connected(bid, "shopee")) return out;
        for (D r : Sim.all("SELECT b.buyer_user_id, b.username, b.name, b.phone, b.city, b.state, COUNT(o.order_sn) n, SUM(o.total_amount) spent, MAX(o.create_time) last"
                + " FROM orders o JOIN buyers b ON b.buyer_user_id = o.buyer_user_id WHERE o.order_status != 'CANCELLED' AND b.buyer_user_id > 1 GROUP BY b.buyer_user_id")) {
            out.add(D.of("id", "SB" + r.s("buyer_user_id"), "business_id", bid, "name", r.s("name"), "phone", r.s("phone"), "notes", "Shopee @" + r.s("username") + " · " + r.s("city") + ", " + r.s("state"),
                    "tags", Py.list((Object) "Shopee"), "source", "Shopee", "orders", r.i("n"), "spent", Py.round(r.f("spent"), 2), "last_order", Sim.dateKey(r.lng("last")),
                    "shopee_buyer_id", r.get("buyer_user_id"), "shopee_username", r.s("username")));
        }
        return out;
    }

    public record Saved(D customer, D before) {}

    /** Saves a customer; the same name updates that customer instead of making a duplicate. */
    public static Saved addCustomer(String bid, D in) {
        String name = cut(in.s("name").trim(), 80);
        if (name.isEmpty()) throw new IllegalArgumentException("A customer needs a name.");
        D row = D.of("id", "C" + Py.hex(6), "business_id", bid, "source", "chat", "created_at", Py.iso());
        for (String k : FIELDS) row.put(k, k.equals("tags") ? Settings.tags(in.get(k), 30, 8) : cut(in.s(k).trim(), 300));
        if (Py.search(FORBIDDEN, row.s("notes"))) row.put("notes", "(removed: Enterprise Buddy does not store ID, bank, card or password details)");
        row.put("name", name);
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("customers.json");
            D old = rows.stream().filter(c -> c.s("business_id").equals(bid) && c.s("name").equalsIgnoreCase(name)).findFirst().orElse(null), before = old == null ? null : new D(old);
            if (old == null) rows.add(old = row);
            else {
                for (String k : FIELDS) if (row.b(k)) old.put(k, row.get(k));
                old.put("updated_at", Py.iso());
            }
            Store.write("customers.json", rows);
            return new Saved(old, before);
        }
    }

    public static D deleteCustomer(String bid, String idOrName) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("customers.json");
            D hit = rows.stream().filter(c -> c.s("business_id").equals(bid) && (c.s("id").equals(idOrName) || c.s("name").equalsIgnoreCase(idOrName))).findFirst().orElse(null);
            if (hit != null) {
                rows.remove(hit);
                Store.write("customers.json", rows);
            }
            return hit;
        }
    }

    private static void restoreCustomer(D row) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("customers.json");
            rows.removeIf(c -> c.s("id").equals(row.s("id")));
            rows.add(row);
            Store.write("customers.json", rows);
        }
    }

    // ------------------------------------------------------------ reviews (marketplace apps)
    private static final Map<Integer, List<String>> REVIEW_TEXT = Map.of(
            5, List.of("{i} was perfect, will order again!", "Fresh and nicely packed — {i} is my favourite.", "Fast pickup, {i} tasted homemade."),
            4, List.of("{i} was good, portion could be a bit bigger.", "Nice {i}, delivery took a little long.", "Tasty {i}, packaging ok."),
            3, List.of("{i} was okay, a bit too sweet for me.", "Average {i}, arrived slightly cold."),
            2, List.of("{i} arrived squashed, please pack better.", "Waited 40 minutes for {i}, too slow."));

    /** When a marketplace app is connected, pull its (synthetic) reviews once. */
    public static void seedReviews(String bid, String app) {
        synchronized (Store.LOCK) {
            List<D> rows = Store.rows("reviews.json");
            if (rows.stream().anyMatch(r -> r.s("business_id").equals(bid) && r.s("platform").equals(app))) return;
            List<String> menu = Settings.shopMenu(bid).stream().map(m -> m.s("item")).toList();
            if (menu.isEmpty()) menu = List.of("your item");
            for (int n = 0; n < 8; n++) {
                String seed = bid + app + n, item = menu.get(Money.pick(seed, menu.size()));
                int rating = new int[]{5, 5, 4, 5, 4, 3, 5, 2}[(Money.pick(seed, 8) + n) % 8];
                List<String> texts = REVIEW_TEXT.get(rating);
                rows.add(D.of("id", "R" + cut(app, 2).toUpperCase(Locale.ROOT) + Py.pad(n + 1, 2), "business_id", bid, "platform", app, "item", item, "rating", rating,
                        "text", texts.get(Money.pick(seed, texts.size())).replace("{i}", item), "date", "2026-10-" + Py.pad(1 + Money.pick(seed, 9), 2), "customer", app + "_user" + (Money.pick(seed, 900) + 100),
                        "synthetic", true));
            }
            Store.write("reviews.json", rows);
        }
    }

    public static List<D> reviews(String bid) {
        Set<String> on = new HashSet<>();
        for (D c : Settings.connections(bid)) if (c.b("connected")) on.add(c.s("id"));
        List<D> out = new ArrayList<>(Store.rows("reviews.json"));
        out.removeIf(r -> !r.s("business_id").equals(bid) || !on.contains(r.s("platform")));
        if (Workspace.biz(bid).b("uses_sample_data")) {
            D names = new D();
            Path products = Disk.path("data/sample/products.csv");
            if (Disk.exists(products)) for (D r : Disk.csv(products)) names.put(r.s("product_id"), r.s("product_name"));
            for (Path p : Disk.glob(Disk.path("data/inbox/marketplace_reviews"), "*.json")) {
                D r = Store.objOr(p);
                if (!r.b("rating")) continue;
                out.add(D.of("id", r.s("review_id"), "business_id", bid, "platform", "marketplace (demo)", "item", names.s(r.s("product_id"), r.s("product_id")), "rating", r.get("rating"), "text", r.s("text"),
                        "date", cut(r.s("created_at"), 10), "customer", r.s("external_order_id"), "synthetic", true));
            }
        }
        out.sort(Comparator.comparing((D r) -> r.s("date")).reversed());
        return out;
    }

    // ------------------------------------------------------------ datasets (what the chat can chart)
    /** cols: "key=Title" ...; x and y name the chart axes ("" for none). */
    private static D table(String name, Collection<D> rows, String x, String y, String unit, String note, String... cols) {
        List<List<String>> columns = new ArrayList<>();
        for (String c : cols) columns.add(List.of(c.split("=", 2)));
        String[] t = DATASETS.get(name);
        return D.of("dataset", name, "title", t[0], "chart", t[1], "columns", columns, "rows", new ArrayList<>(rows), "x", x.isEmpty() ? null : x, "y", y.isEmpty() ? null : y, "unit", unit, "note", note, "as_of", Py.iso());
    }

    private static List<D> sorted(List<D> rows, Comparator<D> by) {
        List<D> out = new ArrayList<>(rows);
        out.sort(by);
        return out;
    }

    private static String items(D order) {
        return order.onlyDicts("items").stream().map(i -> i.s("qty") + "× " + i.s("item")).collect(Collectors.joining(", "));
    }

    public static D dataset(String bid, String name) {
        if (!DATASETS.containsKey(name)) throw new IllegalArgumentException("unknown dataset " + name + "; choose one of " + String.join(", ", DATASETS.keySet()));
        boolean all = bid.equals(Workspace.ALL);
        if (all && List.of("customers", "orders", "sales_log", "reviews", "shop_menu", "inventory", "money_flow").contains(name)) {
            List<Object> rows = new ArrayList<>(), cols = new ArrayList<>();
            List<D> bs = Workspace.businesses();
            cols.add(List.of("business", "Business"));
            for (D b : bs) {
                D d = dataset(b.s("id"), name);
                if (cols.size() == 1) cols.addAll(d.l("columns"));
                for (D r : d.ds("rows")) rows.add(r.with("business", b.s("name")));
            }
            return table(name, List.of(), "", "", "", rows.size() + " rows across " + bs.size() + " businesses").set("columns", cols, "rows", rows);
        }
        if (all || name.equals("businesses")) {
            return table("businesses", Dashboard.all().ds("businesses"), "name", "revenue", "MYR", "", "name=Business", "revenue=Revenue (MYR)", "gross_margin_pct=Margin %", "orders_pending=Orders waiting",
                    "approvals_waiting=To approve", "checkpoints=Checkpoints", "critical=Urgent problems");
        }
        switch (name) {
            case "customers": {
                List<D> rows = customers(bid).stream().map(c -> c.with("tags", String.join(", ", c.strs("tags")))).toList();
                return table(name, rows, "name", "spent", "MYR", rows.size() + " customer(s)", "name=Name", "phone=Phone", "orders=Orders", "spent=Spent (MYR)", "last_order=Last order", "notes=Notes", "tags=Tags", "source=Source");
            }
            case "orders":
                return table(name, sorted(Inbox.orders(bid, null), Comparator.comparing((D o) -> o.s("created_at")).reversed()).stream().map(o -> D.of("id", o.s("id"), "customer", o.get("customer"),
                                "channel", o.get("channel"), "status", o.s("status"), "when", o.s("when"), "total", o.f("total"), "items", items(o))).toList(), "id", "total", "MYR", "",
                        "id=Order", "customer=Customer", "channel=Channel", "items=Items", "total=Total (MYR)", "status=Status", "when=When");
            case "sales_log":
                return table(name, sorted(Settings.sales(bid), Comparator.comparing((D s) -> s.s("date")).reversed()), "date", "price", "MYR", "", "date=Date", "item=Item", "qty=Qty", "price=Price", "cost=Cost", "channel=Where");
            case "reviews": {
                List<D> rows = reviews(bid);
                return table(name, rows, "item", "rating", "", rows.isEmpty() ? "No reviews — connect Shopee, GrabFood or foodpanda in Settings to pull them in."
                        : rows.size() + " reviews · average " + Py.round(average(rows), 2) + " ★", "date=Date", "platform=Platform", "item=Item", "rating=★", "text=Review");
            }
            case "review_ratings": {
                Map<String, List<D>> agg = reviews(bid).stream().collect(Collectors.groupingBy(r -> r.s("item"), LinkedHashMap::new, Collectors.toList()));
                List<D> rows = new ArrayList<>();
                agg.forEach((k, v) -> rows.add(D.of("item", k, "avg", Py.round(average(v), 2), "count", v.size())));
                return table(name, sorted(rows, Comparator.comparing(r -> -r.f("avg"))), "item", "avg", "★", "", "item=Item", "avg=Average ★", "count=Reviews");
            }
            case "money_flow": {
                D l = Money.ledger(bid), t = l.d("totals");
                return table(name, l.ds("entries").stream().limit(120).map(r -> r.with("method", Money.METHODS.s(r.s("method"), r.s("method")),
                                "source", r.s("source").replace("feed:bank", "online banking feed").replace("feed:tng", "Touch 'n Go feed"))).toList(), "", "", "",
                        "In MYR " + f2(t.f("in")) + " · out MYR " + f2(t.f("out")) + " · net MYR " + f2(t.f("net")), "date=Date", "direction=In/Out", "amount=Amount (MYR)", "method=Method", "category=Category",
                        "party=From / to", "note=Note", "source=Source");
            }
            case "money_by_day":
                return table(name, Money.ledger(bid).ds("daily"), "date", "in", "MYR", "", "date=Date", "in=In (MYR)", "out=Out (MYR)", "net=Net (MYR)");
            case "money_out_by_category":
                return table(name, Money.ledger(bid).ds("out_by_category"), "category", "amount", "MYR", "", "category=Category", "amount=Amount (MYR)");
            case "money_in_by_method":
                return table(name, Money.ledger(bid).ds("in_by_method"), "method", "amount", "MYR", "", "method=Method", "amount=Amount (MYR)");
            case "inventory": {
                D inv = Automations.stock(bid);
                List<D> rows = new ArrayList<>();
                for (String m : inv.keySet()) {
                    D s = inv.d(m);
                    rows.add(D.of("material", m, "qty", s.get("qty"), "unit", s.s("unit"), "threshold", s.get("threshold"), "state", low(s) ? "low" : "ok", "supplier", s.s("supplier")));
                }
                return table(name, sorted(rows, Comparator.comparing((D r) -> !r.s("state").equals("low")).thenComparing(r -> r.s("material"))), "material", "qty", "",
                        rows.stream().filter(r -> r.s("state").equals("low")).count() + " low of " + rows.size(), "material=Ingredient", "qty=In stock", "unit=Unit", "threshold=Low level", "state=State", "supplier=Supplier");
            }
            case "shop_menu":
                return table(name, Settings.shopMenu(bid), "item", "price", "MYR", "", "item=Item", "price=Price (MYR)", "cost=Cost (MYR)", "note=Note");
            case "connections":
                return table(name, Settings.connections(bid).stream().map(c -> D.of("name", c.s("name"), "kind", c.s("kind"), "status", (c.b("connected") ? "connected" : "not connected") + (c.b("live") ? "" : " (simulated)"),
                        "handle", c.s("handle"))).toList(), "", "", "", "", "name=App", "kind=Type", "status=Status", "handle=Account");
            default:
        }
        D d = Dashboard.business(bid), k = d.d("kpis"), period = d.d("period");
        if (name.equals("orders_by_channel")) return table(name, d.d("orders").ds("by_channel"), "channel", "value", "MYR", "", "channel=Channel", "orders=Orders", "value=Value (MYR)");
        if (k.isEmpty()) return table(name, List.of(), "", "", "", "No sales records yet for this business — record sales (➕ Record a sale) or complete orders first.");
        String span = period.s("start") + " → " + period.s("end");
        return switch (name) {
            case "kpis" -> {
                List<D> rows = new ArrayList<>();
                String[] m = {"Revenue", "revenue", "Gross profit", "gross_profit", "Gross margin %", "gross_margin_pct", "Orders", "orders", "Average order", "avg_order_value", "Expenses", "expenses",
                        "Kept after expenses", "operating_profit", "Last 7 days revenue", "last7_revenue", "Previous 7 days revenue", "prev7_revenue"};
                for (int i = 0; i < m.length; i += 2) rows.add(D.of("metric", m[i], "value", m[i].equals("Orders") ? k.s("orders") + " orders" : m[i].endsWith("%") ? k.s(m[i + 1]) + "%" : k.get(m[i + 1])));
                yield table(name, rows, "", "", "", "Period " + span, "metric=Metric", "value=Value");
            }
            case "daily_revenue" -> table(name, d.ds("daily"), "date", "revenue", "MYR", span, "date=Date", "revenue=Revenue (MYR)", "orders=Orders", "units=Items");
            case "weekday_revenue" -> table(name, d.ds("weekdays"), "day", "avg_revenue", "MYR", "", "day=Day", "avg_revenue=Average (MYR)", "revenue=Total (MYR)", "units=Items");
            case "product_sales" -> table(name, sorted(d.ds("products"), Comparator.comparing(p -> -p.f("revenue"))), "name", "revenue", "MYR", "", "name=Product", "revenue=Revenue (MYR)", "units=Sold");
            case "product_profit" -> table(name, sorted(d.ds("products"), Comparator.comparing(p -> -p.f("profit"))), "name", "profit", "MYR", "", "name=Product", "profit=Profit (MYR)", "margin_pct=Margin %",
                    "profit_share_pct=Share %");
            case "expenses" -> table(name, d.ds("expenses_by_category"), "category", "amount", "MYR", "", "category=Category", "amount=Amount (MYR)");
            default -> table(name, d.ds("stock").stream().map(s -> s.with("days", s.b("days") ? s.get("days") : 0)).toList(), "name", "days", "days", "", "name=Product", "days=Days left", "on_hand=On hand",
                    "lead=Delivery days", "state=State");
        };
    }

    private static double average(List<D> reviews) {
        return reviews.stream().mapToDouble(r -> r.f("rating")).average().orElse(0);
    }

    /** Below the low level; an unset or zero low level never counts. */
    private static boolean low(D s) {
        return s.f("qty") <= (s.b("threshold") ? s.f("threshold") : -1);
    }

    // ------------------------------------------------------------ suggested prompts for the empty chat
    private static final String FOOD = "(?i)chicken|food|kuih|snack|cake|cookie|muffin|bun|drink|tea|coffee|kopi|nasi|bakery|cafe|café|bake|dessert|burger|noodle|mee|roti|satay|juice";
    private static final String[][] INGREDIENTS = {{"chicken|ayam", "chicken and cooking oil"}, {"cookie|muffin|cake|bake|bun", "flour and butter"}, {"coffee|kopi|cafe|café", "coffee beans and milk"},
            {"kuih", "glutinous rice flour and coconut milk"}, {"nasi", "rice and cooking oil"}, {"tea|drink|juice", "tea and plastic cups"}, {"burger", "burger buns and patties"}};

    /** Up to 6 prompts that fit this business and what is happening in it right now. */
    public static List<String> suggestions(String bid) {
        Set<String> out = new java.util.LinkedHashSet<>();
        if (bid.equals(Workspace.ALL)) {
            out.addAll(List.of("Which business needs my attention first?", "Compare my businesses: where should I focus this week?"));
            for (D p : Py.first(Dashboard.all().ds("top_problems"), 3)) out.add(p.s("business") + ": " + p.s("title") + " — what should I do?");
            return Py.first(new ArrayList<>(out), 6);
        }
        D b = Workspace.biz(bid);
        String type = Py.rstrip(b.s("type").trim(), "."), area = b.s("area").split(",")[0].trim(), near = area.isEmpty() ? "" : " near " + area, at = area.isEmpty() ? "" : " at " + area;
        if (type.isEmpty()) {  // nothing known yet: help the owner describe the business first
            return List.of("Help me describe " + b.s("name", "my business") + " so you can plan for it", "What could I sell" + (near.isEmpty() ? " on campus" : near) + " with a small budget?",
                    "What do I need to start a small business as a student?", "Help me set a realistic goal for this month");
        }
        String[] parts = type.split("\\s+[—–-]\\s+");
        List<String> names = new ArrayList<>();
        for (String x : parts[parts.length > 1 ? 1 : 0].split(",|\\band\\b")) if (!x.isBlank()) names.add(x.trim());
        String kind = String.join(" and ", Py.first(names, 2));
        if (!kind.isEmpty()) kind = kind.substring(0, 1).toLowerCase(Locale.ROOT) + kind.substring(1);
        List<D> menu = Settings.shopMenu(bid);
        boolean food = Py.search(FOOD, type);
        D d = Dashboard.business(bid), inv = Automations.stock(bid);
        int pend = d.d("orders").i("pending");
        if (pend > 0) out.add("Which of my " + pend + " waiting order" + (pend > 1 ? "s" : "") + " should I prepare first?");
        inv.keySet().stream().filter(m -> low(inv.d(m))).findFirst().ifPresent(m -> out.add(m + " is running low — where can I buy it cheapest" + near + "?"));
        d.ds("problems").stream().filter(p -> p.s("level").equals("critical") && p.b("ask")).findFirst().ifPresent(p -> {
            if (pend == 0 || !p.s("title").toLowerCase(Locale.ROOT).contains("order")) out.add(p.s("ask"));
        });
        if (d.d("progress").b("approvals_waiting")) out.add("Which supplier orders are waiting for my OK, and should I approve them?");
        List<D> prods = d.ds("products");
        String item = !menu.isEmpty() ? menu.get(0).s("item") : !prods.isEmpty() ? prods.get(0).s("name") : kind;
        if (d.b("kpis")) {
            out.add("Show my revenue by day as a chart");
            if (prods.size() >= 2) out.add("Is " + prods.get(0).s("name") + " or " + prods.get(1).s("name") + " making me more profit?");
            out.add("Which day of the week is my busiest?");
        } else {
            out.add(!menu.isEmpty() ? "Record a sale: 5 " + item + " at RM" + f2(menu.get(0).f("price")) + " each" : "Help me set my " + (food ? "menu" : "product list") + " and prices for " + kind);
            out.add("Who sells " + kind + near + ", and at what price?");
        }
        if (food) {
            out.add("What permits do I need to sell " + kind + at + "?");
            for (String[] g : INGREDIENTS) {
                if (!Py.search("(?i)" + g[0], type)) continue;
                out.add("Find the cheapest suppliers for " + g[1] + near);
                break;
            }
        }
        if (Py.search("(?i)shopee|lazada|online|shop", type)) {
            out.add(Settings.connected(bid, "shopee") ? "Show my Shopee reviews" : "Connect my Shopee shop and show my reviews");
            out.add("How can I get more online orders for my " + item + "?");
        }
        out.add("Write an Instagram post for my " + item);
        if (customers(bid).size() >= 3) out.add("Who are my best customers, and how do I bring them back?");
        out.add(b.b("goal") ? "Am I on track for my goal: " + b.s("goal") + "?" : "Help me set a realistic goal for this month");
        return Py.first(new ArrayList<>(out), 6);
    }

    // ------------------------------------------------------------ the snapshot every prompt gets
    private static String join(List<D> rows, int n, Function<D, String> f) {
        return rows.stream().limit(n).map(f).collect(Collectors.joining("; "));
    }

    public static String snapshot(String bid) {
        List<String> l = new ArrayList<>();
        if (bid.equals(Workspace.ALL)) {
            D a = Dashboard.all();
            return "Scope: ALL businesses. " + join(a.ds("businesses"), 99, r -> r.s("name") + " (id " + r.s("id") + "): revenue " + (r.get("revenue") == null ? "no sales data" : r.s("revenue")) + ", "
                    + r.s("orders_pending") + " orders waiting, " + r.s("critical") + " urgent") + "\nTop problems: " + join(a.ds("top_problems"), 5, p -> "[" + p.s("business") + "] " + p.s("title"));
        }
        D b = Workspace.biz(bid), d = Dashboard.business(bid), k = d.d("kpis"), o = d.d("orders"), pr = d.d("progress");
        l.add("Business id: " + bid + " — " + b.s("name") + " (" + b.s("type") + "), area " + b.s("area") + ". Goal: " + b.s("goal", "not set") + ".");
        if (!k.isEmpty()) {
            l.add("Numbers (" + d.d("period").s("start") + " → " + d.d("period").s("end") + "): revenue MYR " + f2(k.f("revenue")) + ", gross profit MYR " + f2(k.f("gross_profit")) + " (" + k.s("gross_margin_pct") + "%), "
                    + k.s("orders") + " orders, avg order MYR " + f2(k.f("avg_order_value")) + ", expenses MYR " + f2(k.f("expenses")) + ", kept after expenses MYR " + f2(k.f("operating_profit")) + ", last 7 days MYR "
                    + f2(k.f("last7_revenue")) + " vs previous 7 MYR " + f2(k.f("prev7_revenue")) + ".");
            l.add("Products (revenue / profit / sold): " + join(d.ds("products"), 8, p -> p.s("name") + " " + f2(p.f("revenue")) + "/" + f2(p.f("profit")) + "/" + p.s("units")));
            List<D> wk = d.ds("weekdays"), days = d.ds("daily").stream().filter(x -> x.b("revenue")).toList();
            D busy = pick(wk, "avg_revenue", 1), quiet = pick(wk, "avg_revenue", -1);
            l.add("Weekdays (average revenue per day / total): " + join(wk, 7, w -> w.s("day") + " " + f2(w.f("avg_revenue")) + "/" + f2(w.f("revenue"))) + ". Busiest by average: " + busy.s("day") + " (MYR "
                    + f2(busy.f("avg_revenue")) + "); quietest: " + quiet.s("day") + " (MYR " + f2(quiet.f("avg_revenue")) + ").");
            if (!days.isEmpty()) {
                D hi = pick(days, "revenue", 1), lo = pick(days, "revenue", -1);
                String zero = d.ds("daily").stream().filter(x -> !x.b("revenue")).map(x -> x.s("date")).collect(Collectors.joining(", "));
                l.add("Best single day " + hi.s("date") + " MYR " + f2(hi.f("revenue")) + "; lowest selling day " + lo.s("date") + " MYR " + f2(lo.f("revenue")) + "; days with no sales: " + (zero.isEmpty() ? "none" : zero) + ".");
            }
            if (d.b("expenses_by_category")) l.add("Expenses by category: " + join(d.ds("expenses_by_category"), 99, e -> e.s("category") + " " + f2(e.f("amount"))));
            if (d.b("stock")) l.add("Stock (days left / state): " + join(d.ds("stock"), 99, s -> s.s("name") + " " + (s.get("days") == null ? "?" : s.s("days")) + "/" + s.s("state")));
        } else l.add("No sales records yet.");
        l.add("Customer orders: " + o.s("pending") + " waiting (MYR " + f2(o.f("pending_value")) + "), " + o.s("done") + " done.");
        for (D x : Py.first(Inbox.orders(bid, "pending"), 6)) l.add("  - waiting order " + x.s("id") + ": " + x.s("customer") + " via " + x.s("channel") + ", MYR " + x.s("total") + ", " + items(x));
        List<D> cs = customers(bid), rv = reviews(bid), menu = Settings.shopMenu(bid), con = Settings.connections(bid);
        l.add("Customers on file: " + cs.size() + (cs.isEmpty() ? "" : " — " + join(cs, 6, c -> c.s("name") + " (" + c.s("orders") + " orders, MYR " + f2(c.f("spent")) + ")")));
        if (!rv.isEmpty()) {
            l.add("Reviews: " + rv.size() + ", average " + f2(average(rv)) + " ★; lowest: "
                    + join(sorted(rv, Comparator.comparing(r -> r.f("rating"))), 2, r -> r.s("rating") + "★ " + r.s("item") + " (" + r.s("platform") + "): " + r.s("text")));
        }
        l.add("Connected apps: " + con.stream().filter(c -> c.b("connected")).map(c -> c.s("name")).collect(Collectors.joining(", ")) + ". Not connected: "
                + con.stream().filter(c -> !c.b("connected")).map(c -> c.s("id")).collect(Collectors.joining(", ")) + ".");
        l.add("Online shop menu: " + (menu.isEmpty() ? "empty" : join(menu, 99, m -> m.s("item") + " MYR " + f2(m.f("price")) + (m.get("cost") == null ? "" : " (cost " + f2(m.f("cost")) + ")"))));
        D th = Inbox.threads(bid), mf = Money.ledger(bid), t = mf.d("totals"), inv = Automations.stock(bid), ap = Automations.autopost(bid);
        l.add("Online Requests: " + th.s("unread") + " unread message(s) across " + th.l("threads").size() + " chat(s).");
        l.add("Money Flow: in MYR " + f2(t.f("in")) + ", out MYR " + f2(t.f("out")) + ", net MYR " + f2(t.f("net")) + ". In by method: " + join(mf.ds("in_by_method"), 99, x -> x.s("method") + " " + f2(x.f("amount")))
                + ". Out by category: " + join(mf.ds("out_by_category"), 6, x -> x.s("category") + " " + f2(x.f("amount"))) + ".");
        String low = inv.keySet().stream().filter(m -> low(inv.d(m))).limit(8).map(m -> m + " " + inv.d(m).s("qty") + inv.d(m).s("unit") + " (low level " + inv.d(m).s("threshold") + ")").collect(Collectors.joining("; "));
        l.add("Inventory: " + inv.size() + " ingredient(s)" + (low.isEmpty() ? "; none low" : "; LOW: " + low) + ".");
        l.add("Auto-post: " + (ap.b("enabled") ? "ON every " + ap.s("every_days") + " day(s) at " + ap.s("time") + " (" + ap.s("focus") + "), next " + ap.s("next_at") : "off") + ".");
        l.add("Top problems on the dashboard: " + join(d.ds("problems"), 4, p -> p.s("title")));
        l.add("Roadmap: " + pr.s("todos_done") + "/" + pr.s("todos_total") + " plan steps done, " + pr.s("checkpoints") + " checkpoints, " + pr.s("approvals_waiting") + " supplier orders waiting for OK.");
        return String.join("\n", l);
    }

    /** The first row with the highest (sign 1) or lowest (sign -1) value. */
    private static D pick(List<D> rows, String key, int sign) {
        D best = rows.get(0);
        for (D r : rows) if (sign * r.f(key) > sign * best.f(key)) best = r;
        return best;
    }

    // ------------------------------------------------------------ actions the chat can run
    private static D ok(String text, Object undo) {
        return D.of("ok", true, "text", text, "undo", undo);
    }

    private static D no(String text) {
        return D.of("ok", false, "text", text);
    }

    /** Null for a missing or empty value. */
    private static Object val(D act, String key) {
        Object v = act.get(key);
        return v == null || "".equals(v) ? null : v;
    }

    /** Runs one in-app action: {ok, text, undo?}. Bad input comes back as ok:false. */
    public static D execute(String bid, D act) {
        String t = act.s("type");
        if (bid.equals(Workspace.ALL)) return no("Open a single business first — this action belongs to one business.");
        try {
            return switch (t) {
                case "record_customer", "update_customer" -> {
                    Saved r = addCustomer(bid, act);
                    D c = r.customer;
                    yield ok((r.before == null ? "Saved" : "Updated") + " customer " + c.s("name") + (c.b("phone") ? " · " + c.s("phone") : "") + (c.b("notes") ? " · " + c.s("notes") : ""),
                            r.before == null ? D.of("type", "delete_customer", "id", c.s("id")) : D.of("type", "restore_customer", "row", r.before));
                }
                case "delete_customer" -> {
                    D hit = deleteCustomer(bid, act.s("id", act.s("name")));
                    yield hit == null ? no("No saved customer with that name.") : ok("Removed customer " + hit.s("name"), D.of("type", "restore_customer", "row", hit));
                }
                case "record_sale" -> {
                    D s = Settings.addSale(bid, act);
                    yield ok("Recorded sale: " + s.s("qty") + "× " + s.s("item") + " @ MYR " + f2(s.f("price")) + " on " + s.s("date"), D.of("type", "delete_sale", "id", s.s("id")));
                }
                case "set_menu_item" -> {
                    List<D> before = Settings.shopMenu(bid), rows = new ArrayList<>(before.stream().map(D::new).toList());
                    String name = act.s("item").trim();
                    D hit = rows.stream().filter(m -> m.s("item").equalsIgnoreCase(name)).findFirst().orElse(null);
                    if (act.b("remove")) rows.remove(hit);
                    else if (hit == null) rows.add(D.of("item", name, "price", act.get("price"), "cost", act.get("cost"), "note", act.s("note")));
                    else for (String k : List.of("price", "cost", "note")) if (val(act, k) != null) hit.put(k, act.get(k));
                    Settings.saveShopMenu(bid, rows);
                    yield ok((act.b("remove") ? "Removed " : hit != null ? "Updated " : "Added ") + name + " on your shop menu", D.of("type", "restore_menu", "rows", before));
                }
                case "connect_app", "disconnect_app" -> {
                    String app = act.s("app").toLowerCase(Locale.ROOT).replace(" ", "");
                    D prev = Settings.connections(bid).stream().filter(c -> c.s("id").equals(app)).findFirst().orElse(null);
                    if (prev == null) yield no("Enterprise Buddy can't connect to '" + act.s("app") + "' yet.");
                    D c = connect(bid, app, t.equals("connect_app"), act.s("handle", prev.s("handle")));
                    yield ok((c.b("connected") ? "Connected " : "Disconnected ") + c.s("name") + (c.b("live") ? "" : " (simulated link)") + (c.b("connected") && c.b("handle") ? " as " + c.s("handle") : ""),
                            D.of("type", "set_connection", "app", app, "connected", prev.get("connected"), "handle", prev.s("handle")));
                }
                case "complete_order" -> {
                    String id = act.s("order_id");
                    D o = Inbox.setOrderStatus(id, "done");
                    yield ok("Marked order " + id + " (" + o.s("customer") + ", MYR " + o.s("total") + ") as done", D.of("type", "order_status", "id", id, "status", "pending"));
                }
                case "record_money" -> {
                    D r = Money.addEntry(bid, act);
                    yield ok("Recorded money " + r.s("direction") + ": MYR " + f2(r.f("amount")) + " · " + Money.METHODS.s(r.s("method")) + " · " + r.s("category") + (r.b("note") ? " · " + r.s("note") : "")
                            + (r.b("material") ? " (+" + Py.g(r.f("qty")) + " " + r.s("unit") + " " + r.s("material") + " to inventory)" : ""), D.of("type", "delete_money", "id", r.s("id")));
                }
                case "add_ingredient", "set_stock" -> {
                    String mat = cut(act.s("material", act.s("name")).trim(), 60);
                    if (mat.isEmpty()) yield no("Which ingredient?");
                    D before = Automations.stockOf(bid, mat) == null ? null : new D(Automations.stockOf(bid, mat));
                    Object qty = val(act, "qty");
                    Automations.setStock(bid, mat, D.of("qty", qty == null && before == null ? (Object) 0 : qty, "threshold", val(act, "threshold"), "unit", act.get("unit"), "supplier", act.get("supplier"),
                            "phone", act.get("phone"), "supplier_url", act.get("supplier_url"), "price_note", act.get("price_note"), "planned_by", act.s("_by").equals("agent") ? "agent" : act.get("planned_by")));
                    D s = Automations.stockOf(bid, mat);
                    yield ok((before == null ? "Added " : "Updated ") + mat + " in Inventory: " + Py.g(s.f("qty")) + " " + s.s("unit") + (s.b("threshold") ? ", low level " + Py.g(s.f("threshold")) : ""),
                            D.of("type", "restore_stock", "material", mat, "row", before));
                }
                case "remove_ingredient" -> {
                    String mat = act.s("material").trim();
                    D hit = Automations.removeStock(bid, mat);
                    yield hit == null ? no("No " + mat + " in Inventory.") : ok("Removed " + mat + " from Inventory", D.of("type", "restore_stock", "material", mat, "row", hit));
                }
                case "record_order" -> recordOrder(bid, act);
                case "create_post" -> {
                    D r = Social.createPost(bid, act), p = r.d("post");
                    String cap = p.s("caption");
                    yield ok((p.b("scheduled_for") ? "Scheduled for " + cut(p.s("scheduled_for"), 16).replace("T", " ") : "Posted") + " on " + String.join(", ", p.strs("platforms")) + ": " + cut(cap, 80)
                            + (cap.length() > 80 ? "…" : ""), D.of("type", "delete_post", "id", p.s("id"))).set("post", D.of("id", p.s("id"), "caption", cap, "hashtags", p.l("hashtags"), "image", r.s("image"),
                            "status", p.s("status"), "scheduled_for", p.get("scheduled_for"), "platforms", p.get("platforms"), "image_source", r.s("image_source")));
                }
                case "set_autopost" -> {
                    D before = new D(Automations.autopost(bid)), old = new D(), cfg = Automations.setAutopost(bid, act);
                    for (String k : List.of("enabled", "every_days", "time", "focus", "platforms")) old.put(k, before.get(k));
                    Social.replan(bid);
                    String focus = D.of("rotate", "each menu item in turn", "best_seller", "your best seller", "slow_seller", "your slowest seller").s(cfg.s("focus"));
                    yield ok(cfg.b("enabled") ? "Auto-posting ON: every " + cfg.s("every_days") + " day(s) at " + cfg.s("time") + " on " + String.join(", ", cfg.strs("platforms")) + ", featuring " + focus + " — next post "
                            + cut(cfg.s("next_at"), 16).replace("T", " ") : "Auto-posting turned off", D.of("type", "autopost", "cfg", old));
                }
                case "set_goal" -> {
                    String prev = Workspace.biz(bid).s("goal");
                    Workspace.setGoal(bid, act.s("goal"));
                    yield ok("Goal set: " + cut(act.s("goal"), 120), D.of("type", "set_goal", "goal", prev));
                }
                default -> no("Unknown action '" + t + "'.");
            };
        } catch (RuntimeException e) {
            return no("Couldn't do '" + t + "': " + Py.msg(e));
        }
    }

    /** Connects or disconnects an app; a new marketplace or payment link also pulls in its (synthetic) history. */
    public static D connect(String bid, String app, boolean on, String handle) {
        D c = Settings.setConnection(bid, app, on, handle);
        if (on && c.s("kind").equals("merchant") && !app.equals("shop")) seedReviews(bid, app);
        if (on && c.s("kind").equals("payments")) Money.seedFeed(bid, app);
        return c;
    }

    private static D recordOrder(String bid, D act) {
        List<D> items = new ArrayList<>(), menu = Settings.shopMenu(bid);
        List<String> unknown = new ArrayList<>();
        double total = 0;
        for (D it : act.onlyDicts("items")) {
            String name = it.s("item").trim(), key = name.toLowerCase(Locale.ROOT);
            int q = Math.max(1, it.i("qty", 1));
            D m = name.isEmpty() ? null : menu.stream().filter(x -> x.s("item").equalsIgnoreCase(name)).findFirst().orElseGet(() -> menu.stream().filter(x -> {
                String k = x.s("item").toLowerCase(Locale.ROOT);
                return k.contains(key) || key.contains(k);
            }).findFirst().orElse(null));
            Object own = val(it, "price");
            if (own == null && m == null) {
                unknown.add(name);
                continue;
            }
            double price = own != null ? Py.flt(own) : m.f("price");
            if (!(price >= 0) || Double.isInfinite(price)) throw new IllegalArgumentException("the price of " + name + " is not valid");
            total += price * q;
            items.add(D.of("item", own == null ? m.s("item") : name, "qty", q, "price", f2(price), "line_total", f2(price * q)));
        }
        if (items.isEmpty()) return no("No priced items — add the price or put the item on the shop menu." + (unknown.isEmpty() ? "" : " Unknown: " + String.join(", ", unknown)));
        if (act.s("customer").isBlank()) return no("Whose order is it? Give a customer name.");
        D o = Inbox.addOrder(D.of("business_id", bid, "channel", cut(act.s("channel", "manual"), 20), "customer", cut(act.s("customer"), 60), "phone", cut(act.s("phone"), 20), "items", items, "total", f2(total),
                "fulfilment", act.s("fulfilment", "pickup"), "when", cut(act.s("when"), 40), "notes", cut(act.s("notes"), 200), "source", "manual entry", "status", act.b("done") ? "done" : "pending"));
        return ok("Recorded order " + o.s("id") + " for " + o.s("customer") + ": " + items(o) + " = MYR " + f2(total) + (unknown.isEmpty() ? "" : " (skipped unknown: " + String.join(", ", unknown) + ")"),
                D.of("type", "order_status", "id", o.s("id"), "status", "cancelled"));
    }

    public static void undo(String bid, D u) {
        switch (u.s("type")) {
            case "delete_customer" -> deleteCustomer(bid, u.s("id"));
            case "restore_customer" -> restoreCustomer(u.d("row"));
            case "delete_sale" -> Settings.deleteSale(u.s("id"));
            case "restore_menu" -> Settings.saveShopMenu(bid, u.ds("rows"));
            case "set_connection" -> Settings.setConnection(bid, u.s("app"), u.b("connected"), u.s("handle"));
            case "order_status" -> Inbox.setOrderStatus(u.s("id"), u.s("status"));
            case "set_goal" -> Workspace.setGoal(bid, u.s("goal"));
            case "delete_money" -> Money.deleteEntry(u.s("id"));
            case "restore_stock" -> {
                if (u.b("row")) Automations.setStock(bid, u.s("material"), u.d("row"));
                else Automations.removeStock(bid, u.s("material"));
            }
            case "autopost" -> {
                Automations.setAutopost(bid, u.d("cfg"));
                Social.replan(bid);
            }
            case "delete_post" -> Social.deletePost(u.s("id"));
            default -> throw new IllegalArgumentException("nothing to undo");
        }
    }
}
