package com.enterprisebuddy.shopee;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.enterprisebuddy.shopee.Sim.DAY;

/** One consistent read of the shop for a module run (orders over the last 35 days) and the numbers computed from it. */
final class ShopData {
    /** Fees and payout of one order; items are [item_id, sell, commission]. */
    record Escrow(double selling, double commission, double service, double transaction, double refund, double payout, List<double[]> items) {}

    record Cost(double unit, double packaging) {}

    record PriceChange(String date, double from, double to, long daysAgo) {}

    record Profit(double fees, double refund, double cogs, double profit) {}

    static final class Model {
        long id;
        String name;
        double price, rate, cover;
        int stock, units14;
        Double net, margin;
    }

    static final class Stats {
        D item;
        long id;
        String name, description;
        boolean live, boosted;
        List<Model> models = new ArrayList<>();
        List<D> series;
        double price, baseOrders, cr7, crBase, revenue7, revenue30, feeRate, rating;
        int stock, units7, unitsPrev7, units30, views7, viewsPrev7, orders7;
        Double margin, net;
        PriceChange priceChange;

        /** The shortest stock cover of any variation, 999 when nothing sells. */
        double cover() {
            return models.stream().mapToDouble(m -> Double.isInfinite(m.cover) ? 999 : m.cover).min().orElse(999);
        }
    }

    final long now = Sim.now();
    final List<D> items, orders, daily, comments, returns;
    final Map<Long, D> item = new HashMap<>();
    final Map<String, D> order = new HashMap<>();
    final Map<String, Escrow> escrow = new HashMap<>();
    final Map<String, Cost> costs = new HashMap<>();
    final D perf;
    final List<Stats> stats;

    static ShopData load() {
        return Sim.consistent(ShopData::new);
    }

    private ShopData() {
        long since = now - 35L * DAY;
        String recent = "(o.create_time >= ? OR o.order_status NOT IN ('COMPLETED','CANCELLED'))";
        items = Sim.all("SELECT * FROM items WHERE item_status != 'DELETED' ORDER BY item_id");
        List<D> models = Sim.all("SELECT * FROM models");
        for (D it : items) {
            D rt = Sim.itemRating(it.lng("item_id"));
            it.set("models", models.stream().filter(m -> m.lng("item_id") == it.lng("item_id")).toList(), "attributes", Sim.jo(it.get("attributes")), "rating", rt.get("rating_star"));
            item.put(it.lng("item_id"), it);
        }
        orders = Sim.all("SELECT o.* FROM orders o WHERE " + recent + " ORDER BY o.create_time", since);
        Map<String, List<D>> by = new HashMap<>();
        for (D l : Sim.all("SELECT oi.* FROM order_items oi JOIN orders o ON o.order_sn = oi.order_sn WHERE " + recent, since)) by.computeIfAbsent(l.s("order_sn"), k -> new ArrayList<>()).add(l);
        for (D o : orders) {
            o.set("lines", by.getOrDefault(o.s("order_sn"), List.of()), "recipient", Sim.jo(o.get("recipient")));
            order.put(o.s("order_sn"), o);
        }
        daily = Sim.all("SELECT * FROM item_daily_stats WHERE date >= ?", Sim.dateKey(now - 40L * DAY));
        comments = Sim.all("SELECT * FROM comments WHERE create_time >= ? ORDER BY create_time DESC", now - 60L * DAY);
        returns = Sim.all("SELECT * FROM returns WHERE create_time >= ? OR status IN ('REQUESTED','PROCESSING','JUDGING') ORDER BY create_time DESC", since);
        Map<Long, Double> commission = new HashMap<>();
        Map<String, Double> refunds = new HashMap<>();
        for (D r : Sim.all("SELECT i.item_id, c.commission_rate r FROM items i JOIN categories c ON c.category_id = i.category_id")) commission.put(r.lng("item_id"), r.f("r"));
        for (D r : Sim.all("SELECT order_sn, SUM(refund_amount) s FROM returns WHERE status = 'REFUND_PAID' GROUP BY order_sn")) refunds.put(r.s("order_sn"), r.f("s"));
        for (D o : orders) escrow.put(o.s("order_sn"), payout(o, commission, refunds.getOrDefault(o.s("order_sn"), 0.0)));
        perf = Sim.performance();
        Path sheet = Disk.path("data/shopee/seller-costs.csv");
        if (Disk.exists(sheet)) for (D r : Disk.csv(sheet)) costs.put(r.s("model_sku"), new Cost(r.f("unit_cost"), r.f("packaging_cost")));
        stats = itemStats();
    }

