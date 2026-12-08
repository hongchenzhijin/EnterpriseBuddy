package com.enterprisebuddy.console;

import com.enterprisebuddy.arrays.Seq;
import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Py;

import java.time.LocalDate;

import static com.enterprisebuddy.util.Py.cut;

/**
 * App settings, app connections, the online shop menu and the owner's own sales log. Connections are SIMULATED links:
 * only the public page or shop handle is stored, never passwords, tokens, bank or card details.
 */
public final class Settings {
    private Settings() {}

    public static final Seq<String> MODES = Seq.of("approve_at_end", "ask_me", "auto"), STYLES = Seq.of("smart", "plan");
    private static final Seq<String> DEFAULT_ON = Seq.of("instagram", "linkedin", "whatsapp", "shop");

    private static D a(String id, String kind, String name, String icon, boolean live, String what) {
        return D.of("id", id, "kind", kind, "name", name, "icon", icon, "live", live, "portal", live ? "/" + id + "/" : null, "what", what);
    }

    /** live = a demo app in this project that really exchanges data with Enterprise Buddy. */
    public static final Seq<D> APPS = Seq.of(
            a("instagram", "social", "Instagram", "📸", true, "Scheduled posts go out to your feed; DMs land in Messages."),
            a("linkedin", "social", "LinkedIn", "💼", true, "Job posts and Easy Apply candidates for hiring helpers."),
            a("whatsapp", "social", "WhatsApp Business", "💬", true, "Customer chats land in Messages; auto-reply can take orders."),
            a("facebook", "social", "Facebook Page", "📘", false, "Share your posts to your page (simulated link)."),
            a("tiktok", "social", "TikTok", "🎵", false, "Post short videos from your campaign drafts (simulated link)."),
            a("shop", "merchant", "Enterprise Buddy Shop (your website)", "🛍️", true, "Your own online ordering page. Orders land in Orders and count in the Dashboard."),
            a("shopee", "merchant", "Shopee", "🧡", true, "The demo Shopee shop (storefront + Seller Centre). Its orders, buyers, chats and reviews flow into Enterprise Buddy; the Shopee agent proposes actions you approve."),
            a("grabfood", "merchant", "GrabFood", "🟢", false, "Delivery orders from GrabFood (simulated link)."),
            a("foodpanda", "merchant", "foodpanda", "🩷", false, "Delivery orders from foodpanda (simulated link)."),
            a("bank", "payments", "Online banking (DuitNow / FPX)", "", false, "Incoming transfers appear in Money Flow and are matched to orders (simulated feed — no bank login is ever stored)."),
            a("tng", "payments", "Touch 'n Go eWallet", "", false, "eWallet payments appear in Money Flow and are matched to orders (simulated feed — no PIN or login is ever stored)."));

    private static D load() {
        D d = Store.objOr(Store.file("settings.txt")), app = D.of("mode", "approve_at_end", "answer_style", "smart", "owner_name", "", "currency", "MYR");
        app.putAll(d.d("app"));
        d.put("app", app);
        d.dd("connections");
        d.dd("shop_menu");
        return d;
    }

    private static void save(D d) {
        Store.write("settings.txt", d);
    }

    public static D app() {
        return load().d("app");
    }

    public static D saveApp(D patch) {
        synchronized (Store.LOCK) {
            D d = load(), app = d.d("app");
            if (MODES.contains(patch.s("mode"))) app.put("mode", patch.s("mode"));
            if (STYLES.contains(patch.s("answer_style"))) app.put("answer_style", patch.s("answer_style"));
            if (patch.containsKey("owner_name")) app.put("owner_name", cut(patch.s("owner_name").trim(), 60));
            save(d);
            return app;
        }
    }

    public static Seq<D> connections(String bid) {
        D saved = load().d("connections").d(bid);
        Seq<D> out = new Seq<>();
        for (D x : APPS) {
            D c = saved.b(x.s("id")) ? saved.d(x.s("id")) : D.of("connected", DEFAULT_ON.contains(x.s("id")), "handle", "");
            out.add(x.with("connected", c.b("connected"), "handle", c.s("handle"), "connected_at", c.get("at")));
        }
        return out;
    }

    /** One app's connection, or null for an unknown app. */
    public static D connection(String bid, String app) {
        return connections(bid).stream().filter(c -> c.s("id").equals(app)).findFirst().orElse(null);
    }

    public static boolean connected(String bid, String app) {
        D c = connection(bid, app);
        return c != null && c.b("connected");
    }

    public static D setConnection(String bid, String app, boolean on, String handle) {
        if (APPS.stream().noneMatch(a -> a.s("id").equals(app))) throw new IllegalArgumentException("unknown app");
        synchronized (Store.LOCK) {
            D d = load();
            d.d("connections").dd(bid).put(app, D.of("connected", on, "handle", cut(handle.trim(), 80), "at", Py.iso()));
            save(d);
        }
        return connection(bid, app);
    }

    // ------------------------------------------------------------ LinkedIn company page
    public static D linkedinProfile(String bid) {
        return load().d("linkedin_profile").d(bid);
    }

