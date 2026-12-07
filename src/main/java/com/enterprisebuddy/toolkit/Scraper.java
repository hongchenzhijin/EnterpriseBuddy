package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Space;
import com.enterprisebuddy.util.Web;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Supplier listing reader: product image, name, price and online/offline ordering signals from a public product page.
 * It never logs in, adds to cart or contacts the supplier. Prices are "listed price on that date", not quotes.
 */
public final class Scraper {
    private Scraper() {}

    private static final String STATES = "Selangor|Kuala Lumpur|Johor|Penang|Pulau Pinang|Perak|Kedah|Kelantan|Terengganu|Pahang|Negeri Sembilan|Melaka|Malacca|Sabah|Sarawak|Perlis|Putrajaya|Labuan";
    private static final List<String> ONLINE = List.of("add[\\s_-]*to[\\s_-]*(cart|bag|basket)", "buy[\\s_-]*now", "checkout", "woocommerce", "shopify", "add-to-cart", "order online", "shop now", "in stock");
    private static final List<String> OFFLINE = List.of("walk[\\s-]*in", "visit (our|the) (store|shop|outlet|showroom)", "our (outlets?|branches|showroom)", "opening hours", "operating hours", "business hours",
            "self[\\s-]*(pick[\\s-]*up|collect)", "store locator");
    private static final List<String> DELIVERY = List.of("deliver(y|ies)", "shipping", "lalamove", "courier", "nationwide");
    private static final String[][] MARKETPLACES = {{"shopee", "Shopee"}, {"lazada", "Lazada"}, {"supplybunny", "SupplyBunny"}, {"borong", "Borong"}, {"alibaba", "Alibaba"}, {"grab", "GrabMart"}, {"foodpanda", "pandamart"}};

    private static String meta(String page, String... names) {
        for (String n : names) {
            String q = Pattern.quote(n);
            Matcher m = Py.find("(?i)<meta[^>]+(?:property|name|itemprop)=[\"']" + q + "[\"'][^>]*content=[\"']([^\"']+)", page);
            if (m == null) m = Py.find("(?i)<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*(?:property|name|itemprop)=[\"']" + q + "[\"']", page);
            if (m != null) return Web.unescape(m.group(1)).trim();
        }
        return "";
    }

    private static List<D> jsonLdProducts(String page) {
        List<D> out = new ArrayList<>();
        for (String block : Py.findall("(?is)<script[^>]+application/ld\\+json[^>]*>(.*?)</script>", page)) {
            Deque<Object> stack = new ArrayDeque<>();
            try {
                Object v = Json.parse(block.trim());
                if (v != null) stack.push(v);
            } catch (IllegalArgumentException e) {
                continue;
            }
            while (!stack.isEmpty()) {
                Object x = stack.pop();
                if (x instanceof List<?> l) l.forEach(v -> {
                    if (v instanceof D || v instanceof List) stack.push(v);
                });
                else if (x instanceof D d) {
                    if ("Product".equals(d.get("@type")) || d.l("@type").contains("Product")) out.add(d);
                    d.values().forEach(v -> {
                        if (v instanceof D || v instanceof List) stack.push(v);
                    });
                }
            }
        }
        return out;
    }

    private static Object first(Object v) {
        return v instanceof List<?> l ? (l.isEmpty() ? "" : l.get(0)) : v;
    }

    private static List<String> hits(List<String> patterns, String hay) {
        Set<String> out = new TreeSet<>();
        for (String p : patterns) {
            Matcher m = Py.find("(?i)" + p, hay);
            if (m != null) out.add(m.group().toLowerCase(Locale.ROOT));
        }
        return new ArrayList<>(out);
    }

    private static String join(String base, String link) {
        try {
            return URI.create(base).resolve(link.trim().replace(" ", "%20")).toString();
        } catch (IllegalArgumentException e) {
            return link;
        }
    }

