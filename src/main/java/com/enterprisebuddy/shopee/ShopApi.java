package com.enterprisebuddy.shopee;

import com.enterprisebuddy.shopee.Sim.ShopeeError;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;

import static com.enterprisebuddy.shopee.Sim.DAY;
import static com.enterprisebuddy.shopee.Sim.DEMO_BUYER;

/** Routes of the mock Shopee app (storefront, Seller Centre, simulator). The storefront buyer is the demo account. */
public final class ShopApi {
    private ShopApi() {}

    private static final String BY = "seller_centre";
    private static final Map<String, List<String>> GROUPS = new LinkedHashMap<>();

    static {
        GROUPS.put("unpaid", List.of("UNPAID"));
        GROUPS.put("to_ship", List.of("READY_TO_SHIP", "IN_CANCEL"));
        GROUPS.put("shipping", List.of("PROCESSED", "SHIPPED"));
        GROUPS.put("completed", List.of("TO_CONFIRM_RECEIVE", "COMPLETED"));
        GROUPS.put("cancelled", List.of("CANCELLED"));
        GROUPS.put("return", List.of("TO_RETURN"));
    }

    private static ShopeeError err(String code, String message) {
        return new ShopeeError(code, message);
    }

    private static D some(D row, String what) {
        if (row == null) throw err("error_not_found", what + " not found");
        return row;
    }

    private static D only(D from, String... keys) {
        D out = new D();
        for (String k : keys) out.put(k, from.get(k));
        return out;
    }

    private static D card(D it) {
        long id = it.lng("item_id");
        List<D> models = Sim.models(id);
        D rt = Sim.itemRating(id);
        return D.of("item_id", id, "name", it.s("item_name"), "emoji", it.get("emoji"), "color", it.get("color"), "status", it.s("item_status"), "brand", it.get("brand"),
                "price_min", models.stream().mapToDouble(m -> m.f("price")).min().orElse(0), "price_max", models.stream().mapToDouble(m -> m.f("price")).max().orElse(0),
                "original_max", models.stream().mapToDouble(m -> m.f("original_price")).max().orElse(0), "stock", models.stream().mapToLong(m -> m.lng("stock")).sum(),
                "sold", it.lng("base_sold") + Sim.get("SELECT SUM(units) s FROM item_daily_stats WHERE item_id = ?", id).lng("s"), "rating", rt.get("rating_star"), "rating_count", rt.get("rating_count"),
                "boosted", it.lng("boost_until") > Sim.now(), "category_id", it.get("category_id"));
    }

    private static D orderView(D o, boolean tracking) {
        String sn = o.s("order_sn");
        D out = only(o, "order_sn", "buyer_user_id", "buyer_username", "order_status", "create_time", "update_time", "pay_time", "ship_by_date", "payment_method", "total_amount", "subtotal", "buyer_shipping_fee",
                "shipping_carrier", "tracking_number", "logistics_status", "message_to_seller", "buyer_cancel_reason", "cancel_reason", "late_flag");
        List<D> items = new ArrayList<>();
        for (D l : Sim.lines(sn)) {
            D it = Sim.item(l.lng("item_id"));
            items.add(D.of("item_id", l.get("item_id"), "model_id", l.get("model_id"), "name", l.s("item_name"), "model", l.s("model_name"), "qty", l.get("quantity"), "price", l.get("discounted_price"),
                    "emoji", it == null ? "📦" : it.get("emoji")));
        }
        out.set("recipient", Sim.jo(o.get("recipient")), "items", items,
                "hours_to_ship", GROUPS.get("to_ship").contains(o.s("order_status")) ? Py.round((o.lng("ship_by_date") - Sim.now()) / 3600.0, 1) : null);
        if (tracking) {
            out.set("tracking", Sim.all("SELECT ts, logistics_status, description, location FROM tracking_events WHERE order_sn = ? ORDER BY ts DESC", sn),
                    "return", Sim.get("SELECT * FROM returns WHERE order_sn = ?", sn), "reviewed", Sim.count("comments WHERE order_sn = ?", sn) > 0);
        }
        return out;
    }

    private static D orderView(String sn) {
        return orderView(some(Sim.order(sn), "order"), true);
    }

