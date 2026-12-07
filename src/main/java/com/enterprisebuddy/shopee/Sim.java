package com.enterprisebuddy.shopee;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.zip.GZIPInputStream;

/**
 * Mock Shopee marketplace: one SQLite world with a simulated clock. A time-stepped engine turns traffic into views, carts and orders
 * (price elasticity, perceived rating, listing quality, boosts, campaign days); scheduled events drive payment, shipping, tracking,
 * issues, returns, reviews and chats. The shop has deliberately planted problems for the agent to find. Every surface (storefront,
 * Seller Centre, the agent) calls the same service functions. Timestamps are unix seconds of simulated time (UTC+8).
 *
 * Everything that touches the database or the clock is synchronized on this class.
 */
public final class Sim {
    private Sim() {}

    public static final int HOUR = 3600, DAY = 86400, DEMO_BUYER = 1;
    private static final int SHOP_ID = 880011;

    public static class ShopeeError extends RuntimeException {
        public final String code;

        public ShopeeError(String code, String message) {
            super(message);
            this.code = code;
        }
    }

    private static ShopeeError err(String code, String message) {
        return new ShopeeError(code, message);
    }

    private static D need(D row, String message) {
        if (row == null) throw err("error_not_found", message);
        return row;
    }

    // ------------------------------------------------------------ database
    private static Connection conn;
    private static int depth;
    private static D text;

    private static Path file() {
        return Disk.path("data/shopee/shopee.db");
    }

    private static synchronized D text() {
        if (text == null) text = Disk.json(Disk.path("data/shopee/sim_text.json"));
        return text;
    }

    private static Connection open(Path p) throws SQLException {
        return DriverManager.getConnection("jdbc:sqlite:" + p.toAbsolutePath());
    }

