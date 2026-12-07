package com.enterprisebuddy.toolkit;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Py;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.enterprisebuddy.toolkit.Core.MC;
import static com.enterprisebuddy.toolkit.Core.dec;
import static com.enterprisebuddy.toolkit.Core.q2;

/**
 * Supplier scoring, computed by code from fields recorded from the source - never estimated by the model.
 * Full tier = price 40 + delivery 20 + minimum order 15 + reliability 15 + location 10 = 100.
 * Light tier = price 40 + reliability 15 + location 10 = 65.
 */
public final class Suppliers {
    private Suppliers() {}

    public static final List<String> RESEARCH_COLUMNS = List.of("material_name", "tier", "supplier_name", "listed_price", "currency",
            "price_unit", "comparable_price", "minimum_order", "delivery_or_lead_time", "seller_type", "listing_updated_within_90d",
            "location", "source_url", "retrieved_at", "available", "material_match", "score", "score_breakdown", "rank", "recommended", "notes");

    private static final Map<String, String> BASE = Map.ofEntries(Map.entry("kg", "g"), Map.entry("g", "g"), Map.entry("l", "ml"),
            Map.entry("litre", "ml"), Map.entry("litres", "ml"), Map.entry("ml", "ml"), Map.entry("pcs", "pcs"), Map.entry("piece", "pcs"),
            Map.entry("pieces", "pcs"), Map.entry("unit", "pcs"), Map.entry("units", "pcs"));
    private static final List<String> THOUSAND = List.of("kg", "l", "litre", "litres");

    /** "5 kg" is value 5, unit g, base 5000. base is null when the unit is unknown. */
    public record Amount(BigDecimal value, String unit, BigDecimal base) {}

    public static Amount parseAmountUnit(String text) {
        List<String> parts = Py.words(Py.s(text).toLowerCase(Locale.ROOT).replace(",", ""));
        BigDecimal value = parts.isEmpty() ? null : dec(parts.get(0));
        if (value == null) return null;
        String unit = parts.size() > 1 ? parts.get(1) : "", base = BASE.get(unit);
        if (base == null) return new Amount(value, unit, null);
        return new Amount(value, base, THOUSAND.contains(unit) ? value.multiply(BigDecimal.valueOf(1000)) : value);
    }

    /** "3-5 days" gives 5: the highest stated day number, or null. */
    static Integer parseDays(String text) {
        Integer max = null;
        for (String tok : Py.words(Py.s(text).toLowerCase(Locale.ROOT).replace("days", " ").replace("day", " ").replace("-", " "))) {
            double d = Py.num(Py.strip(tok, "~<>+"), Double.NaN);
            if (!Double.isNaN(d) && (max == null || (int) d > max)) max = (int) d;
        }
        return max;
    }

    static int deliveryScore(String text) {
        Integer d = parseDays(text);
        return d == null ? 0 : d <= 2 ? 20 : d <= 5 ? 12 : d <= 10 ? 6 : 0;
    }

    /** 15 = covers up to 4 weeks of use; 8 = up to 3 months; 0 = more than that or not stated. */
    static int moqScore(String minimumOrder, BigDecimal use4w, BigDecimal use3m, String unit) {
        Amount a = parseAmountUnit(minimumOrder);
        if (a == null || a.base == null || !a.unit.equals(unit)) return 0;
        if (use4w != null && a.base.compareTo(use4w) <= 0) return 15;
        return use3m != null && a.base.compareTo(use3m) <= 0 ? 8 : 0;
    }

    static int reliabilityScore(String seller, String updated) {
        int n = List.of("official_shop", "official shop", "official", "rated_seller", "rated seller", "rated", "verified")
                .contains(Py.s(seller).trim().toLowerCase(Locale.ROOT)) ? 10 : 0;
        return n + (List.of("yes", "true", "y").contains(Py.s(updated).trim().toLowerCase(Locale.ROOT)) ? 5 : 0);
    }

    static int locationScore(String location) {
        return Py.s(location).toLowerCase(Locale.ROOT).contains("malaysia") ? 10 : 0;
    }

    public record Score(BigDecimal total, String breakdown) {}