    public static D saveLinkedinProfile(String bid, D patch) {
        synchronized (Store.LOCK) {
            D d = load(), p = d.dd("linkedin_profile").dd(bid);
            for (String k : Seq.of("tagline", "industry", "location", "hq", "website", "size", "founded", "overview", "specialties", "industryTags", "followers")) {
                if (!patch.containsKey(k)) continue;
                switch (k) {
                    case "specialties", "industryTags" -> p.put(k, tags(patch.get(k), 40, 10));
                    case "founded", "followers" -> {
                        double n = Py.num(patch.get(k), -1);
                        if (n >= 0) p.put(k, (int) n);
                    }
                    default -> p.put(k, cut(patch.s(k).trim(), k.equals("overview") ? 1500 : 160));
                }
            }
            save(d);
            return p;
        }
    }

    /** A list, or comma-separated text, as short clean strings. */
    static Seq<String> tags(Object v, int len, int max) {
        Seq<String> out = new Seq<>();
        for (Object x : v instanceof Seq<?> l ? l : Seq.of((Object[]) Py.s(v).split(","))) {
            if (!Py.s(x).isBlank() && out.size() < max) out.add(cut(Py.s(x).trim(), len));
        }
        return out;
    }

    // ------------------------------------------------------------ shop menu
    public static Seq<D> shopMenu(String bid) {
        D d = load().d("shop_menu");
        if (d.get(bid) != null) return d.ds(bid);
        Seq<D> out = new Seq<>();
        if (!Workspace.biz(bid).b("uses_sample_data")) return out;
        for (D r : Disk.table(Disk.path("data/sample/menu.txt"))) {
            if (r.s("available", "yes").equals("yes")) out.add(D.of("item", r.s("item_name"), "price", r.f("price"), "note", r.s("allergens_note").replace("; synthetic note", "")));
        }
        return out;
    }

    private static Double money(Object v) {
        double x = Py.num(Py.s(v).isEmpty() ? null : v, Double.NaN);
        return Double.isNaN(x) || Double.isInfinite(x) ? null : Py.round(x, 2);
    }

    public static Seq<D> saveShopMenu(String bid, Seq<D> rows) {
        Seq<D> clean = new Seq<>(), before = shopMenu(bid);
        for (D r : Py.first(rows, 40)) {
            String name = cut(r.s("item").trim(), 80);
            Double price = money(r.get("price"));
            if (!name.isEmpty() && price != null && price >= 0) clean.add(D.of("item", name, "price", price, "note", cut(r.s("note").trim(), 120), "cost", money(r.get("cost"))));
        }
        synchronized (Store.LOCK) {
            D d = load();
            d.d("shop_menu").put(bid, clean);
            save(d);
        }
        Social.menuChanged(bid, before, clean);  // new items and price changes get an announcement post the owner can abort
        return clean;
    }

    public record Cart(Seq<D> lines, double total) {}

    /** Prices a cart from the shop menu only (the customer's page never sets prices). */
    public static Cart priceCart(String bid, Seq<D> cart) {
        Seq<D> lines = new Seq<>(), menu = shopMenu(bid);
        double total = 0;
        for (D c : cart) {
            D m = menu.stream().filter(x -> x.s("item").equals(c.s("item"))).findFirst().orElse(null);
            int qty = Math.max(0, Math.min(99, c.i("qty")));
            if (m == null || qty == 0) continue;
            double line = Py.round(m.f("price") * qty, 2);
            total += line;
            lines.add(D.of("item", m.s("item"), "qty", qty, "price", Py.f2(m.f("price")), "line_total", Py.f2(line)));
        }
        return new Cart(lines, Py.round(total, 2));
    }

    // ------------------------------------------------------------ sales the owner records by hand
    public static Seq<D> sales(String bid) {
        Seq<D> rows = Store.rows("sales_log.txt");
        rows.removeIf(s -> !s.s("business_id").equals(bid));
        return rows;
    }

    /** A valid ISO day, else today. */
    static String day(Object v) {
        try {
            return LocalDate.parse(cut(v, 10)).toString();
        } catch (RuntimeException e) {
            return Py.today();
        }
    }

    public static D addSale(String bid, D s) {
        Double price = money(s.get("price"));
        double q = s.b("qty") ? Py.num(s.get("qty"), Double.NaN) : 1;
        if (price == null || price < 0 || Double.isNaN(q)) throw new IllegalArgumentException("Give a quantity and a price per item.");
        String item = cut(s.s("item").trim(), 80);
        if (item.isEmpty()) throw new IllegalArgumentException("Which item did you sell?");
        Object cost = money(s.get("cost"));
        if (cost == null) cost = shopMenu(bid).stream().filter(m -> m.s("item").equalsIgnoreCase(item)).map(m -> m.get("cost")).filter(java.util.Objects::nonNull).findFirst().orElse(null);
        D row = D.of("id", "S" + Py.hex(6), "business_id", bid, "date", day(s.get("date")), "item", item, "qty", Math.max(1, (int) q), "price", price, "cost", cost,
                "channel", cut(s.s("channel", "walk-in"), 30), "note", cut(s.s("note"), 200), "created_at", Py.iso());
        synchronized (Store.LOCK) {
            Seq<D> rows = Store.rows("sales_log.txt");
            rows.add(row);
            Store.write("sales_log.txt", rows);
        }
        return row;
    }

    public static boolean deleteSale(String id) {
        synchronized (Store.LOCK) {
            Seq<D> rows = Store.rows("sales_log.txt");
            boolean hit = rows.removeIf(s -> s.s("id").equals(id));
            Store.write("sales_log.txt", rows);
            return hit;
        }
    }
}