    private static Escrow payout(D o, Map<Long, Double> rates, double refund) {
        double selling = 0, commission = 0, service = 0;
        List<double[]> items = new ArrayList<>();
        for (D l : o.ds("lines")) {
            double sell = l.f("discounted_price") * l.i("quantity"), c = Py.round(sell * rates.getOrDefault(l.lng("item_id"), 0.09), 2);
            selling += sell;
            commission += c;
            service += Math.min(30, sell * 0.05);
            items.add(new double[]{l.lng("item_id"), sell, c});
        }
        if (o.s("order_status").equals("CANCELLED") && refund == 0) return new Escrow(selling, 0, 0, 0, 0, 0, items);
        double transaction = (selling + o.f("buyer_shipping_fee")) * 0.0378;
        return new Escrow(selling, commission, service, transaction, refund, selling - commission - service - transaction - refund, items);
    }

    static boolean sold(D o) {
        return !List.of("CANCELLED", "UNPAID").contains(o.s("order_status"));
    }

    Map<String, List<D>> tracking(List<String> sns) {
        Map<String, List<D>> out = new HashMap<>();
        for (int i = 0; i < sns.size(); i += 400) {
            List<String> part = sns.subList(i, Math.min(sns.size(), i + 400));
            for (D r : Sim.all("SELECT * FROM tracking_events WHERE order_sn IN (" + String.join(",", Collections.nCopies(part.size(), "?")) + ") ORDER BY ts", part.toArray())) {
                out.computeIfAbsent(r.s("order_sn"), k -> new ArrayList<>()).add(r);
            }
        }
        return out;
    }

    List<D> chats() {
        List<D> out = Sim.all("SELECT * FROM conversations WHERE last_message_time >= ? ORDER BY last_message_time DESC", now - 14L * DAY);
        for (D c : out) {
            List<D> msgs = Sim.all("SELECT * FROM messages WHERE conversation_id = ? ORDER BY created_timestamp, message_id", c.get("conversation_id"));
            for (D m : msgs) m.put("content", Sim.jo(m.get("content")));
            c.put("messages", msgs);
        }
        return out;
    }

    Profit profit(D o) {
        Escrow e = escrow.get(o.s("order_sn"));
        double cogs = 0;
        for (D l : o.ds("lines")) {
            Cost c = costs.get(l.s("model_sku"));
            cogs += (c == null || c.unit == 0 ? l.f("discounted_price") * 0.45 : c.unit) * l.i("quantity") + (c == null ? 0 : c.packaging) * l.i("quantity");
        }
        return new Profit(e.commission + e.service + e.transaction, e.refund, cogs, e.payout - cogs);
    }

    private static double sum(List<D> rows, String after, String to, String key) {
        double s = 0;
        for (D r : rows) if (r.s("date").compareTo(after) > 0 && r.s("date").compareTo(to) <= 0) s += r.f(key);
        return s;
    }

    /** Shopee's effective fee rate per item, learned from payouts; -1 holds the shop average. */
    private Map<Long, Double> feeRates() {
        Map<Long, double[]> per = new HashMap<>();
        double fees = 0, sales = 0;
        for (D o : orders) {
            Escrow e = escrow.get(o.s("order_sn"));
            if (!sold(o) || e.selling == 0) continue;
            for (double[] it : e.items) {
                double f = it[2] + (e.service + e.transaction) * it[1] / e.selling;
                double[] cur = per.computeIfAbsent((long) it[0], k -> new double[2]);
                cur[0] += f;
                cur[1] += it[1];
                fees += f;
                sales += it[1];
            }
        }
        Map<Long, Double> out = new HashMap<>(Map.of(-1L, sales == 0 ? 0.17 : fees / sales));
        per.forEach((k, v) -> {
            if (v[1] > 50) out.put(k, v[0] / v[1]);
        });
        return out;
    }