    /** Creates the world from the seed, lined up so simulated "now" is just before real now. */
    public static synchronized void install(boolean force) {
        Path db = file();
        if (Files.exists(db) && !force) return;
        try {
            close();
            Path tmp = db.resolveSibling("shopee.tmp");
            try (InputStream in = new GZIPInputStream(Files.newInputStream(Disk.path("data/shopee/shopee_seed.db.gz")))) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            conn = open(tmp);
            run("BEGIN");
            shiftWorld((int) Math.floorDiv(System.currentTimeMillis() / 1000 - Py.lng(getMeta("sim_now", 0)), DAY));
            setMeta("speed", 1);
            setMeta("paused", false);
            run("COMMIT");
            close();
            for (String s : List.of("shopee.db-wal", "shopee.db-shm")) Files.deleteIfExists(db.resolveSibling(s));
            Files.move(tmp, db, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException("cannot install the Shopee world: " + Py.msg(e), e);
        }
        loaded = false;
        pool = null;
        ratingsAt = -1;
    }

    /** Closes the database (shutdown, reset). The next call reopens it. */
    public static synchronized void close() {
        try {
            if (conn != null) conn.close();
        } catch (SQLException ignored) {
            // nothing left to save
        }
        conn = null;
    }

    /** Writes a consistent copy of the live world. */
    public static synchronized void backup(Path target) throws IOException {
        Files.deleteIfExists(target);
        run("VACUUM INTO ?", target.toAbsolutePath().toString());
    }

    /** Moves the whole world by whole days, so date keys stay valid. */
    private static void shiftWorld(int days) {
        long d = (long) days * DAY;
        String[] cols = {"shop:joined_time", "items:create_time,update_time,boost_until", "price_history:changed_at",
                "orders:create_time,update_time,pay_time,ship_by_date,ship_time,pickup_time,delivered_time,complete_time", "tracking_events:ts", "returns:create_time,update_time,due_date",
                "comments:create_time,reply_time", "conversations:last_message_time,last_buyer_message_time", "messages:created_timestamp", "carts:added_time", "sched:due", "penalties:ts", "events:ts"};
        for (String t : cols) {
            String[] p = t.split(":");
            for (String c : p[1].split(",")) run("UPDATE " + p[0] + " SET " + c + " = " + c + " + ? WHERE " + c + " IS NOT NULL AND " + c + " > 0", d);
        }
        run("CREATE TEMP TABLE ids AS SELECT item_id, date(date, ?) date, views, add_to_cart, orders, units, sales FROM item_daily_stats", (days >= 0 ? "+" : "") + days + " days");
        run("DELETE FROM item_daily_stats");
        run("INSERT INTO item_daily_stats SELECT * FROM ids");
        run("DROP TABLE ids");
        for (String k : List.of("epoch", "sim_now")) setMeta(k, Py.lng(getMeta(k, 0)) + d);
        List<D> mods = modifiers();
        for (D m : mods) m.put("until", m.lng("until") + d);
        setMeta("modifiers", mods);
        D dis = disruption();
        for (String k : List.copyOf(dis.keySet())) dis.put(k, dis.lng(k) + d);
        setMeta("disruption", dis);
    }

    private static Connection db() throws SQLException {
        if (conn == null) {
            install(false);
            conn = open(file());
            try (var s = conn.createStatement()) {
                s.execute("PRAGMA journal_mode = WAL");
                s.execute("PRAGMA synchronous = NORMAL");
                s.execute("PRAGMA busy_timeout = 15000");
            }
        }
        return conn;
    }

    private static PreparedStatement prepare(String sql, Object[] args) throws SQLException {
        PreparedStatement s = db().prepareStatement(sql);
        for (int i = 0; i < args.length; i++) s.setObject(i + 1, args[i]);
        return s;
    }

    public static synchronized List<D> all(String sql, Object... args) {
        try (PreparedStatement s = prepare(sql, args); ResultSet r = s.executeQuery()) {
            ResultSetMetaData m = r.getMetaData();
            List<D> out = new ArrayList<>();
            while (r.next()) {
                D row = new D();
                for (int i = 1; i <= m.getColumnCount(); i++) row.put(m.getColumnLabel(i), r.getObject(i));
                out.add(row);
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Shopee database: " + e.getMessage(), e);
        }
    }

    /** The first row, or null. */
    public static D get(String sql, Object... args) {
        List<D> rows = all(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    static int count(String from, Object... args) {
        return get("SELECT COUNT(*) n FROM " + from, args).i("n");
    }

    public static synchronized void run(String sql, Object... args) {
        try (PreparedStatement s = prepare(sql, args)) {
            s.execute();
        } catch (SQLException e) {
            throw new IllegalStateException("Shopee database: " + e.getMessage(), e);
        }
    }

    private static long insert(String sql, Object... args) {
        run(sql, args);
        return get("SELECT last_insert_rowid() id").lng("id");
    }

    /** Runs work in one transaction; nested calls join the outer one. */
    private static synchronized void tx(Runnable work) {
        if (depth == 0) run("BEGIN IMMEDIATE");
        depth++;
        boolean ok = false;
        try {
            work.run();
            ok = true;
        } finally {
            if (--depth == 0) run(ok ? "COMMIT" : "ROLLBACK");
        }
    }

    /** A JSON object stored in a column. */
    static D jo(Object s) {
        return parse(s) instanceof D d ? d : new D();
    }

    static Object parse(Object s) {
        try {
            return Py.s(s).isEmpty() ? null : Json.parse(Py.s(s));
        } catch (Json.JsonException e) {
            return null;
        }
    }

    private static Object getMeta(String key, Object def) {
        D r = get("SELECT value FROM meta WHERE key = ?", key);
        Object v = r == null ? null : parse(r.get("value"));
        return v == null ? def : v;
    }

    private static void setMeta(String key, Object value) {
        run("INSERT INTO meta(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", key, Json.dumps(value));
    }

    // ------------------------------------------------------------ clock, time, randomness
    private static boolean loaded, paused;
    private static long clock;
    private static double speed = 1;

    private static void loadClock() {
        if (loaded) return;
        clock = Py.lng(getMeta("sim_now", System.currentTimeMillis() / 1000));
        speed = Py.num(getMeta("speed", 1));
        paused = Py.truthy(getMeta("paused", false));
        loaded = true;
    }

    private static void saveClock() {
        setMeta("sim_now", clock);
        setMeta("speed", speed);
        setMeta("paused", paused);
    }

    public static synchronized long now() {
        loadClock();
        return clock;
    }

    public static OffsetDateTime local(long ts) {
        return OffsetDateTime.ofInstant(Instant.ofEpochSecond(ts), Py.MY);
    }

    public static String dateKey(long ts) {
        return local(ts).toLocalDate().toString();
    }

    static String stamp(long ts, String pattern) {
        return local(ts).format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
    }

    private static final Random RNG = new Random();

    private static boolean chance(double p) {
        return RNG.nextDouble() < p;
    }

    private static <T> T pick(List<T> a) {
        return a.get(RNG.nextInt(a.size()));
    }

    private static String phrase(String key) {
        return pick(text().strs(key));
    }

    private static <T> T weighted(List<T> a, ToDoubleFunction<T> w) {
        double r = RNG.nextDouble() * a.stream().mapToDouble(w).sum();
        for (T t : a) if ((r -= w.applyAsDouble(t)) <= 0) return t;
        return a.get(a.size() - 1);
    }

    /** weighted(5, 76, 4, 21): value, weight, value, weight ... */
    private static int weighted(int... vw) {
        List<Integer> at = new ArrayList<>();
        for (int i = 0; i < vw.length; i += 2) at.add(i);
        return vw[weighted(at, i -> vw[i + 1])];
    }

    private static long between(long lo, long hi) {
        return (long) Math.floor(lo + (hi - lo + 1) * RNG.nextDouble());
    }

    private static int poisson(double lam) {
        if (lam <= 0) return 0;
        if (lam > 30) return (int) Math.max(0, Math.round(lam + RNG.nextGaussian() * Math.sqrt(lam)));
        double l = Math.exp(-lam), p = 1;
        for (int k = 0; ; k++) if ((p *= RNG.nextDouble()) <= l) return k;
    }

    private static int binomial(int n, double p) {
        if (n > 60) return (int) Math.max(0, Math.min(n, Math.round(n * p + RNG.nextGaussian() * Math.sqrt(Math.max(1e-9, n * p * (1 - p))))));
        int k = 0;
        for (int i = 0; i < n; i++) if (chance(p)) k++;
        return k;
    }

    private static String code(int n, String alphabet) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < n; i++) s.append(alphabet.charAt(RNG.nextInt(alphabet.length())));
        return s.toString();
    }

    private static String fill(String tpl, Object... kv) {
        for (int i = 0; i < kv.length; i += 2) tpl = tpl.replace("{" + kv[i] + "}", String.valueOf(kv[i + 1]));
        return tpl;
    }

    static String cut(String s, int n) {
        return s.length() <= n ? s : Py.cut(s, n - 1) + "…";
    }

    private static String name(D it) {
        return cut(it.s("item_name"), 40);
    }

    // ------------------------------------------------------------ events (activity feed) and scheduler
    private static void emit(String type, String summary, Object... payload) {
        run("INSERT INTO events(ts, real_ts, type, summary, payload) VALUES(?,?,?,?,?)", now(), System.currentTimeMillis(), type, summary, Json.dumps(D.of(payload)));
    }

    static List<D> events(long since, int limit) {
        return all("SELECT id, ts, type, summary FROM events WHERE id > ? ORDER BY id DESC LIMIT ?", since, limit);
    }

    private static void schedule(long due, String kind, Object ref, Object... payload) {
        run("INSERT INTO sched(due, kind, ref, payload) VALUES(?,?,?,?)", due, kind, String.valueOf(ref), Json.dumps(D.of(payload)));
    }

    // ------------------------------------------------------------ products and ratings
    static D item(long id) {
        return get("SELECT * FROM items WHERE item_id = ?", id);
    }

    private static D itemOr(long id) {
        D it = item(id);
        return it == null ? new D() : it;
    }

    private static D model(long id) {
        return get("SELECT * FROM models WHERE model_id = ?", id);
    }

    static List<D> models(long itemId) {
        return all("SELECT * FROM models WHERE item_id = ? ORDER BY model_id", itemId);
    }

    static D itemRating(long id) {
        D it = get("SELECT base_rating, base_rating_count FROM items WHERE item_id = ?", id);
        long[] dist = new long[5];
        if (it != null) {
            double p5 = Math.min(0.95, Math.max(0.3, (it.f("base_rating") - 3.6) / 1.35));
            double[] w = {0.12 * (1 - p5), 0.08 * (1 - p5), 0.2 * (1 - p5), 0.6 * (1 - p5), p5};
            for (int i = 0; i < 5; i++) dist[i] = Py.round(w[i] * it.f("base_rating_count"));
        }
        for (D r : all("SELECT rating_star, COUNT(*) n FROM comments WHERE item_id = ? GROUP BY rating_star", id)) dist[r.i("rating_star") - 1] += r.lng("n");
        long n = 0, s = 0;
        for (int i = 0; i < 5; i++) {
            n += dist[i];
            s += dist[i] * (i + 1);
        }
        return D.of("rating_star", n == 0 ? 0 : Py.round((double) s / n, 2), "rating_count", n, "rating_count_by_star", Arrays.stream(dist).boxed().toList());
    }

    static D shopRating() {
        double n = 0, s = 0;
        for (D r : all("SELECT item_id FROM items WHERE item_status != 'DELETED'")) {
            D x = itemRating(r.lng("item_id"));
            n += x.f("rating_count");
            s += x.f("rating_star") * x.f("rating_count");
        }
        return D.of("rating_star", n == 0 ? 0 : Py.round(s / n, 2), "rating_count", (long) n);
    }

    /** What shoppers feel: the lifetime rating pulled towards recent reviews. */
    private static double perceivedRating(long id, long since) {
        double life = itemRating(id).f("rating_star");
        D rec = get("SELECT AVG(rating_star) avg, COUNT(*) n FROM comments WHERE item_id = ? AND create_time >= ?", id, since);
        if (!rec.b("n")) return life;
        double w = Math.min(0.5, rec.f("n") / 20);
        return life * (1 - w) + rec.f("avg") * w;
    }

    /** [traffic, conversion] factors of a listing's title and description. */
    private static double[] listingScore(String title, String desc) {
        String t = title.trim(), d = desc.trim();
        int len = t.length();
        double ts = len < 15 ? 0.25 : len < 35 ? 0.55 : len <= 120 && Py.words(t).size() >= 6 ? 1 : 0.8, ds = d.length() < 60 ? 0.25 : d.length() < 200 ? 0.55 : 0.85;
        long bullets = d.lines().filter(l -> Py.match("\\s*([-•✔✅▪*]|\\d+\\.)", l) != null).count();
        ds = Math.min(1, ds + (bullets >= 3 ? 0.1 : 0) + (Py.search("(?i)\\d+\\s?(cm|mm|ml|g|kg|inch|\"|tc|gsm|mah|w)\\b", d) ? 0.05 : 0));
        return new double[]{0.65 + 0.35 * ts, 0.5 + 0.5 * ds};
    }

    private static void bump(long id, long ts, int views, int carts, int orders, int units, double sales) {
        run("INSERT INTO item_daily_stats(item_id, date, views, add_to_cart, orders, units, sales) VALUES(?,?,?,?,?,?,?) ON CONFLICT(item_id, date) DO UPDATE SET views = views + excluded.views,"
                + " add_to_cart = add_to_cart + excluded.add_to_cart, orders = orders + excluded.orders, units = units + excluded.units, sales = sales + excluded.sales", id, dateKey(ts), views, carts, orders, units, sales);
    }

    private static D ownModel(long itemId, Object modelId) {
        D m = model(Py.lng(modelId));
        if (m == null || m.lng("item_id") != itemId) throw err("error_param", "model " + Py.s(modelId) + " does not belong to item " + itemId);
        return m;
    }

    /** prices: [{model_id, original_price}], the new selling price per model. */
    static void updatePrice(long id, List<D> prices, String source) {
        D it = need(item(id), "item " + id + " not found");
        long t = now();
        tx(() -> {
            for (D p : prices) {
                D m = ownModel(id, p.get("model_id"));
                double v = Py.round(p.f("original_price", -1), 2);
                if (!(v >= 0.1 && v <= 100000)) throw err("error_param", "price out of range");
                if (Math.abs(v - m.f("price")) < 0.005) continue;
                run("INSERT INTO price_history(item_id, model_id, old_price, new_price, changed_at, source) VALUES(?,?,?,?,?,?)", id, m.get("model_id"), m.get("price"), v, t, source);
                run("UPDATE models SET price = ?, original_price = MAX(original_price, ?) WHERE model_id = ?", v, v, m.get("model_id"));
            }
            run("UPDATE items SET update_time = ? WHERE item_id = ?", t, id);
        });
        emit("product.price", "Price updated on “" + name(it) + "” via " + source, "item_id", id);
    }

    /** stock: [{model_id, add}] adds units on top of live stock, [{model_id, stock}] sets it. */
    static void updateStock(long id, List<D> stock, String source) {
        D it = need(item(id), "item " + id + " not found");
        tx(() -> {
            for (D s : stock) {
                D m = ownModel(id, s.get("model_id"));
                run("UPDATE models SET stock = ? WHERE model_id = ?", Math.max(0, s.containsKey("add") ? m.lng("stock") + s.lng("add") : s.lng("stock")), m.get("model_id"));
            }
            run("UPDATE items SET update_time = ? WHERE item_id = ?", now(), id);
        });
        emit("product.stock", "Stock updated on “" + name(it) + "” via " + source, "item_id", id);
    }

    static void updateItem(long id, D f, String source) {
        D it = need(item(id), "item " + id + " not found"), set = new D();
        if (f.get("item_name") != null) {
            String n = f.s("item_name").trim();
            if (n.length() < 10 || n.length() > 120) throw err("error_param", "item_name must be 10–120 characters");
            set.put("item_name", n);
        }
        if (f.get("description") != null) {
            String d = f.s("description").trim();
            if (d.length() < 20 || d.length() > 3000) throw err("error_param", "description must be 20–3000 characters");
            set.put("description", d);
        }
        String st = f.s("item_status");
        if (List.of("NORMAL", "UNLIST").contains(st)) set.put("item_status", st);
        if (set.isEmpty()) throw err("error_param", "nothing to update");
        update("items", "item_id", id, set.set("update_time", now()));
        emit("product.updated", "“" + name(it) + "” " + (st.equals("NORMAL") ? "listed again" : st.equals("UNLIST") ? "unlisted" : "listing updated") + " via " + source, "item_id", id);
    }

    /** UPDATE one row; the column names come from this class only. */
    private static void update(String table, String key, Object id, D set) {
        List<Object> args = new ArrayList<>(set.values());
        args.add(id);
        run("UPDATE " + table + " SET " + String.join(" = ?, ", set.keySet()) + " = ? WHERE " + key + " = ?", args.toArray());
    }

    static void boost(long id, String source) {
        D it = need(item(id), "item " + id + " not found");
        if (!it.s("item_status").equals("NORMAL")) throw err("error_item_not_available", "only live items can be boosted");
        if (it.lng("boost_until") <= now() && count("items WHERE boost_until > ?", now()) >= 5) throw err("error_boost_limit", "all 5 boost slots are in use");
        long until = now() + 4 * HOUR;
        run("UPDATE items SET boost_until = ? WHERE item_id = ?", until, id);
        schedule(until, "boost_end", id);
        emit("product.boost", "Boosted “" + name(it) + "” for 4h via " + source, "item_id", id);
    }

    // ------------------------------------------------------------ orders and logistics
    private static final List<String> CANCEL_REASONS = List.of("OUT_OF_STOCK", "CUSTOMER_REQUEST", "UNDELIVERABLE_AREA", "COD_NOT_SUPPORTED");

    static D order(String sn) {
        return get("SELECT * FROM orders WHERE order_sn = ?", sn);
    }

    /** The order when it is in one of these states, else null. */
    private static D orderIn(String sn, String... states) {
        D o = order(sn);
        return o != null && List.of(states).contains(o.s("order_status")) ? o : null;
    }

    static List<D> lines(String sn) {
        return all("SELECT * FROM order_items WHERE order_sn = ?", sn);
    }

    private static void setStatus(D o, String status, D extra, String summary) {
        String sn = o.s("order_sn");
        update("orders", "order_sn", sn, D.of("order_status", status, "update_time", now()).set(flat(extra)));
        emit("order.status", summary, "order_sn", sn, "from", o.s("order_status"), "to", status);
    }

    private static Object[] flat(D d) {
        List<Object> out = new ArrayList<>();
        d.forEach((k, v) -> {
            out.add(k);
            out.add(v);
        });
        return out.toArray();
    }

    private static void setSim(String sn, Object... kv) {
        D o = order(sn);
        if (o != null) run("UPDATE orders SET sim = ? WHERE order_sn = ?", Json.dumps(jo(o.get("sim")).set(kv)), sn);
    }

    private static void track(String sn, String status, String desc, String loc) {
        run("INSERT INTO tracking_events(order_sn, ts, logistics_status, description, location) VALUES(?,?,?,?,?)", sn, now(), status, desc, loc);
        run("UPDATE orders SET logistics_status = ? WHERE order_sn = ?", status, sn);
    }

    private static D carrier(String name) {
        List<D> all = text().ds("CARRIERS");
        return all.stream().filter(c -> c.s("name").equals(name)).findFirst().orElse(all.get(0));
    }

    private record Line(D model, D item, int qty) {}

    /** lines: [{model_id, quantity}]. Returns the order number. */
    static synchronized String createOrder(long buyerId, List<D> lines, String payment, String source, String message) {
        D buyer = get("SELECT * FROM buyers WHERE buyer_user_id = ?", buyerId);
        if (buyer == null) throw err("error_param", "buyer not found");
        long t = now();
        List<Line> rows = new ArrayList<>();
        for (D ln : lines) {
            D m = model(ln.lng("model_id"));
            if (m == null) throw err("error_param", "model " + ln.s("model_id") + " not found");
            D it = item(m.lng("item_id"));
            if (!it.s("item_status").equals("NORMAL")) throw err("error_item_not_available", it.s("item_name") + " is not available");
            int q = Math.max(1, ln.i("quantity", 1)), already = rows.stream().filter(r -> r.model.lng("model_id") == m.lng("model_id")).mapToInt(Line::qty).sum();
            if (m.i("stock") < q + already) throw err("error_out_of_stock", "Only " + m.s("stock") + " left for " + name(it) + " (" + m.s("model_name") + ")");
            rows.add(new Line(m, it, q));
        }
        if (rows.isEmpty()) throw err("error_param", "empty order");
        D car = weighted(text().ds("CARRIERS"), c -> c.f("w"));
        boolean east = buyer.s("region_group").equals("east"), cod = payment.equals("Cash on Delivery");
        double subtotal = Py.round(rows.stream().mapToDouble(r -> r.model.f("price") * r.qty).sum(), 2), ship = subtotal >= 30 ? 0 : east ? 8.9 : 4.9, total = Py.round(subtotal + ship, 2);
        String no;
        do no = stamp(t, "yyMMdd") + code(8, "ABCDEFGHJKLMNPQRSTUVWXYZ0123456789"); while (order(no) != null);
        String sn = no;
        int days = get("SELECT days_to_ship FROM shop LIMIT 1").i("days_to_ship", 2);
        D recipient = D.of("name", buyer.s("name"), "phone", buyer.s("phone"), "full_address", buyer.s("address") + ", " + buyer.s("zipcode") + " " + buyer.s("city") + ", " + buyer.s("state"), "city", buyer.s("city"),
                "state", buyer.s("state"), "zipcode", buyer.s("zipcode"), "region", "MY");
        tx(() -> {
            run("INSERT INTO orders(order_sn, shop_id, buyer_user_id, buyer_username, order_status, create_time, update_time, pay_time, ship_by_date, days_to_ship, payment_method, cod, currency, subtotal, total_amount,"
                            + " buyer_shipping_fee, actual_shipping_fee, shipping_carrier, recipient, message_to_seller, logistics_status, sim) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    sn, SHOP_ID, buyer.get("buyer_user_id"), buyer.s("username"), cod ? "READY_TO_SHIP" : "UNPAID", t, t, null, t + (long) days * DAY, days, payment, cod ? 1 : 0, "MYR", subtotal, total, ship,
                    Py.num(car.l("cost").get(east ? 1 : 0)), car.s("name"), Json.dumps(recipient), message, "LOGISTICS_NOT_START", "{}");
            for (Line r : rows) {
                D m = r.model, it = r.item;
                run("INSERT INTO order_items(order_sn, item_id, model_id, item_name, model_name, item_sku, model_sku, quantity, original_price, discounted_price) VALUES(?,?,?,?,?,?,?,?,?,?)", sn, it.get("item_id"),
                        m.get("model_id"), it.s("item_name"), m.s("model_name"), it.get("item_sku"), m.get("model_sku"), r.qty, m.get("original_price"), m.get("price"));
                run("UPDATE models SET stock = MAX(0, stock - ?) WHERE model_id = ?", r.qty, m.get("model_id"));
                bump(it.lng("item_id"), t, 0, 0, 1, r.qty, m.f("price") * r.qty);
            }
            emit("order.created", "New order " + sn + " from " + buyer.s("username") + " – RM" + Py.f2(total) + " (" + String.join(", ", rows.stream().map(r -> cut(r.item.s("item_name"), 28)).toList()) + ")",
                    "order_sn", sn, "total", total, "source", source);
            double roll = RNG.nextDouble();
            if (cod) readyToShip(order(sn));
            else if (source.equals("storefront")) markPaid(sn);
            else if (roll < 0.9) schedule(t + between(60, 3600), "pay", sn);
            else if (roll < 0.975) schedule(t + between(HOUR, 12 * HOUR), "pay", sn);
            else schedule(t + DAY, "unpaid_cancel", sn);
        });
        return sn;
    }

    private static void markPaid(String sn) {
        D o = orderIn(sn, "UNPAID");
        if (o == null) return;
        setStatus(o, "READY_TO_SHIP", D.of("pay_time", now(), "ship_by_date", now() + o.lng("days_to_ship") * DAY), "Order " + sn + " paid via " + o.s("payment_method") + " – ready to ship");
        readyToShip(order(sn));
    }

    private static void readyToShip(D o) {
        long t = now(), by = o.lng("ship_by_date");
        String sn = o.s("order_sn");
        if (chance(Py.num(getMeta("auto_ship_rate", 0.6)))) schedule(t + between(2 * HOUR, Math.max(3 * HOUR, Math.min(36 * HOUR, by - t - HOUR))), "auto_ship", sn);
        schedule(by, "ship_deadline", sn);
        schedule(by + 2 * DAY, "late_cancel", sn);
        if (chance(0.025)) schedule(t + between(HOUR, 20 * HOUR), "buyer_cancel_req", sn);
        if (chance(0.25)) schedule(t + between(26 * HOUR, 40 * HOUR), "buyer_msg", sn, "intent", "order_status");
    }

    static synchronized void ship(String sn, String by, String mode) {
        D o = need(order(sn), "order " + sn + " not found");
        if (o.s("order_status").equals("IN_CANCEL")) throw err("error_order_status", "order " + sn + " has a pending buyer cancellation request – respond to it first");
        if (!o.s("order_status").equals("READY_TO_SHIP")) throw err("error_order_status", "order " + sn + " is " + o.s("order_status") + ", cannot arrange shipment");
        D car = carrier(o.s("shipping_carrier"));
        long t = now();
        setStatus(o, "PROCESSED", D.of("tracking_number", car.s("prefix") + code(10, "0123456789") + (car.s("prefix").equals("ER") ? "MY" : ""), "ship_time", t, "shipped_by", by,
                "late_flag", t > o.lng("ship_by_date") ? 1 : o.get("late_flag")), "Order " + sn + " arranged for " + mode + " (" + car.s("name") + ") by " + by);
        track(sn, "LOGISTICS_REQUEST_CREATED", "Seller has arranged shipment. " + (mode.equals("pickup") ? "Courier will pick up the parcel." : "Parcel will be dropped off."), "Shah Alam");
        schedule(t + between(3 * HOUR, 20 * HOUR), "pickup", sn);
    }

    private static void pickup(String sn) {
        D o = orderIn(sn, "PROCESSED");
        if (o == null) return;
        D car = carrier(o.s("shipping_carrier"));
        double lost = car.f("lost"), stuck = lost + car.f("stuck") + (disruption().lng(car.s("name")) > now() ? 0.45 : 0), roll = RNG.nextDouble();
        String plan = roll < lost ? "lost" : roll < stuck ? "stuck" : roll < stuck + car.f("failed") ? "failed" : "normal";
        setStatus(o, "SHIPPED", D.of("pickup_time", now()), "Order " + sn + " picked up by " + car.s("name"));
        track(sn, "LOGISTICS_PICKUP_DONE", "Parcel has been picked up by " + car.s("name"), "Shah Alam");
        setSim(sn, "plan", plan, "step", 0);
        schedule(now() + between(4 * HOUR, 12 * HOUR), "track", sn);
    }

    private static void restoreStock(String sn) {
        for (D l : lines(sn)) run("UPDATE models SET stock = stock + ? WHERE model_id = ?", l.get("quantity"), l.get("model_id"));
    }

    static synchronized boolean confirmReceived(String sn, String by) {
        D o = orderIn(sn, "TO_CONFIRM_RECEIVE");
        if (o == null) return false;
        setStatus(o, "COMPLETED", D.of("complete_time", now()), "Order " + sn + " completed (" + (by.equals("buyer") ? "buyer confirmed receipt" : "auto-confirmed") + ")");
        return true;
    }

    static synchronized void sellerCancel(String sn, String reason, String by) {
        D o = need(order(sn), "order " + sn + " not found");
        if (!List.of("UNPAID", "READY_TO_SHIP").contains(o.s("order_status"))) throw err("error_order_status", "order " + sn + " is " + o.s("order_status") + ", cannot be cancelled by seller");
        if (!CANCEL_REASONS.contains(reason)) throw err("error_param", "cancel_reason must be one of " + String.join(", ", CANCEL_REASONS));
        boolean out = reason.equals("OUT_OF_STOCK");
        if (!out) restoreStock(sn);
        setStatus(o, "CANCELLED", D.of("cancel_by", "seller", "cancel_reason", reason, "note", "cancelled by " + by), "Order " + sn + " cancelled by seller (" + reason + ") via " + by);
        if (out) penalty("Non-fulfilment: seller cancelled order (out of stock)", sn);
    }

    static synchronized boolean buyerRequestCancel(String sn, String reason) {
        D o = orderIn(sn, "READY_TO_SHIP");
        if (o == null) return false;
        setStatus(o, "IN_CANCEL", D.of("buyer_cancel_reason", reason), "Buyer " + o.s("buyer_username") + " requested to cancel " + sn + ": “" + reason + "”");
        schedule(now() + DAY, "cancel_autoaccept", sn);
        return true;
    }

    /** Returns the new order status. */
    static synchronized String handleCancellation(String sn, String operation, String by) {
        D o = need(order(sn), "order " + sn + " not found");
        if (!o.s("order_status").equals("IN_CANCEL")) throw err("error_order_status", "order " + sn + " has no pending cancellation (status " + o.s("order_status") + ")");
        if (operation.equals("ACCEPT")) {
            restoreStock(sn);
            setStatus(o, "CANCELLED", D.of("cancel_by", "buyer", "cancel_reason", "BUYER_REQUEST", "note", "cancellation accepted by " + by), "Cancellation of " + sn + " accepted via " + by);
        } else if (operation.equals("REJECT")) {
            setStatus(o, "READY_TO_SHIP", D.of("note", "cancellation rejected by " + by), "Cancellation of " + sn + " rejected via " + by + " – order must ship");
        } else throw err("error_param", "operation must be ACCEPT or REJECT");
        return order(sn).s("order_status");
    }

    private static void penalty(String reason, String sn) {
        run("INSERT INTO penalties(ts, points, reason, order_sn) VALUES(?,?,?,?)", now(), 1, reason, sn);
        emit("shop.penalty", "Penalty +1: " + reason + " (" + sn + ")", "points", 1, "order_sn", sn);
    }

    // ------------------------------------------------------------ returns
    static D returnOf(String sn) {
        return get("SELECT * FROM returns WHERE return_sn = ?", sn);
    }

    private static D openReturn(String sn, String... states) {
        D r = need(returnOf(sn), "return " + sn + " not found");
        if (!List.of(states).contains(r.s("status"))) throw err("error_return_status", "return " + sn + " is " + r.s("status"));
        return r;
    }

    private static void setReturn(D r, String status, D extra, String summary) {
        update("returns", "return_sn", r.s("return_sn"), D.of("status", status, "update_time", now()).set(flat(extra)));
        emit("return.updated", summary, "return_sn", r.s("return_sn"), "status", status);
        D o = List.of("REFUND_PAID", "CLOSED").contains(status) ? orderIn(r.s("order_sn"), "TO_RETURN") : null;
        if (o != null) setStatus(o, "COMPLETED", D.of("complete_time", o.b("complete_time") ? o.get("complete_time") : now()), "Order " + o.s("order_sn") + " settled after return " + r.s("return_sn"));
    }

    static synchronized boolean requestReturn(String orderSn, String tag, String why) {
        D o = orderIn(orderSn, "TO_CONFIRM_RECEIVE", "COMPLETED");
        if (o == null || count("returns WHERE order_sn = ?", orderSn) > 0) return false;
        D ln = lines(orderSn).get(0), all = text().d("RETURN_REASONS"), rr = all.containsKey(tag) ? all.d(tag) : all.d("quality");
        long t = now();
        String sn = Py.cut(orderSn, 6) + "R" + code(8, "0123456789");
        double amount = Py.round(ln.f("discounted_price") * ln.i("quantity"), 2);
        run("INSERT INTO returns(return_sn, order_sn, buyer_user_id, buyer_username, item_id, model_id, reason, text_reason, status, refund_amount, create_time, update_time, due_date) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)",
                sn, orderSn, o.get("buyer_user_id"), o.s("buyer_username"), ln.get("item_id"), ln.get("model_id"), rr.s("reason"), why.isEmpty() ? rr.s("text") : why, "REQUESTED", amount, t, t, t + 3 * DAY);
        setStatus(o, "TO_RETURN", new D(), "Return/refund requested for " + orderSn + " by " + o.s("buyer_username") + ": " + rr.s("text"));
        emit("return.requested", "Return request " + sn + " (" + rr.s("reason") + ") – RM" + Py.f2(amount), "return_sn", sn);
        schedule(t + 3 * DAY, "return_autoaccept", sn);
        return true;
    }

    static synchronized D acceptReturn(String sn, String by) {
        D r = openReturn(sn, "REQUESTED", "PROCESSING");
        setReturn(r, "REFUND_PAID", D.of("resolution", "FULL_REFUND", "seller_note", "accepted by " + by), "Refund RM" + Py.f2(r.f("refund_amount")) + " paid for " + sn + " (accepted via " + by + ")");
        return D.of("return_sn", sn, "status", "REFUND_PAID", "refund_amount", r.get("refund_amount"));
    }

    static synchronized D offerRefund(String sn, double amount, String by) {
        D r = openReturn(sn, "REQUESTED");
        double a = Py.round(amount, 2);
        if (!(a > 0 && a < r.f("refund_amount"))) throw err("error_param", "offer must be between RM0.01 and RM" + Py.f2(r.f("refund_amount") - 0.01));
        setReturn(r, "PROCESSING", D.of("offered_amount", a, "seller_note", "partial refund offered by " + by), "Partial refund RM" + Py.f2(a) + " offered for " + sn + " via " + by);
        schedule(now() + between(2 * HOUR, 12 * HOUR), "return_offer_reply", sn);
        return D.of("return_sn", sn, "status", "PROCESSING", "offered_amount", a);
    }

    static synchronized D disputeReturn(String sn, String reason, String by) {
        D r = openReturn(sn, "REQUESTED", "PROCESSING");
        setReturn(r, "JUDGING", D.of("seller_note", "dispute via " + by + ": " + reason), "Return " + sn + " disputed via " + by + " – Shopee reviewing");
        schedule(now() + 2 * DAY, "return_judging", sn);
        return D.of("return_sn", sn, "status", "JUDGING");
    }

    // ------------------------------------------------------------ chat
    private static D conversation(long id) {
        return get("SELECT * FROM conversations WHERE conversation_id = ?", id);
    }

    static synchronized D conversationFor(long buyerId) {
        D c = get("SELECT * FROM conversations WHERE buyer_user_id = ?", buyerId);
        if (c != null) return c;
        D b = get("SELECT username FROM buyers WHERE buyer_user_id = ?", buyerId);
        if (b == null) throw err("error_param", "buyer not found");
        long id = 7_000_000_000L + buyerId * 13;
        run("INSERT INTO conversations(conversation_id, buyer_user_id, buyer_username, last_message_time, unread_count, awaiting_reply) VALUES(?,?,?,?,0,0)", id, buyerId, b.s("username"), now());
        return conversation(id);
    }

    static synchronized void buyerSend(long buyerId, String msg, String intent, String orderSn, Long itemId, String source, boolean followup) {
        D c = conversationFor(buyerId);
        long t = now(), cid = c.lng("conversation_id");
        String sql = "INSERT INTO messages(conversation_id, sender, message_type, content, created_timestamp, source, ref_order_sn, ref_item_id, intent) VALUES(?,'buyer',?,?,?,?,?,?,?)";
        if (orderSn != null) run(sql, cid, "order", Json.dumps(D.of("order_sn", orderSn)), t, source, orderSn, null, intent);
        else if (itemId != null) run(sql, cid, "item", Json.dumps(D.of("item_id", itemId)), t, source, null, itemId, intent);
        long mid = insert(sql, cid, "text", Json.dumps(D.of("text", msg)), t, source, orderSn, itemId, intent);
        run("UPDATE conversations SET last_message_time = ?, unread_count = unread_count + 1, last_buyer_message_time = ?, awaiting_reply = 1 WHERE conversation_id = ?", t, t, cid);
        emit("chat.buyer_message", "💬 " + c.s("buyer_username") + ": “" + cut(msg, 80) + "”", "conversation_id", cid, "message_id", mid);
        if (!followup && !source.equals("storefront") && chance(0.55)) schedule(t + between(5 * HOUR, 9 * HOUR), "buyer_followup", cid, "after", mid);
    }

    private static void buyerSend(D order, String msg, String intent) {
        buyerSend(order.lng("buyer_user_id"), msg, intent, order.s("order_sn"), null, "sim", false);
    }

    /** Returns the new message id. */
    public static synchronized long sellerSend(long cid, String msg, String source) {
        D c = need(conversation(cid), "conversation " + cid + " not found");
        String body = msg.trim();
        if (body.isEmpty()) throw err("error_param", "message content is empty");
        if (body.length() > 1000) throw err("error_param", "message too long (max 1000 characters)");
        long t = now(), mid = insert("INSERT INTO messages(conversation_id, sender, message_type, content, created_timestamp, source) VALUES(?,'seller','text',?,?,?)", cid, Json.dumps(D.of("text", body)), t, source);
        run("UPDATE conversations SET last_message_time = ?, unread_count = 0, awaiting_reply = 0 WHERE conversation_id = ?", t, cid);
        emit("chat.seller_message", "↩️ Reply to " + c.s("buyer_username") + " via " + source + ": “" + cut(body, 80) + "”", "conversation_id", cid);
        if (c.b("awaiting_reply") && chance(0.35)) schedule(t + between(HOUR / 2, 3 * HOUR), "buyer_reply", cid);
        return mid;
    }

    /** Starts (or continues) a chat with a buyer, e.g. win-back messages. */
    public static long messageBuyer(long buyerId, String msg, String source) {
        return sellerSend(conversationFor(buyerId).lng("conversation_id"), msg, source);
    }

    /** [share answered within 12h, average answer seconds] over 30 days. */
    private static double[] chatResponse() {
        long t = now(), conv = -1, pending = -1;
        double threads = 0, answered = 0, total = 0;
        List<D> msgs = all("SELECT conversation_id, sender, created_timestamp FROM messages WHERE created_timestamp >= ? AND message_type = 'text' ORDER BY conversation_id, created_timestamp", t - 30L * DAY);
        msgs.add(D.of("conversation_id", -2));  // closes the last thread
        for (D m : msgs) {
            long at = m.lng("created_timestamp");
            if (m.lng("conversation_id") != conv) {
                if (pending >= 0 && t - pending > 12 * HOUR) threads++;
                pending = -1;
                conv = m.lng("conversation_id");
            }
            if (m.s("sender").equals("buyer") && pending < 0) pending = at;
            else if (m.s("sender").equals("seller") && pending >= 0) {
                threads++;
                if (at - pending <= 12 * HOUR) {
                    answered++;
                    total += at - pending;
                }
                pending = -1;
            }
        }
        return new double[]{threads == 0 ? 1 : answered / threads, answered == 0 ? 0 : total / answered};
    }

    // ------------------------------------------------------------ reviews
    static synchronized void createComment(D line, String orderSn, long buyerId, String username, int stars, String msg, List<String> tags) {
        long id = get("SELECT COALESCE(MAX(comment_id), 50000000) m FROM comments").lng("m") + 7;
        run("INSERT INTO comments(comment_id, item_id, model_id, order_sn, buyer_user_id, buyer_username, rating_star, comment, create_time, tags) VALUES(?,?,?,?,?,?,?,?,?,?)", id, line.get("item_id"), line.get("model_id"),
                orderSn, buyerId, username, stars, msg, now(), Json.dumps(tags));
        emit("review.created", "★".repeat(stars) + "☆".repeat(5 - stars) + " review on “" + name(itemOr(line.lng("item_id"))) + "” by " + username, "comment_id", id, "rating_star", stars);
    }

    static synchronized D replyComment(long id, String msg, String source) {
        D c = need(get("SELECT * FROM comments WHERE comment_id = ?", id), "comment " + id + " not found");
        if (c.b("reply")) throw err("error_already_replied", "comment " + id + " already has a seller reply");
        String body = msg.trim();
        if (body.length() < 2 || body.length() > 500) throw err("error_param", "reply must be 2–500 characters");
        run("UPDATE comments SET reply = ?, reply_time = ?, reply_source = ? WHERE comment_id = ?", body, now(), source, id);
        emit("review.replied", "Seller replied to " + c.s("rating_star") + "★ review by " + c.s("buyer_username") + " via " + source, "comment_id", id);
        return D.of("comment_id", id);
    }

    private static int reviewStars(List<String> tags) {
        if (tags.isEmpty()) return weighted(5, 76, 4, 21, 3, 3);
        if (tags.contains("quality") || tags.contains("packaging")) return weighted(1, 45, 2, 30, 3, 20, 4, 5);
        if (tags.contains("delivery") || tags.contains("value")) return weighted(2, 10, 3, 35, 4, 45, 5, 10);
        return weighted(2, 25, 3, 50, 4, 25);
    }

    private static String reviewText(String key, List<String> tags, int stars) {
        if (tags.isEmpty()) {
            if (chance(0.22)) return phrase("SHORT_POS");
            List<String> praise = text().d("ITEM_PRAISE").strs(key);
            return !praise.isEmpty() && chance(0.45) ? pick(praise) : phrase("POSITIVE");
        }
        List<String> parts = new ArrayList<>();
        if (stars >= 4 && chance(0.6)) parts.add(pick(List.of("Item ok overall.", "Product is fine.", "Barang ok.")));
        for (String t : tags) {
            List<String> spec = text().d("ISSUE_ITEM").d(key).strs(t);
            parts.add(pick(!spec.isEmpty() && chance(0.8) ? spec : text().d("ISSUE_GENERIC").strs(t)));
        }
        return String.join(" ", parts);
    }

    // ------------------------------------------------------------ shop performance
    public static D shopInfo() {
        return get("SELECT * FROM shop LIMIT 1");
    }

    private static double rate(double a, double n) {
        return n == 0 ? 0 : Py.round(a / n * 1000) / 10.0;
    }

    static synchronized D performance() {
        long t = now(), since = t - 30L * DAY;
        D shipped = get("SELECT COUNT(*) n, SUM(late_flag) late, AVG(ship_time - COALESCE(pay_time, create_time)) prep FROM orders WHERE ship_time >= ?", since), rating = shopRating();
        int total = count("orders WHERE create_time >= ? AND (pay_time IS NOT NULL OR cod = 1)", since);
        double[] chat = chatResponse();
        return D.of("shop_rating", rating.get("rating_star"), "rating_count", rating.get("rating_count"), "chat_response_rate", rate(chat[0], 1), "avg_chat_response_minutes", Py.round(chat[1] / 60),
                "late_shipment_rate", rate(shipped.f("late"), shipped.f("n")),
                "non_fulfilment_rate", rate(count("orders WHERE create_time >= ? AND order_status = 'CANCELLED' AND (cancel_by = 'seller' OR cancel_reason = 'SELLER_DID_NOT_SHIP')", since), total),
                "return_refund_rate", rate(count("returns WHERE create_time >= ?", since), total), "preparation_time_days", Py.round(shipped.f("prep") / DAY * 100) / 100.0,
                "penalty_points", get("SELECT COALESCE(SUM(points), 0) p FROM penalties WHERE ts >= ?", t - 90L * DAY).get("p"),
                "targets", D.of("chat_response_rate", 80, "late_shipment_rate", 10, "non_fulfilment_rate", 10, "preparation_time_days", 1.5, "shop_rating", 4.6));
    }

    // ------------------------------------------------------------ demand model
    private static final double[] HOUR_FACTOR = {0.3, 0.18, 0.1, 0.08, 0.08, 0.15, 0.35, 0.6, 0.85, 1.0, 1.15, 1.3, 1.45, 1.35, 1.2, 1.1, 1.05, 1.1, 1.25, 1.45, 1.7, 1.85, 1.55, 0.9};

    static {
        double avg = Arrays.stream(HOUR_FACTOR).sum() / 24;
        for (int i = 0; i < 24; i++) HOUR_FACTOR[i] /= avg;
    }

    private static double dayFactor(long ts) {
        OffsetDateTime d = local(ts);
        int day = d.getDayOfMonth(), m = d.getMonthValue();
        double f = d.getDayOfWeek().getValue() >= 6 ? 1.12 : 1;
        if (day >= 25 || day <= 2) f *= 1.15;  // payday
        if (m == day && m >= 9) f *= 2.3;  // 9.9, 10.10, 11.11, 12.12
        else if (m == day + 1 && m >= 9) f *= 1.2;
        return f;
    }

    private static List<D> modifiers() {
        return new ArrayList<>(D.of("m", getMeta("modifiers", new ArrayList<>())).ds("m"));
    }

    private static List<D> activeModifiers() {
        List<D> m = modifiers();
        m.removeIf(x -> x.lng("until") <= now());
        return m;
    }

    private static D disruption() {
        return D.of("d", getMeta("disruption", null)).d("d");
    }

    private static double trend(D sim, long ts, long epoch) {
        D tr = sim.d("trend");
        double d = (double) (ts - epoch) / DAY, from = tr.f("from"), to = tr.f("to");
        if (tr.isEmpty() || d <= from) return 1;
        return d >= to ? tr.f("end") : 1 + (d - from) / (to - from) * (tr.f("end") - 1);
    }

    private record Ctx(long id, D sim, double rating, boolean boosted, List<D> models, double[] listing) {}

    private static long ratingsAt = -1;
    private static final Map<Long, Double> RATINGS = new HashMap<>();

    private static List<Ctx> shelf(long t) {
        if (ratingsAt != t / HOUR) {
            ratingsAt = t / HOUR;
            RATINGS.clear();
        }
        List<Ctx> out = new ArrayList<>();
        for (D r : all("SELECT item_id, item_name, description, sim, boost_until FROM items WHERE item_status = 'NORMAL'")) {
            long id = r.lng("item_id");
            out.add(new Ctx(id, jo(r.get("sim")), RATINGS.computeIfAbsent(id, k -> perceivedRating(id, t - 30L * DAY)), r.lng("boost_until") > t,
                    all("SELECT model_id, price, stock, weight FROM models WHERE item_id = ?", id), listingScore(r.s("item_name"), r.s("description"))));
        }
        return out;
    }

    private static List<D> pool;

    private static long buyer() {
        if (pool == null) pool = all("SELECT buyer_user_id id, 0.25 + loyalty * loyalty * 2 w FROM buyers WHERE buyer_user_id > 1");
        return weighted(pool, b -> b.f("w")).lng("id");
    }

    private record Arrival(long at, Ctx item) {}

    private static void traffic(long t0, long t1) {
        double hours = (double) (t1 - t0) / HOUR, hf = HOUR_FACTOR[local(t1).getHour()], df = dayFactor(t1);
        long epoch = Py.lng(getMeta("epoch", t1));
        List<D> mods = activeModifiers();
        List<Ctx> items = shelf(t1);
        List<Arrival> pending = new ArrayList<>();
        for (Ctx it : items) {
            D s = it.sim;
            double tmult = 1, ref = s.f("refPrice"), conv = Math.sqrt(it.listing[1]);
            for (D m : mods) {
                boolean mine = m.get("item_id") != null && m.lng("item_id") == it.id;
                if (m.s("kind").equals("traffic") && (mine || m.get("item_id") == null)) tmult *= m.f("mult", 1);
                if (m.s("kind").equals("refprice") && mine) ref *= m.f("mult", 1);
            }
            int views = poisson(s.f("views") / 24 * hf * df * trend(s, t1, epoch) * (it.boosted ? 2.2 : 1) * it.listing[0] * tmult * hours);
            if (views == 0) continue;
            int carts = binomial(views, Math.min(0.5, s.f("cart") * conv)), orders = 0;
            double avg = it.models.stream().filter(m -> m.i("stock") > 0).mapToDouble(m -> m.f("price")).average().orElse(0);
            if (carts > 0 && avg > 0) {
                double price = Math.min(2.5, Math.max(0.1, Math.pow(ref / avg, s.f("elasticity")))), rating = Math.min(1.15, Math.max(0.45, 0.5 + (it.rating - 3.5) * 0.42));
                orders = binomial(carts, Math.min(0.9, s.f("buy") * price * rating * conv));
            }
            bump(it.id, t1, views, carts, 0, 0, 0);
            for (int i = 0; i < orders; i++) pending.add(new Arrival(t0 + (long) (RNG.nextDouble() * (t1 - t0)), it));
        }
        for (int i = poisson(0.32 * hf * df * hours); i > 0; i--) pending.add(new Arrival(t0 + (long) (RNG.nextDouble() * (t1 - t0)), null));
        pending.sort(Comparator.comparingLong(Arrival::at));
        long end = clock;
        for (Arrival a : pending) {
            clock = a.at;
            try {
                if (a.item == null) question(weighted(items, x -> x.sim.f("views")), 0.7);
                else purchase(a.item, items);
            } catch (ShopeeError ignored) {
                // sold out meanwhile: the shopper walks away
            }
        }
        clock = end;
    }

    private static void question(Ctx it, double faqChance) {
        List<String> faqs = it.sim.strs("faqs");
        boolean faq = !faqs.isEmpty() && chance(faqChance);
        buyerSend(buyer(), faq ? pick(faqs) : phrase("PRESALE"), faq ? "product_question" : "presale", null, it.id, "sim", false);
    }

    private static void purchase(Ctx it, List<Ctx> items) {
        List<D> avail = it.models.stream().filter(m -> m.i("stock") > 0).toList();
        if (avail.isEmpty()) return;
        D m = weighted(avail, x -> x.f("weight") == 0 ? 1 : x.f("weight"));
        int q = Math.min(weighted(1, 80, 2, 15, 3, 5), m.i("stock"));
        List<D> lines = new ArrayList<>(List.of(D.of("model_id", m.get("model_id"), "quantity", q)));
        if (chance(0.08)) {
            Ctx other = pick(items);
            if (other.id != it.id) other.models.stream().filter(x -> x.i("stock") > 0).findFirst().ifPresent(x -> lines.add(D.of("model_id", x.get("model_id"), "quantity", 1)));
        }
        String msg = chance(0.06) ? pick(List.of("Please pack nicely, it is a gift 🎁", "Tolong bungkus elok-elok ya", "Please send fast, thank you", "Leave at guard house")) : "";
        List<Object> pay = text().l("PAYMENT_METHODS");
        createOrder(buyer(), lines, Py.s(((List<?>) weighted(pay, p -> Py.num(((List<?>) p).get(1)))).get(0)), "sim", msg);
        m.put("stock", Math.max(0, m.i("stock") - q));
    }

    // ------------------------------------------------------------ scheduled events
    private static void afterDelivery(String sn) {
        D o = order(sn), it = itemOr(lines(sn).get(0).lng("item_id")), sim = jo(it.get("sim")), issues = new D(sim.d("issues")), shift = sim.d("qualityShift");
        long t = now(), epoch = Py.lng(getMeta("epoch", t));
        if (!shift.isEmpty() && (double) (t - epoch) / DAY >= shift.f("from")) issues.putAll(shift.d("issues"));
        for (D m : activeModifiers()) if (m.s("kind").equals("quality") && m.lng("item_id") == it.lng("item_id")) issues.putAll(m.d("issues"));
        List<String> tags = new ArrayList<>();
        for (String k : issues.keySet()) if (chance(issues.f(k))) tags.add(k);
        long from = o.b("pickup_time") ? o.lng("pickup_time") : o.b("ship_time") ? o.lng("ship_time") : o.lng("create_time");
        if ((!jo(o.get("sim")).s("plan", "normal").equals("normal") || t - from > 6 * DAY || o.b("late_flag")) && chance(0.55) && !tags.contains("delivery")) tags.add("delivery");
        setSim(sn, "issues", tags);
        D odds = D.of("packaging", 0.5, "quality", 0.42, "accuracy", 0.45, "sizing", 0.22);
        List<String> returnable = tags.stream().filter(odds::containsKey).toList();
        String will = returnable.stream().filter(k -> chance(odds.f(k))).findFirst().orElse(null);
        if (!returnable.isEmpty() && chance(0.45)) schedule(t + between(HOUR / 2, 20 * HOUR), "buyer_msg", sn, "intent", "complaint", "tag", will != null ? will : returnable.get(0));
        if (will != null) schedule(t + between(2 * HOUR, 2 * DAY), "return_request", sn, "tag", will);
        else if (chance(0.62)) schedule(t + between(3 * HOUR, 3 * DAY), "confirm", sn, "by", "buyer");
        else schedule(t + 7 * DAY, "confirm", sn, "by", "system");
    }

    private static String stuckHub(String sn) {
        D r = get("SELECT location FROM tracking_events WHERE order_sn = ? ORDER BY ts DESC LIMIT 1", sn);
        return r == null ? "sorting centre" : r.s("location", "sorting centre");
    }

    private static void trackStep(D o) {
        String sn = o.s("order_sn"), hub = text().s("ORIGIN_HUB");
        D sim = jo(o.get("sim")), rec = jo(o.get("recipient"));
        String city = rec.s("city"), plan = sim.s("plan");
        int step = sim.i("step");
        String[][] route = {{"LOGISTICS_IN_TRANSIT", "Parcel has arrived at sorting facility: " + hub, hub}, {"LOGISTICS_IN_TRANSIT", "Parcel has departed from sorting facility: " + hub, hub},
                {"LOGISTICS_IN_TRANSIT", "Parcel has arrived at delivery hub: " + city + " Hub", city + " Hub"}, {"LOGISTICS_DELIVERY_ON_GOING", "Parcel is out for delivery", city}};
        int[][] gap = {{2, 8}, {8, 30}, {6, 14}, {2, 8}, {2, 8}};
        if (step == 2 && (plan.equals("stuck") || plan.equals("lost"))) {
            setSim(sn, "stuckSince", now());
            schedule(now() + between(4 * DAY, 7 * DAY), "stuck_resolve", sn);
            if (chance(0.75)) schedule(now() + between(2 * DAY, 3 * DAY), "buyer_msg", sn, "intent", "shipping_delay");
        } else if (step == 4 && plan.equals("failed")) {
            track(sn, "LOGISTICS_DELIVERY_FAILED", "Delivery attempt failed: recipient not available. Courier will re-attempt.", city);
            setSim(sn, "plan", "normal", "step", 3);
            schedule(now() + between(18 * HOUR, 30 * HOUR), "track", sn);
        } else if (step < 4) {
            track(sn, route[step][0], route[step][1], route[step][2]);
            setSim(sn, "step", step + 1);
            int extra = step == 1 && List.of("Sabah", "Sarawak").contains(rec.s("state")) ? 24 : 0;
            schedule(now() + between((long) (gap[step + 1][0] + extra) * HOUR, (long) (gap[step + 1][1] + extra) * HOUR), "track", sn);
        } else {
            track(sn, "LOGISTICS_DELIVERY_DONE", "Parcel has been delivered. Received by " + rec.s("name", "recipient").split(" ")[0], city);
            setStatus(o, "TO_CONFIRM_RECEIVE", D.of("delivered_time", now()), "Order " + sn + " delivered to " + o.s("buyer_username"));
            afterDelivery(sn);
        }
    }

    private static void buyerMessage(String sn, String intent, String tag) {
        D o = order(sn);
        if (o == null) return;
        String st = o.s("order_status");
        if (intent.equals("order_status") && st.equals("READY_TO_SHIP")) buyerSend(o, fill(phrase("ORDER_STATUS"), "sn", sn), intent);
        else if (intent.equals("shipping_delay") && st.equals("SHIPPED")) {
            D sim = jo(o.get("sim"));
            double days = (double) (now() - (sim.b("stuckSince") ? sim.lng("stuckSince") : now() - 3 * DAY)) / DAY;
            buyerSend(o, fill(phrase("SHIPPING_DELAY"), "sn", sn, "days", Math.max(2, Math.round(days)), "hub", stuckHub(sn)), intent);
        } else if (intent.equals("complaint")) {
            D all = text().d("COMPLAINT");
            String item = String.join(" ", Py.first(Py.words(itemOr(lines(sn).get(0).lng("item_id")).s("item_name", "item")), 4));
            buyerSend(o, fill(pick(all.strs(all.containsKey(tag) ? tag : "quality")), "sn", sn, "item", item), List.of("packaging", "quality").contains(tag) ? "return_refund" : "complaint");
        }
    }

    private static void handle(String kind, String ref, D p) {
        switch (kind) {
            case "pay" -> markPaid(ref);
            case "unpaid_cancel" -> {
                D o = orderIn(ref, "UNPAID");
                if (o == null) return;
                restoreStock(ref);
                setStatus(o, "CANCELLED", D.of("cancel_by", "system", "cancel_reason", "UNPAID"), "Order " + ref + " auto-cancelled (unpaid)");
            }
            case "auto_ship" -> {
                if (orderIn(ref, "READY_TO_SHIP") != null) ship(ref, "warehouse_staff", chance(0.8) ? "pickup" : "dropoff");
            }
            case "ship_deadline" -> {
                if (orderIn(ref, "READY_TO_SHIP") == null) return;
                run("UPDATE orders SET late_flag = 1 WHERE order_sn = ?", ref);
                emit("order.late", "⚠️ Order " + ref + " missed its ship-by date – late shipment recorded", "order_sn", ref);
                if (chance(0.5)) buyerMessage(ref, "order_status", "");
            }
            case "late_cancel" -> {
                D o = orderIn(ref, "READY_TO_SHIP");
                if (o == null) return;
                restoreStock(ref);
                setStatus(o, "CANCELLED", D.of("cancel_by", "system", "cancel_reason", "SELLER_DID_NOT_SHIP"), "Order " + ref + " auto-cancelled – seller did not ship in time");
                penalty("Non-fulfilment: order auto-cancelled because it was not shipped in time", ref);
            }
            case "buyer_cancel_req" -> {
                if (buyerRequestCancel(ref, phrase("CANCEL_REASONS")) && chance(0.5)) buyerSend(order(ref), fill(phrase("CANCELLATION"), "sn", ref), "cancellation");
            }
            case "cancel_autoaccept" -> {
                if (orderIn(ref, "IN_CANCEL") != null) handleCancellation(ref, "ACCEPT", "system");
            }
            case "pickup" -> pickup(ref);
            case "track" -> {
                D o = orderIn(ref, "SHIPPED");
                if (o != null) trackStep(o);
            }
            case "stuck_resolve" -> {
                D o = orderIn(ref, "SHIPPED");
                if (o == null) return;
                if (jo(o.get("sim")).s("plan").equals("lost") || chance(0.1)) {
                    track(ref, "LOGISTICS_LOST", "Parcel is lost in transit. Buyer will be refunded by Shopee.", "");
                    setStatus(o, "CANCELLED", D.of("cancel_by", "system", "cancel_reason", "LOGISTICS_LOST"), "Order " + ref + " cancelled – parcel lost by " + o.s("shipping_carrier"));
                    if (chance(0.6)) buyerSend(o, "Shopee says my parcel " + ref + " is lost?? I waited so long. Very disappointed with this shop.", "complaint");
                    return;
                }
                setSim(ref, "plan", "normal");
                track(ref, "LOGISTICS_IN_TRANSIT", "Parcel is in transit to the next facility (delay resolved)", stuckHub(ref));
                schedule(now() + between(8 * HOUR, 20 * HOUR), "track", ref);
            }
            case "confirm" -> {
                if (confirmReceived(ref, p.s("by", "buyer")) && chance(jo(order(ref).get("sim")).b("issues") ? 0.7 : 0.45)) schedule(now() + between(2 * HOUR, 4 * DAY), "review", ref);
            }
            case "review" -> {
                D o = order(ref);
                if (o == null || count("comments WHERE order_sn = ?", ref) > 0) return;
                D ln = lines(ref).get(0);
                List<String> tags = jo(o.get("sim")).strs("issues");
                int stars = reviewStars(tags);
                createComment(ln, ref, o.lng("buyer_user_id"), o.s("buyer_username"), stars, reviewText(jo(itemOr(ln.lng("item_id")).get("sim")).s("key"), tags, stars), tags);
            }
            case "return_request" -> {
                if (requestReturn(ref, p.s("tag", "quality"), "") && chance(0.5)) schedule(now() + between(3 * DAY, 6 * DAY), "review", ref);
            }
            case "return_autoaccept", "return_offer_reply", "return_judging", "staff_return" -> returnEvent(kind, ref);
            case "buyer_msg" -> buyerMessage(ref, p.s("intent"), p.s("tag", "quality"));
            case "buyer_followup" -> {
                D c = conversation(Long.parseLong(ref));
                if (c != null && c.b("awaiting_reply") && count("messages WHERE conversation_id = ? AND sender = 'seller' AND message_id > ?", c.get("conversation_id"), p.lng("after")) == 0)
                    buyerSend(c.lng("buyer_user_id"), phrase("FOLLOWUP"), "followup", null, null, "sim", true);
            }
            case "buyer_reply" -> {
                D c = conversation(Long.parseLong(ref));
                if (c != null && !c.b("awaiting_reply")) buyerSend(c.lng("buyer_user_id"), phrase("THANKS"), "thanks", null, null, "sim", true);
            }
            case "staff_reply" -> {
                D c = conversation(Long.parseLong(ref)), all = text().d("STAFF_REPLY");
                if (c != null && c.b("awaiting_reply")) sellerSend(Long.parseLong(ref), pick(all.strs(all.containsKey(p.s("intent")) ? p.s("intent") : "other")), "seller_staff");
            }
            case "boost_end" -> {
                D it = itemOr(Long.parseLong(ref));
                if (!it.isEmpty() && it.lng("boost_until") <= now()) emit("product.boost_ended", "Boost ended for “" + name(it) + "”", "item_id", it.get("item_id"));
            }
            default -> { }
        }
    }

    private static void returnEvent(String kind, String sn) {
        D r = returnOf(sn);
        if (r == null) return;
        String st = r.s("status"), full = "RM" + Py.f2(r.f("refund_amount"));
        if (kind.equals("return_autoaccept") && st.equals("REQUESTED")) {
            setReturn(r, "REFUND_PAID", D.of("resolution", "AUTO_REFUND"), "Seller did not respond – Shopee auto-refunded " + full + " for " + sn);
        } else if (kind.equals("return_offer_reply") && st.equals("PROCESSING") && r.get("offered_amount") != null) {
            if (chance(0.65)) {
                setReturn(r, "REFUND_PAID", D.of("refund_amount", r.get("offered_amount"), "resolution", "PARTIAL_REFUND"), "Buyer accepted partial refund RM" + Py.f2(r.f("offered_amount")) + " for " + sn);
            } else {
                setReturn(r, "JUDGING", new D(), "Buyer rejected partial offer for " + sn + " – escalated to Shopee");
                schedule(now() + 2 * DAY, "return_judging", sn);
            }
        } else if (kind.equals("return_judging") && st.equals("JUDGING")) {
            if (chance(0.6)) setReturn(r, "REFUND_PAID", D.of("resolution", "SHOPEE_REFUND"), "Shopee ruled for buyer on " + sn + " – full refund " + full);
            else setReturn(r, "CLOSED", D.of("refund_amount", 0, "resolution", "SELLER_WON"), "Shopee ruled for seller on " + sn + " – no refund");
        } else if (kind.equals("staff_return") && st.equals("REQUESTED")) {
            if (chance(0.75)) acceptReturn(sn, "seller_staff");
            else offerRefund(sn, r.f("refund_amount") * 0.5, "seller_staff");
        }
    }

    private static void processDue(long upTo) {
        while (true) {
            List<D> rows = all("SELECT * FROM sched WHERE due <= ? ORDER BY due, id LIMIT 400", upTo);
            if (rows.isEmpty()) return;
            for (D r : rows) {
                run("DELETE FROM sched WHERE id = ?", r.get("id"));
                clock = Math.max(clock, r.lng("due"));
                try {
                    handle(r.s("kind"), r.s("ref"), jo(r.get("payload")));
                } catch (ShopeeError ignored) {
                    // the situation changed before the event fired
                } catch (RuntimeException e) {  // keep the world running
                    System.out.println("[shopee sim] " + r.s("kind") + " " + r.s("ref") + " failed: " + Py.msg(e));
                }
            }
        }
    }

    /** Runs the world forward in 10-minute steps. */
    static synchronized void advanceTo(long target) {
        loadClock();
        while (clock < target) {
            long t0 = clock, t1 = Math.min(target, t0 + 600);
            tx(() -> {
                traffic(t0, t1);
                processDue(t1);
                clock = t1;
                setMeta("sim_now", clock);
            });
        }
    }

    // ------------------------------------------------------------ scenarios (simulator controls)
    private static final List<D> SCENARIOS = List.of(
            D.of("id", "flash_sale", "title", "Flash sale traffic spike", "description", "Shop-wide traffic ×3 for the next 6 simulated hours."),
            D.of("id", "courier_disruption", "title", "Courier disruption (J&T)", "description", "45% of new J&T pickups get stuck for days (next 2 days)."),
            D.of("id", "viral_product", "title", "Product goes viral", "description", "A TikTok video drives ×4 traffic to the phone case for 3 days."),
            D.of("id", "defective_batch", "title", "Defective batch", "description", "35% of LED lamps delivered in the next week are faulty."),
            D.of("id", "price_war", "title", "Competitor price war", "description", "A competitor undercuts the tumbler by 20% for 5 days."),
            D.of("id", "angry_customer", "title", "Angry customer", "description", "A buyer threatens a 1-star review and a report."),
            D.of("id", "question_burst", "title", "Burst of buyer questions", "description", "Six product questions arrive at once."),
            D.of("id", "cancellation", "title", "Cancellation request", "description", "A buyer asks to cancel a ready-to-ship order."));

    private static final List<D> PLANTED = List.of(D.of("key", "mug", "problem", "Ceramic mug arrives broken — packaging is too thin"), D.of("key", "tee", "problem", "Oversized tee runs one size small"),
            D.of("key", "buds", "problem", "New earbuds batch is defective"), D.of("key", "cable", "problem", "USB-C cable is about to sell out"),
            D.of("key", "board", "problem", "Bamboo board losing traffic to a cheaper competitor"), D.of("key", "tumbler", "problem", "Tumbler price hike cut conversion ~50%"),
            D.of("key", "lamp", "problem", "LED lamp has a near-zero margin after fees"), D.of("key", "sheet", "problem", "Bedsheet listing is weak (one-word title, empty description)"),
            D.of("key", "case", "problem", "Phone case is a strong product worth promoting"));

    /** The chosen item, else the one planted under this key. */
    private static D target(Object itemId, String key) {
        if (Py.truthy(itemId)) return need(item(Py.lng(itemId)), "item not found");
        return need(all("SELECT item_id, item_name, sim FROM items").stream().filter(r -> jo(r.get("sim")).s("key").equals(key)).findFirst().orElse(null), "item not found");
    }

    private static void modify(String id, String label, long seconds, Object... kv) {
        List<D> m = activeModifiers();
        m.add(D.of("id", id + "_" + now(), "label", label, "until", now() + seconds).set(kv));
        setMeta("modifiers", m);
    }

    private static String scenario(String id, Object itemId) {
        switch (id) {
            case "flash_sale":
                modify("flash", "Flash sale ×3 traffic", 6 * HOUR, "kind", "traffic", "mult", 3);
                return "Traffic ×3 for 6h";
            case "courier_disruption":
                setMeta("disruption", disruption().set("J&T Express", now() + 2 * DAY));
                return "J&T Express disrupted for 2 days";
            case "viral_product": {
                D it = target(itemId, "case");
                modify("viral", "Viral: " + cut(it.s("item_name"), 30) + " ×4", 3 * DAY, "kind", "traffic", "item_id", it.get("item_id"), "mult", 4);
                return cut(it.s("item_name"), 30) + " traffic ×4 for 3 days";
            }
            case "defective_batch": {
                D it = target(itemId, "lamp");
                modify("defect", "Defective batch: " + cut(it.s("item_name"), 30), 7 * DAY, "kind", "quality", "item_id", it.get("item_id"), "issues", D.of("quality", 0.35));
                return "Defective batch on " + cut(it.s("item_name"), 30) + " for 7 days";
            }
            case "price_war": {
                D it = target(itemId, "tumbler");
                modify("war", "Price war: " + cut(it.s("item_name"), 30), 5 * DAY, "kind", "refprice", "item_id", it.get("item_id"), "mult", 0.8);
                return "Competitor price war on " + cut(it.s("item_name"), 30) + " for 5 days";
            }
            case "angry_customer": {
                D o = get("SELECT * FROM orders WHERE order_status IN ('TO_CONFIRM_RECEIVE','COMPLETED') ORDER BY update_time DESC LIMIT 1");
                if (o == null) return "No delivered order to complain about";
                buyerSend(o, "This is the worst!! Order " + o.s("order_sn") + " came broken and nobody replies. I will give 1 star and report this shop.", "complaint");
                return o.s("buyer_username") + " sent an angry complaint";
            }
            case "question_burst":
                for (int i = 0; i < 6; i++) question(pick(shelf(now())), 1);
                return "6 buyer questions arrived";
            default: {
                D o = get("SELECT * FROM orders WHERE order_status = 'READY_TO_SHIP' ORDER BY create_time DESC LIMIT 1");
                if (o == null || !buyerRequestCancel(o.s("order_sn"), phrase("CANCEL_REASONS"))) return "No ready-to-ship order to cancel";
                return o.s("buyer_username") + " asked to cancel " + o.s("order_sn");
            }
        }
    }

    // ------------------------------------------------------------ live loop and controls
    private static Thread loop;

    /** Advances the world in the background; after downtime it catches up, at most a week of simulated time. */
    public static synchronized void start() {
        if (loop != null) return;
        loop = new Thread(Sim::live, "shopee-sim");
        loop.setDaemon(true);
        loop.start();
    }

    private static void live() {
        synchronized (Sim.class) {
            loadClock();
            if (speed == 1) clock = Math.max(clock, System.currentTimeMillis() / 1000 - 7 * DAY);
        }
        double last = System.currentTimeMillis() / 1000.0;
        while (true) {
            Py.sleep(2);
            double real = System.currentTimeMillis() / 1000.0, elapsed = real - last;
            last = real;
            try {
                synchronized (Sim.class) {
                    loadClock();
                    if (paused) continue;
                    double target = clock + elapsed * speed;
                    if (speed == 1 && clock < real - 60) target = Math.min(real, clock + 6 * HOUR);  // catching up: a few hours per tick
                    advanceTo((long) target);
                }
            } catch (RuntimeException e) {
                System.out.println("[shopee sim] loop error: " + Py.msg(e));
            }
        }
    }

    static synchronized D state() {
        loadClock();
        D dis = disruption();
        dis.values().removeIf(v -> Py.lng(v) <= clock);
        long real = System.currentTimeMillis() / 1000;
        return D.of("now", clock, "now_text", stamp(clock, "EEE dd MMM yyyy, HH:mm"), "speed", speed, "paused", paused, "real_now", real, "behind_seconds", real - clock, "modifiers", activeModifiers(), "disruption", dis,
                "scenarios", SCENARIOS, "planted", PLANTED);
    }

    static synchronized D control(D in) {
        loadClock();
        if (in.get("speed") != null) speed = Math.max(0, Math.min(3600, in.f("speed")));
        if (in.get("paused") != null) paused = in.b("paused");
        saveClock();
        if (in.b("advance_hours")) {
            double h = Math.max(0, Math.min(72, in.f("advance_hours")));
            advanceTo(now() + (long) (h * HOUR));
            emit("sim.advance", "⏩ Fast-forwarded " + Py.g(h) + " simulated hours");
        }
        if (in.b("scenario")) {
            D sc = SCENARIOS.stream().filter(s -> s.s("id").equals(in.s("scenario"))).findFirst().orElseThrow(() -> err("error_param", "unknown scenario " + in.s("scenario")));
            emit("sim.scenario", "🎬 Scenario: " + sc.s("title") + " — " + scenario(sc.s("id"), in.get("item_id")), "scenario", sc.s("id"));
        }
        if (in.b("reset")) {
            install(true);
            emit("sim.reset", "♻️ Shop world reset to the 60-day demo history");
        }
        return state();
    }

    /** Runs a multi-step read against one consistent world. */
    static synchronized <T> T consistent(Supplier<T> work) {
        return work.get();
    }

    static Matcher path(String pattern, String p) {
        Matcher m = Py.re(pattern).matcher(p);
        return m.matches() ? m : null;
    }
}