    public static D parseListing(String page, String url) {
        String text = Web.visibleText(page), name = "", image = "", price = "", currency = "", availability = "";
        Set<String> how = new LinkedHashSet<>();
        for (D p : jsonLdProducts(page)) {
            Object img = first(p.get("image"));
            name = Py.or(name, p.s("name"));
            image = Py.or(image, img instanceof D d ? d.s("url") : Py.s(img));
            if (first(p.get("offers")) instanceof D o) {
                price = Py.or(price, o.s("price", o.s("lowPrice")));
                currency = Py.or(currency, o.s("priceCurrency"));
                String a = o.s("availability");
                availability = Py.or(availability, a.substring(a.lastIndexOf('/') + 1));
            }
            if (!price.isEmpty()) how.add("structured data (JSON-LD)");
        }
        if (name.isEmpty()) name = meta(page, "og:title", "twitter:title");
        if (name.isEmpty()) {
            Matcher m = Py.find("(?is)<title[^>]*>(.*?)</title>", page);
            name = m == null ? "" : m.group(1).trim();
        }
        String social = meta(page, "og:image", "og:image:secure_url", "twitter:image");
        if (Py.full("0+(\\.0+)?", price.trim())) {
            price = "";
            how.clear();
        }
        if (price.isEmpty()) {
            price = meta(page, "product:price:amount", "og:price:amount", "price");
            currency = Py.or(currency, meta(page, "product:price:currency", "og:price:currency", "priceCurrency"));
            if (!price.isEmpty()) how.add("product meta tags");
        }
        if (price.isEmpty()) {
            Matcher m = Py.re("\\bRM\\s?(\\d{1,5}(?:,\\d{3})*(?:\\.\\d{2})?)").matcher(text);
            while (m.find()) {
                if (Py.search("(?i)(shipping|above|over|min(imum)?|spend|free|save|off|delivery|voucher|discount|up to)\\W*$", text.substring(Math.max(0, m.start() - 40), m.start()))) continue;
                price = m.group(1).replace(",", "");
                currency = "MYR";
                how.add("page text (unconfirmed - check on page)");
                break;
            }
        }
        Set<String> candidates = new LinkedHashSet<>();
        for (String c : List.of(image, social)) if (!c.isEmpty()) candidates.add(join(url, Web.unescape(c)));
        List<String> online = hits(ONLINE, page.toLowerCase(Locale.ROOT)), offline = hits(OFFLINE, text), delivery = hits(DELIVERY, text);
        String host = Py.s(URI.create(url).getHost()).toLowerCase(Locale.ROOT), market = "";
        for (String[] m : MARKETPLACES) if (market.isEmpty() && host.contains(m[0])) market = m[1];
        Matcher am = Py.find("([A-Z0-9][^.;|]{10,120}?\\b\\d{5}\\b[^.;|]{0,40}?\\b(?:" + STATES + ")\\b)", text);
        String addr = am == null ? "" : Py.tail(am.group(1).trim(), 160);
        Matcher pm = Py.find("(?:\\+?6?0)1\\d[-\\s]?\\d{3,4}[-\\s]?\\d{4}|\\+?60[-\\s]?\\d{1,2}[-\\s]?\\d{3,4}[-\\s]?\\d{4}", text);
        boolean isOnline = !online.isEmpty() || !market.isEmpty(), isOffline = !offline.isEmpty() || !addr.isEmpty();
        if (!market.isEmpty()) online.add("listed on " + market);
        if (!addr.isEmpty()) offline.add("address on page");
        return D.of("item_name", Py.cut(Web.unescape(Py.sub("\\s+", " ", name)).trim(), 160), "image_url", candidates.isEmpty() ? "" : candidates.iterator().next(),
                "image_candidates", new ArrayList<>(candidates), "listed_price", price, "currency", Py.or(currency, price.isEmpty() ? "" : "MYR"), "availability", availability,
                "price_method", how.isEmpty() ? "not found on page" : String.join(", ", how), "online_order", isOnline, "offline_purchase", isOffline,
                "delivery_mentioned", !delivery.isEmpty(), "marketplace", market, "address_found", addr, "phone_found", pm == null ? "" : pm.group(),
                "evidence", D.of("online_signals", online, "offline_signals", offline, "delivery_signals", delivery));
    }

    /** The image type by file signature (some servers send a wrong Content-Type), or "". */
    public static String imageExt(byte[] b) {
        String h = Py.toHex(java.util.Arrays.copyOf(b, 12));
        if (h.startsWith("ffd8ff")) return ".jpg";
        if (h.startsWith("89504e470d0a1a0a")) return ".png";
        if (h.startsWith("52494646") && h.endsWith("57454250")) return ".webp";
        return h.startsWith("47494638") ? ".gif" : "";
    }