    /** The last price change of the item's best-selling variation, seen in what buyers paid. */
    private PriceChange priceChange(long itemId) {
        Map<Long, Integer> counts = new LinkedHashMap<>();
        for (D o : orders) for (D l : o.ds("lines")) if (l.lng("item_id") == itemId) counts.merge(l.lng("model_id"), 1, Integer::sum);
        if (counts.isEmpty()) return null;
        long main = Collections.max(counts.entrySet(), Map.Entry.comparingByValue()).getKey();
        TreeMap<String, List<Double>> by = new TreeMap<>();
        for (D o : orders) for (D l : o.ds("lines")) if (l.lng("model_id") == main) by.computeIfAbsent(Sim.dateKey(o.lng("create_time")), k -> new ArrayList<>()).add(l.f("discounted_price"));
        List<String> days = new ArrayList<>(by.keySet());
        by.values().forEach(Collections::sort);
        for (int i = days.size() - 1; i > 0; i--) {
            List<Double> a = by.get(days.get(i)), b = by.get(days.get(i - 1));
            double cur = a.get(a.size() / 2), prev = b.get(b.size() / 2);
            if (Math.abs(cur - prev) / prev <= 0.03) continue;
            long midnight = LocalDate.parse(days.get(i)).atStartOfDay().toEpochSecond(Py.MY);
            return new PriceChange(days.get(i), prev, cur, Math.round((double) (now - midnight) / DAY));
        }
        return null;
    }

    private List<Stats> itemStats() {
        String today = Sim.dateKey(now), d7 = Sim.dateKey(now - 7L * DAY), d14 = Sim.dateKey(now - 14L * DAY), d28 = Sim.dateKey(now - 28L * DAY), d30 = Sim.dateKey(now - 30L * DAY);
        Map<Long, Double> fees = feeRates();
        Map<Long, int[]> sold = new HashMap<>();
        for (D o : orders) {
            if (!sold(o) || o.lng("create_time") < now - 14L * DAY) continue;
            for (D l : o.ds("lines")) {
                int[] u = sold.computeIfAbsent(l.lng("model_id"), k -> new int[2]);
                u[1] += l.i("quantity");
                if (o.lng("create_time") >= now - 7L * DAY) u[0] += l.i("quantity");
            }
        }
        List<Stats> out = new ArrayList<>();
        for (D it : items) {
            Stats s = new Stats();
            s.item = it;
            s.id = it.lng("item_id");
            s.name = it.s("item_name");
            s.description = it.s("description");
            s.live = it.s("item_status").equals("NORMAL");
            s.boosted = it.lng("boost_until") > now;
            s.rating = it.f("rating");
            s.feeRate = fees.getOrDefault(s.id, fees.get(-1L));
            double weight = 0, margin = 0, net = 0;
            boolean known = !it.l("models").isEmpty();
            for (D m : it.ds("models")) {
                Model x = new Model();
                int[] u = sold.getOrDefault(m.lng("model_id"), new int[2]);
                Cost c = costs.get(m.s("model_sku"));
                x.id = m.lng("model_id");
                x.name = m.s("model_name");
                x.price = m.f("price");
                x.stock = m.i("stock");
                x.units14 = u[1];
                x.rate = Math.max(u[0] / 7.0, u[1] / 14.0 * 0.9);
                x.cover = x.rate > 0 ? x.stock / x.rate : Double.POSITIVE_INFINITY;
                double w = u[1] == 0 ? 0.1 : u[1];
                weight += w;
                if (c == null) known = false;
                else {
                    double n = x.price * (1 - s.feeRate) - c.unit - c.packaging;
                    x.net = Py.round(n, 2);
                    x.margin = n / x.price;
                    margin += x.margin * w;
                    net += x.net * w;
                }
                s.stock += x.stock;
                s.models.add(x);
            }
            s.price = s.models.stream().mapToDouble(m -> m.price).min().orElse(0);
            if (known) {
                s.margin = margin / weight;
                s.net = net / weight;
            }
            List<D> rows = new ArrayList<>(daily.stream().filter(r -> r.lng("item_id") == s.id).toList());
            rows.sort(Comparator.comparing(r -> r.s("date")));
            s.units7 = (int) sum(rows, d7, today, "units");
            s.unitsPrev7 = (int) sum(rows, d14, d7, "units");
            s.units30 = (int) sum(rows, d30, today, "units");
            s.views7 = (int) sum(rows, d7, today, "views");
            s.viewsPrev7 = (int) sum(rows, d14, d7, "views");
            s.orders7 = (int) sum(rows, d7, today, "orders");
            double baseViews = sum(rows, d28, d7, "views"), baseOrders = sum(rows, d28, d7, "orders");
            s.baseOrders = baseOrders / 3;
            s.cr7 = s.views7 == 0 ? 0 : (double) s.orders7 / s.views7;
            s.crBase = baseViews == 0 ? 0 : baseOrders / baseViews;
            s.revenue7 = sum(rows, d7, today, "sales");
            s.revenue30 = sum(rows, d30, today, "sales");
            s.series = rows.stream().filter(r -> r.s("date").compareTo(d30) > 0).toList();
            s.priceChange = priceChange(s.id);
            out.add(s);
        }
        return out;
    }
}