    private static D chatView(D c, boolean full) {
        List<D> msgs = Sim.all("SELECT * FROM messages WHERE conversation_id = ? ORDER BY created_timestamp, message_id", c.get("conversation_id"));
        D last = new D();
        for (D m : msgs) {
            m.put("content", Sim.jo(m.get("content")));
            if (m.s("message_type").equals("text")) last = m;
        }
        D out = D.of("conversation_id", c.get("conversation_id"), "buyer_user_id", c.get("buyer_user_id"), "buyer", c.s("buyer_username"), "unread", c.get("unread_count"), "awaiting_reply", c.b("awaiting_reply"),
                "last_time", c.get("last_message_time"), "last", last.d("content").s("text"), "last_from", last.s("sender"));
        return full ? out.set("messages", Py.last(msgs, 80)) : out;
    }

    private static String in(List<String> states) {
        return "order_status IN (" + String.join(",", states.stream().map(s -> "?").toList()) + ")";
    }

    public record Reply(D body, int status) {}

    /** path is what follows /api/shopee. */
    public static Reply handle(String method, String path, D qs, D body) {
        try {
            return new Reply(Sim.consistent(() -> route(method.equals("POST"), path, qs, body)), 200);
        } catch (ShopeeError e) {
            return new Reply(D.of("error", e.getMessage(), "code", e.code), 400);
        } catch (IllegalArgumentException e) {
            return new Reply(D.of("error", "bad request: " + Py.msg(e)), 400);
        }
    }