    /** Saves a public image; returns its project-relative path or "". */
    static String downloadImage(String url, Path dir) {
        for (int i = 0; i < 3; i++) {
            try {
                byte[] data = Web.fetch(url, Map.of("User-Agent", Web.BROWSER_UA, "Referer", url), null, 20, 4_000_000).body();
                String ext = imageExt(data);
                if (ext.isEmpty()) return "";
                Path p = dir.resolve(Py.sha1(url).substring(0, 16) + ext);
                Disk.writeBytes(p, data);
                return Disk.rel(p);
            } catch (IOException e) {
                Py.sleep(1.5 * (i + 1));
            }
        }
        return "";
    }

    public static D scrape(String url) {
        D row = D.of("source_url", url, "retrieved_at", Py.iso());
        Web.Page page;
        try {
            page = Web.get(url, 25, 3_000_000);
        } catch (IOException e) {
            return row.set("ok", false, "error", "page could not be read: " + Py.msg(e));
        }
        row.putAll(parseListing(page.text(), page.url()));
        row.set("ok", true, "final_url", page.url());
        for (String c : row.strs("image_candidates")) {
            String local = downloadImage(c, Disk.path("data/output/supplier_images"));
            if (local.isEmpty()) continue;
            row.set("image_local", local, "image_url", c);
            break;
        }
        return row;
    }

    /** Re-reads every supplier page in supplier_research.csv and merges it with the deterministic scores. */
    public static D scrapeSuppliers(String onlyMaterial) {
        Path out = Disk.path("data/output");
        List<D> rows = Disk.csv(out.resolve("supplier_research.csv"));
        if (onlyMaterial != null) rows.removeIf(r -> !r.s("material_name").equalsIgnoreCase(onlyMaterial));
        Map<String, Future<D>> jobs = new LinkedHashMap<>();
        Map<String, D> scraped = new LinkedHashMap<>();
        try (ExecutorService ex = Executors.newFixedThreadPool(4)) {
            for (D r : rows) if (r.s("source_url").startsWith("http")) jobs.computeIfAbsent(r.s("source_url"), u -> ex.submit(Space.<D>carryCall(() -> scrape(u))::get));
            jobs.forEach((u, f) -> {
                try {
                    scraped.put(u, f.get());
                } catch (Exception e) {
                    scraped.put(u, D.of("ok", false, "error", Py.msg(e)));
                }
            });
        }
        List<D> listings = new ArrayList<>();
        for (D r : rows) {
            D s = scraped.getOrDefault(r.s("source_url"), new D());
            listings.add(D.of("material", r.s("material_name"), "supplier", r.s("supplier_name"), "score", r.s("score"), "tier", r.s("tier"), "rank", r.s("rank"), "recommended", r.s("recommended"),
                    "saved_price", r.s("listed_price"), "price_unit", r.s("price_unit"), "location", r.s("location"), "notes", r.s("notes"), "source_url", r.s("source_url"),
                    "scrape_ok", s.b("ok"), "scrape_error", s.s("error"), "item_name", s.s("item_name"), "listed_price_now", s.s("listed_price"), "currency", s.s("currency"),
                    "price_method", s.s("price_method"), "availability", s.s("availability"), "image_url", s.s("image_url"), "image_local", s.s("image_local"),
                    "online_order", s.b("online_order"), "offline_purchase", s.b("offline_purchase"), "delivery_mentioned", s.b("delivery_mentioned"), "marketplace", s.s("marketplace"),
                    "address_found", s.s("address_found"), "evidence", s.d("evidence"), "retrieved_at", s.s("retrieved_at")));
        }
        listings.sort(Comparator.comparing((D x) -> x.s("material")).thenComparing(x -> -Py.num(x.get("score"), -1)));
        D doc = D.of("generated_at", Py.fmt(Py.now(), "yyyy-MM-dd'T'HH:mm:ss"), "count", listings.size(), "scraped_ok", scraped.values().stream().filter(x -> x.b("ok")).count(), "pages", jobs.size(),
                "note", "Listed prices are what the public page showed at retrieval time; confirm with the supplier before paying.", "listings", listings);
        Disk.write(out.resolve("supplier_listings.json"), Json.pretty(doc));
        return doc;
    }
}
