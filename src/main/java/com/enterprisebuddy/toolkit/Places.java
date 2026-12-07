package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Disk;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;
import com.enterprisebuddy.util.Web;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Real nearby places from OpenStreetMap (no API key), cached in data/output/places. It only reads public map data. */
public final class Places {
    private Places() {}

    private static final Map<String, String> UA = Map.of("User-Agent", "EnterpriseBuddy-hackathon-demo/1.0 (student project; synthetic business)");
    private static final List<String> OVERPASS = List.of("https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter", "https://overpass.kumi.systems/api/interpreter", "https://overpass-api.de/api/interpreter");
    private static final Map<String, String[][]> KINDS = Map.of(
            "competitors", new String[][]{{"shop", "bakery|confectionery|pastry|deli"}, {"amenity", "cafe|fast_food|food_court"}, {"shop", "beverages|tea|coffee"}},
            "suppliers", new String[][]{{"shop", "wholesale|supermarket|convenience|greengrocer|butcher|bakery_supplies|kitchen|packaging|frozen_food"}, {"shop", "general|department_store"}});
    private static long lastCall;

    /** Nominatim allows about one request per second. */
    private static synchronized void throttle() {
        long wait = lastCall + 1100 - System.currentTimeMillis();
        if (wait > 0) Py.sleep(wait / 1000.0);
        lastCall = System.currentTimeMillis();
    }

    public static String slug(String text) {
        return Py.or(Py.cut(Py.strip(Py.sub("[^a-z0-9]+", "_", text.toLowerCase(Locale.ROOT)), "_"), 60), "place");
    }

    /** {query, name, lat, lon} or null. country may be "" for anywhere. */
    public static D geocode(String query, String country) throws IOException {
        throttle();
        String url = "https://nominatim.openstreetmap.org/search?q=" + Py.quotePlus(query) + "&format=json&limit=1&addressdetails=1" + (country.isEmpty() ? "" : "&countrycodes=" + country);
        if (!(Json.parse(Web.fetch(url, UA, null, 40, 2_000_000).text()) instanceof List<?> rows) || rows.isEmpty()) return null;
        D r = (D) rows.get(0);
        return D.of("query", query, "name", r.get("display_name"), "lat", Py.flt(r.get("lat")), "lon", Py.flt(r.get("lon")));
    }

    public static double distance(double aLat, double aLon, double bLat, double bLon) {
        double p = Math.PI / 180, h = Math.pow(Math.sin((bLat - aLat) * p / 2), 2) + Math.cos(aLat * p) * Math.cos(bLat * p) * Math.pow(Math.sin((bLon - aLon) * p / 2), 2);
        return 2 * 6371000 * Math.asin(Math.sqrt(h));
    }

    private static String address(D t) {
        List<String> parts = new ArrayList<>(List.of(t.s("addr:housenumber"), t.s("addr:street"), t.s("addr:suburb", t.s("addr:city")), t.s("addr:postcode")));
        parts.removeIf(String::isEmpty);
        return parts.isEmpty() ? t.s("addr:full") : String.join(", ", parts);
    }

    public static Path cacheFile(String query, String kind, int radius) {
        return Disk.path("data/output/places").resolve(slug(query) + "__" + kind + "__" + radius + ".json");
    }

    /** Places near a named area; on failure the result has an "error". */
    public static D nearby(String query, String kind, int radius) {
        if (!KINDS.containsKey(kind)) throw new IllegalArgumentException("kind must be one of competitors, suppliers");
        Path cache = cacheFile(query, kind, radius);
        if (Disk.exists(cache)) return Disk.json(cache);
        D center;
        try {
            center = geocode(query, "my");
        } catch (IOException | IllegalArgumentException e) {
            return D.of("query", query, "kind", kind, "error", "Map search service unavailable: " + Py.msg(e));
        }
        if (center == null) return D.of("query", query, "kind", kind, "error", "Could not find '" + query + "' on the map. Try a fuller name, e.g. 'Universiti Malaya, Kuala Lumpur'.");
        double lat = center.f("lat"), lon = center.f("lon");
        StringBuilder parts = new StringBuilder();
        for (String[] k : KINDS.get(kind)) parts.append("nwr[\"").append(k[0]).append("\"~\"^(").append(k[1]).append(")$\"][\"name\"](around:").append(radius).append(',').append(lat).append(',').append(lon).append(");");
        String form = "data=" + Py.quotePlus("[out:json][timeout:30];(" + parts + ");out center 120;");
        D data = null;
        String err = "";
        for (String ep : OVERPASS) {
            try {
                data = Json.obj(Web.fetch(ep, UA, form, 40, 8_000_000).text());
                break;
            } catch (IOException | IllegalArgumentException e) {  // busy or down: try the next mirror
                err = Py.msg(e);
                Py.sleep(1);
            }
        }
        if (data == null) return D.of("query", query, "kind", kind, "center", center, "error", "Map search service unavailable: " + err);
        List<D> places = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (D e : data.onlyDicts("elements")) {
            D t = e.d("tags"), c = e.get("lat") == null ? e.d("center") : e;
            if (c.get("lat") == null || !t.b("name")) continue;
            double la = c.f("lat"), lo = c.f("lon");
            if (!seen.add(t.s("name").toLowerCase(Locale.ROOT) + "|" + Py.round(la, 4) + "|" + Py.round(lo, 4))) continue;
            places.add(D.of("name", t.s("name"), "category", t.s("shop", t.s("amenity")).replace("_", " "), "lat", la, "lon", lo, "distance_m", Py.round(distance(lat, lon, la, lo)),
                    "address", address(t), "opening_hours", t.s("opening_hours"), "phone", t.s("phone", t.s("contact:phone")), "website", t.s("website", t.s("contact:website")),
                    "brand", t.s("brand"), "cuisine", t.s("cuisine").replace(";", ", "), "osm_url", "https://www.openstreetmap.org/" + e.s("type") + "/" + e.s("id"),
                    "directions_url", "https://www.google.com/maps/dir/?api=1&destination=" + la + "," + lo));
        }
        places.sort(Comparator.comparing(p -> p.lng("distance_m")));
        places = Py.first(places, 60);
        D cats = new D(), sorted = new D();
        for (D p : places) cats.put(p.s("category"), cats.i(p.s("category")) + 1);
        cats.keySet().stream().sorted(Comparator.comparing(k -> -cats.i(k))).forEach(k -> sorted.put(k, cats.get(k)));
        D result = D.of("query", query, "kind", kind, "radius_m", radius, "center", center, "count", places.size(), "by_category", sorted,
                "independent_count", places.stream().filter(p -> !p.b("brand")).count(), "source", "OpenStreetMap contributors (Nominatim + Overpass API)", "places", places,
                "retrieved_at", Py.fmt(Py.now(), "yyyy-MM-dd'T'HH:mm:ss"));
        Disk.write(cache, Json.pretty(result));
        return result;
    }
}