    private static D route(boolean post, String p, D qs, D body) {
        Matcher m;
        long now = Sim.now();
        switch (p) {
            case "/state":
                return D.of("shop", Sim.shopInfo(), "sim", Sim.state(), "events", Sim.events(qs.lng("since"), 40));
            case "/sim":
                if (post) return Sim.control(body);
                break;
            // storefront
            case "/store/home": {
                String q = qs.s("q").toLowerCase(Locale.ROOT).trim();
                return D.of("shop", Sim.shopInfo(), "rating", Sim.shopRating(), "categories", Sim.all("SELECT category_id, name, icon FROM categories WHERE parent_id = 0"),
                        "items", Sim.all("SELECT * FROM items WHERE item_status = 'NORMAL' ORDER BY item_id").stream().filter(i -> i.s("item_name").toLowerCase(Locale.ROOT).contains(q)).map(ShopApi::card).toList());
            }
            case "/store/checkout":
                if (post) return orderView(Sim.createOrder(DEMO_BUYER, body.onlyDicts("lines"), body.s("payment_method", "ShopeePay"), "storefront", Py.cut(body.s("message"), 200)));
                break;
            case "/store/orders":
                return D.of("orders", Sim.all("SELECT * FROM orders WHERE buyer_user_id = ? ORDER BY create_time DESC LIMIT 40", DEMO_BUYER).stream().map(o -> orderView(o, true)).toList());
            case "/store/chat": {
                if (post) {
                    if (body.s("text").isBlank()) throw err("error_param", "empty message");
                    Sim.buyerSend(DEMO_BUYER, Py.cut(body.s("text").trim(), 1000), null, body.b("order_sn") ? body.s("order_sn") : null, body.b("item_id") ? body.lng("item_id") : null, "storefront", false);
                }
                return chatView(Sim.conversationFor(DEMO_BUYER), true);
            }
            // Seller Centre
            case "/seller/dashboard": {
                D counts = new D(), day = Sim.get("SELECT SUM(sales) s, SUM(orders) o, SUM(views) v FROM item_daily_stats WHERE date = ?", Sim.dateKey(now));
                GROUPS.forEach((k, v) -> counts.put(k, Sim.count("orders WHERE " + in(v), v.toArray())));
                return D.of("shop", Sim.shopInfo(), "performance", Sim.performance(), "counts", counts, "today", D.of("sales", Py.round(day.f("s"), 2), "orders", day.lng("o"), "views", day.lng("v")),
                        "series", Sim.all("SELECT date, SUM(sales) sales, SUM(orders) orders FROM item_daily_stats WHERE date > ? GROUP BY date ORDER BY date", Sim.dateKey(now - 14L * DAY)),
                        "overdue", Sim.count("orders WHERE order_status = 'READY_TO_SHIP' AND ship_by_date < ?", now), "unread_chats", Sim.count("conversations WHERE awaiting_reply = 1"),
                        "open_returns", Sim.count("returns WHERE status = 'REQUESTED'"),
                        "unreplied_reviews", Sim.count("comments WHERE reply IS NULL AND rating_star <= 3 AND create_time > ?", now - 14L * DAY), "events", Sim.events(0, 25));
            }
            case "/seller/orders": {
                String s = GROUPS.containsKey(qs.s("status")) ? qs.s("status") : "to_ship";
                List<String> g = GROUPS.get(s);
                return D.of("orders", Sim.all("SELECT * FROM orders WHERE " + in(g) + " ORDER BY " + (s.equals("to_ship") ? "ship_by_date ASC" : "update_time DESC") + " LIMIT 120", g.toArray()).stream()
                        .map(o -> orderView(o, false)).toList());
            }
            case "/seller/ship-all": {
                if (!post) break;
                List<D> rows = Sim.all("SELECT order_sn FROM orders WHERE order_status = 'READY_TO_SHIP' ORDER BY ship_by_date LIMIT ?", body.b("limit") ? body.i("limit") : 50);
                for (D r : rows) Sim.ship(r.s("order_sn"), BY, "pickup");
                return D.of("shipped", rows.size());
            }
            case "/seller/products": {
                List<D> out = new ArrayList<>();
                for (D it : Sim.all("SELECT * FROM items WHERE item_status != 'DELETED' ORDER BY item_id")) {
                    D s = Sim.get("SELECT SUM(views) v, SUM(orders) o, SUM(units) u, SUM(sales) s FROM item_daily_stats WHERE item_id = ? AND date > ?", it.get("item_id"), Sim.dateKey(now - 7L * DAY));
                    out.add(card(it).set("models", Sim.models(it.lng("item_id")).stream().map(x -> only(x, "model_id", "model_name", "model_sku", "price", "original_price", "stock")).toList(), "views7", s.lng("v"),
                            "orders7", s.lng("o"), "units7", s.lng("u"), "sales7", Py.round(s.f("s"), 2), "description", it.get("description")));
                }
                return D.of("products", out);
            }
            case "/seller/reviews": {
                String where = D.of("unreplied", "reply IS NULL AND rating_star <= 3", "negative", "rating_star <= 2", "positive", "rating_star >= 4").s(qs.s("filter"), "1=1");
                return D.of("reviews", Sim.all("SELECT c.*, i.item_name, i.emoji FROM comments c JOIN items i ON i.item_id = c.item_id WHERE " + where + " ORDER BY c.create_time DESC LIMIT 80"), "rating", Sim.shopRating());
            }
            case "/seller/chats":
                return D.of("chats", Sim.all("SELECT * FROM conversations ORDER BY awaiting_reply DESC, last_message_time DESC LIMIT 80").stream().map(c -> chatView(c, false)).toList());
            case "/seller/returns":
                return D.of("returns", Sim.all("SELECT r.*, i.item_name, i.emoji FROM returns r JOIN items i ON i.item_id = r.item_id ORDER BY (r.status = 'REQUESTED') DESC, r.create_time DESC LIMIT 60"));
            default:
        }
        if ((m = Sim.path("/store/item/(\\d+)", p)) != null) {
            D it = some(Sim.item(Long.parseLong(m.group(1))), "item");
            Object id = it.get("item_id"), tiers = Sim.parse(it.get("tier_variation"));
            return card(it).set("description", it.get("description"), "attributes", Sim.jo(it.get("attributes")), "tiers", tiers == null ? List.of() : tiers,
                    "models", Sim.models(it.lng("item_id")).stream().map(x -> only(x, "model_id", "model_name", "price", "original_price", "stock")).toList(),
                    "rating_by_star", Sim.itemRating(it.lng("item_id")).get("rating_count_by_star"),
                    "reviews", Sim.all("SELECT comment_id, buyer_username, rating_star, comment, create_time, reply, model_id FROM comments WHERE item_id = ? ORDER BY create_time DESC LIMIT 30", id));
        }
        if (post && (m = Sim.path("/store/order/(\\w+)/(confirm|review|return|cancel)", p)) != null) return buyerAction(m.group(1), m.group(2), body);
        if ((m = Sim.path("/seller/order/(\\w+)", p)) != null) return orderView(m.group(1));
        if (post && (m = Sim.path("/seller/order/(\\w+)/(ship|cancel|cancellation)", p)) != null) {
            String sn = m.group(1);
            switch (m.group(2)) {
                case "ship" -> Sim.ship(sn, BY, body.s("mode", "pickup"));
                case "cancel" -> Sim.sellerCancel(sn, body.s("reason", "OUT_OF_STOCK"), BY);
                default -> Sim.handleCancellation(sn, body.s("operation", "ACCEPT"), BY);
            }
            return orderView(sn);
        }
        if (post && (m = Sim.path("/seller/product/(\\d+)", p)) != null) {
            long id = Long.parseLong(m.group(1));
            if (body.b("prices")) Sim.updatePrice(id, perModel(body.d("prices"), "original_price"), BY);
            if (body.b("stock")) Sim.updateStock(id, perModel(body.d("stock"), "stock"), BY);
            D f = only(body, "item_name", "description", "item_status");
            f.values().removeIf(v -> v == null);
            if (!f.isEmpty()) Sim.updateItem(id, f, BY);
            if (body.b("boost")) Sim.boost(id, BY);
            return card(some(Sim.item(id), "item"));
        }
        if (post && (m = Sim.path("/seller/review/(\\d+)/reply", p)) != null) return Sim.replyComment(Long.parseLong(m.group(1)), body.s("text"), BY);
        if ((m = Sim.path("/seller/chat/(\\d+)", p)) != null) {
            long id = Long.parseLong(m.group(1));
            if (post) Sim.sellerSend(id, body.s("text"), BY);
            D c = some(Sim.get("SELECT * FROM conversations WHERE conversation_id = ?", id), "conversation");
            Sim.run("UPDATE conversations SET unread_count = 0 WHERE conversation_id = ?", id);
            return chatView(c, true).set("orders", Sim.all("SELECT * FROM orders WHERE buyer_user_id = ? ORDER BY create_time DESC LIMIT 3", c.get("buyer_user_id")).stream().map(o -> orderView(o, false)).toList());
        }
        if (post && (m = Sim.path("/seller/return/(\\w+)/(accept|offer|dispute)", p)) != null) {
            String sn = m.group(1);
            return switch (m.group(2)) {
                case "accept" -> Sim.acceptReturn(sn, BY);
                case "offer" -> Sim.offerRefund(sn, body.f("amount"), BY);
                default -> Sim.disputeReturn(sn, body.s("reason", "Item was sent in good condition"), BY);
            };
        }
        throw err("error_not_found", "unknown Shopee route " + p);
    }