    static Score scoreRow(D row, BigDecimal lowest, String tier, BigDecimal use4w, BigDecimal use3m, String unit) {
        BigDecimal price = dec(row.get("comparable_price")), part = null;
        List<String> bits = new ArrayList<>();
        if (price == null || lowest == null || price.signum() <= 0) {
            bits.add("price=not comparable (pack size not stated)");
        } else {
            part = q2(BigDecimal.valueOf(40).multiply(lowest.divide(price, MC), MC));
            bits.add("price=" + part);
        }
        int rel = reliabilityScore(row.s("seller_type"), row.s("listing_updated_within_90d")), loc = locationScore(row.s("location")), rest = rel + loc;
        if (tier.equals("light")) {
            bits.addAll(List.of("reliability=" + rel, "location=" + loc, "light tier - score out of 65"));
        } else {
            int d = deliveryScore(row.s("delivery_or_lead_time")), m = moqScore(row.s("minimum_order"), use4w, use3m, unit);
            bits.addAll(List.of("delivery=" + d, "moq=" + m, "reliability=" + rel, "location=" + loc));
            rest += d + m;
        }
        return new Score(part == null ? null : q2(part.add(BigDecimal.valueOf(rest))), String.join("; ", bits));
    }

    private static boolean eligible(D r) {
        return r.get("score") != null && r.s("available", "yes").equals("yes") && r.s("material_match", "yes").equals("yes");
    }

    private static BigDecimal lowest(List<D> rows) {
        return rows.stream().map(r -> dec(r.get("comparable_price"))).filter(p -> p != null && p.signum() > 0)
                .min(Comparator.naturalOrder()).orElse(null);
    }

    /**
     * Scores every supplier row for one material, ranks them and recommends the top 3. Only a priced, available listing of the
     * specified material can be recommended; the rest are kept as evidence with the reason.
     */
    public static List<D> scoreMaterial(List<D> rows, String tier, BigDecimal use4w, BigDecimal use3m, String unit) {
        BigDecimal low = lowest(rows.stream().filter(r -> !r.s("available", "yes").equals("no") && r.s("material_match", "yes").equals("yes")).toList());
        if (low == null) low = lowest(rows);
        List<D> scored = new ArrayList<>();
        for (D r : rows) {
            Score sc = scoreRow(r, low, tier, use4w, use3m, unit);
            D x = r.with("score", sc.total == null ? null : sc.total.toPlainString(), "score_breakdown", sc.breakdown);
            if (!x.containsKey("available")) x.put("available", "yes");
            if (!x.containsKey("material_match")) x.put("material_match", "yes");
            scored.add(x);
        }
        scored.sort(Comparator.comparing((D r) -> eligible(r) ? new BigDecimal(r.s("score")).negate() : BigDecimal.ONE));
        int rank = 0, seen = 0;
        for (D r : scored) {
            r.put("rank", ++rank);
            if (eligible(r)) {
                r.put("recommended", ++seen <= 3 ? "yes" : "no");
                continue;
            }
            r.put("recommended", "no");
            String note = Py.rstrip(r.s("notes"), " |");
            if (r.get("score") == null && !note.toLowerCase(Locale.ROOT).contains("not comparable")) {
                note = Py.strip(note + " | NOT RECOMMENDED: no comparable price recorded from this source, so it cannot be compared.", " |");
            }
            if (r.s("available", "yes").equals("no") && !note.toLowerCase(Locale.ROOT).contains("unavailable")) {
                note = Py.strip(note + " | NOT RECOMMENDED: listing marked unavailable/inactive at source - cannot be ordered.", " |");
            }
            if (r.s("material_match", "yes").equals("no") && !note.toLowerCase(Locale.ROOT).contains("substitute")) {
                note = Py.strip(note + " | SUBSTITUTE - not the specified material; shown for owner review, not recommended.", " |");
            }
            r.put("notes", note);
        }
        return scored;
    }

    /** Packs needed to cover a quantity, rounded up. */
    static BigDecimal packs(BigDecimal need, BigDecimal pack) {
        return need.divide(pack, 0, RoundingMode.CEILING);
    }
}