    private static List<D> perModel(D values, String key) {
        List<D> out = new ArrayList<>();
        for (String k : values.keySet()) out.add(D.of("model_id", Long.parseLong(k), key, Py.flt(values.get(k))));
        return out;
    }

    private static D buyerAction(String sn, String act, D body) {
        D o = some(Sim.order(sn), "order");
        String st = o.s("order_status");
        if (o.lng("buyer_user_id") != DEMO_BUYER) throw err("error_permission", "not your order");
        switch (act) {
            case "confirm" -> {
                if (!Sim.confirmReceived(sn, "buyer")) throw err("error_order_status", "order is not waiting for confirmation");
            }
            case "review" -> {
                if (Sim.count("comments WHERE order_sn = ?", sn) > 0) throw err("error_already_reviewed", "you already reviewed this order");
                if (!GROUPS.get("completed").contains(st)) throw err("error_order_status", "you can review after delivery");
                Sim.createComment(Sim.lines(sn).get(0), sn, DEMO_BUYER, "demo_buyer", Math.max(1, Math.min(5, body.i("rating", 5))), Py.cut(body.s("comment"), 500), List.of());
            }
            case "return" -> {
                if (!Sim.requestReturn(sn, body.s("tag", "quality"), body.s("text"))) throw err("error_order_status", "this order cannot be returned now");
            }
            default -> {
                if (st.equals("UNPAID")) Sim.sellerCancel(sn, "CUSTOMER_REQUEST", "buyer");
                else if (!Sim.buyerRequestCancel(sn, body.s("reason", "Change of mind"))) throw err("error_order_status", "this order can no longer be cancelled");
            }
        }
        return orderView(sn);
    }
}
