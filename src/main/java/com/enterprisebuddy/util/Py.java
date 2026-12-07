package com.enterprisebuddy.util;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Shared helpers for loosely typed data: truthiness, number formatting, text, regex, time (Malaysia, UTC+8). */
public final class Py {
    private Py() {}

    public static final ZoneOffset MY = ZoneOffset.ofHours(8);
    private static final SecureRandom RNG = new SecureRandom();

    // ------------------------------------------------------------ values
    public static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        if (v instanceof BigDecimal d) return d.signum() != 0;
        if (v instanceof Number n) return n.doubleValue() != 0;
        if (v instanceof CharSequence s) return s.length() > 0;
        if (v instanceof Collection<?> c) return !c.isEmpty();
        if (v instanceof Map<?, ?> m) return !m.isEmpty();
        return true;
    }

    /** The first truthy value, else the last one. */
    @SafeVarargs
    public static <T> T or(T... vs) {
        for (T v : vs) if (truthy(v)) return v;
        return vs[vs.length - 1];
    }

    /** Text form: whole doubles keep ".0", null is "None", booleans are "True"/"False". */
    public static String str(Object v) {
        if (v == null) return "None";
        if (v instanceof Boolean b) return b ? "True" : "False";
        if (v instanceof Double d) return repr(d);
        if (v instanceof BigDecimal d) return d.toPlainString();
        if (v instanceof Map<?, ?> || v instanceof Collection<?>) return Json.dumps(v);
        return v.toString();
    }

    /** Text form where null is empty. */
    public static String s(Object v) {
        return v == null ? "" : str(v);
    }

    public static String repr(double d) {
        if (d == Math.rint(d) && Math.abs(d) < 1e16) return new BigDecimal(d).setScale(1, RoundingMode.HALF_EVEN).toPlainString();
        String t = Double.toString(d);
        return t.contains("E") ? new BigDecimal(t).toPlainString() : t;
    }

    public static double num(Object v, double def) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        if (v == null) return def;
        try {
            return Double.parseDouble(v.toString().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public static double num(Object v) {
        return num(v, 0);
    }

    /** Strict: throws IllegalArgumentException for text that is not a number. */
    public static double flt(Object v) {
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        try {
            return Double.parseDouble(v == null ? "" : v.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("could not convert to a number: '" + s(v) + "'");
        }
    }

    /** Strict whole number: truncates numbers, rejects text such as "1.5". */
    public static long lng(Object v) {
        return (long) num(v, 0);
    }

    public static int intg(Object v) {
        if (v instanceof Number n) return (int) n.doubleValue();
        if (v instanceof Boolean b) return b ? 1 : 0;
        try {
            return Integer.parseInt(v == null ? "" : v.toString().trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not a whole number: '" + s(v) + "'");
        }
    }

    /** Equality where 1, 1L and 1.0 are the same. */
    public static boolean eq(Object a, Object b) {
        if (a instanceof Number x && b instanceof Number y) return x.doubleValue() == y.doubleValue();
        return a == null ? b == null : a.equals(b);
    }

    /** Rounds the exact binary value half-even to n decimals. */
    public static double round(double x, int n) {
        if (Double.isNaN(x) || Double.isInfinite(x)) return x;
        return new BigDecimal(x).setScale(n, RoundingMode.HALF_EVEN).doubleValue();
    }

    public static long round(double x) {
        return (long) Math.rint(x);
    }

    /** Fixed n decimals. */
    public static String fx(double x, int n) {
        String t = new BigDecimal(x).setScale(n, RoundingMode.HALF_EVEN).toPlainString();
        return x < 0 && !t.startsWith("-") ? "-" + t : t;
    }

    public static String f2(double x) {
        return fx(x, 2);
    }

    /** Fixed n decimals with thousands separators. */
    public static String comma(double x, int n) {
        String t = fx(Math.abs(x), n);
        int dot = t.indexOf('.');
        String w = dot < 0 ? t : t.substring(0, dot), r = dot < 0 ? "" : t.substring(dot);
        return (x < 0 ? "-" : "") + w.replaceAll("(?<=\\d)(?=(\\d{3})+$)", ",") + r;
    }

    /** Six significant digits without trailing zeros. */
    public static String g(double x) {
        if (x == 0) return "0";
        BigDecimal d = new BigDecimal(x).round(new MathContext(6, RoundingMode.HALF_EVEN)).stripTrailingZeros();
        int exp = d.precision() - d.scale() - 1;
        if (exp < -4 || exp >= 6) {
            return d.movePointLeft(exp).stripTrailingZeros().toPlainString() + "e" + (exp < 0 ? "-" : "+") + pad(Math.abs(exp), 2);
        }
        return d.toPlainString();
    }

    public static String pad(long n, int width) {
        return String.format("%0" + width + "d", n);
    }

    // ------------------------------------------------------------ lists and text
    @SafeVarargs
    public static <T> List<T> list(T... v) {
        return new ArrayList<>(Arrays.asList(v));
    }

    /** The first n characters, without splitting an emoji. */
    public static String cut(Object v, int n) {
        String t = s(v);
        if (t.length() <= n) return t;
        if (n > 0 && Character.isHighSurrogate(t.charAt(n - 1))) n--;
        return t.substring(0, n);
    }

    /** The last n characters. */
    public static String tail(String t, int n) {
        return t.length() <= n ? t : t.substring(t.length() - n);
    }

    public static <T> List<T> first(List<T> l, int n) {
        return new ArrayList<>(l.subList(0, Math.max(0, Math.min(n, l.size()))));
    }

    public static <T> List<T> last(List<T> l, int n) {
        return new ArrayList<>(l.subList(Math.max(0, l.size() - n), l.size()));
    }

    public static String strip(String t, String chars) {
        int a = 0;
        t = rstrip(t, chars);
        while (a < t.length() && chars.indexOf(t.charAt(a)) >= 0) a++;
        return t.substring(a);
    }

    public static String rstrip(String t, String chars) {
        int b = t.length();
        while (b > 0 && chars.indexOf(t.charAt(b - 1)) >= 0) b--;
        return t.substring(0, b);
    }

    /** First letter upper case, the rest lower case. */
    public static String cap(String t) {
        return t.isEmpty() ? t : t.substring(0, 1).toUpperCase(Locale.ROOT) + t.substring(1).toLowerCase(Locale.ROOT);
    }

    public static String title(String t) {
        return re("[A-Za-z]+").matcher(t).replaceAll(r -> Matcher.quoteReplacement(cap(r.group())));
    }

    /** Split on any whitespace, without empty parts. */
    public static List<String> words(String t) {
        List<String> out = new ArrayList<>();
        for (String w : t.trim().split("\\s+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    // ------------------------------------------------------------ regex
    private static final Map<String, Pattern> PATTERNS = new ConcurrentHashMap<>();

    /** Compiled and cached; start the pattern with (?i), (?s) ... for flags. */
    public static Pattern re(String p) {
        return PATTERNS.size() > 2000 ? Pattern.compile(p) : PATTERNS.computeIfAbsent(p, Pattern::compile);
    }

    public static boolean search(String p, String text) {
        return re(p).matcher(text).find();
    }

    public static boolean full(String p, String text) {
        return re(p).matcher(text).matches();
    }

    /** The first match, or null. */
    public static Matcher find(String p, String text) {
        Matcher m = re(p).matcher(text);
        return m.find() ? m : null;
    }

    /** A match at the very start of the text, or null. */
    public static Matcher match(String p, String text) {
        Matcher m = re(p).matcher(text);
        return m.lookingAt() ? m : null;
    }

    public static String sub(String p, String rep, String text) {
        return re(p).matcher(text).replaceAll(rep);
    }

    /** Every match: group 1 when the pattern has groups, else the whole match. */
    public static List<String> findall(String p, String text) {
        List<String> out = new ArrayList<>();
        Matcher m = re(p).matcher(text);
        while (m.find()) out.add(m.groupCount() > 0 ? s(m.group(1)) : m.group());
        return out;
    }

    // ------------------------------------------------------------ time
    private static final DateTimeFormatter SEC = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mmxxx");
    private static final DateTimeFormatter MICRO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSxxx");

    public static OffsetDateTime now() {
        return OffsetDateTime.now(MY);
    }

    /** 2026-10-10T20:13:00+08:00 */
    public static String iso() {
        return iso(now());
    }

    public static String iso(OffsetDateTime t) {
        return t.format(SEC);
    }

    public static String isoMin(OffsetDateTime t) {
        return t.format(MINUTE);
    }

    public static String isoMicros() {
        return now().format(MICRO);
    }

    public static String today() {
        return now().toLocalDate().toString();
    }

    public static String fmt(OffsetDateTime t, String pattern) {
        return t.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
    }

    /** Reads an ISO date or date-time; without an offset it is Malaysia time. Null when unreadable. */
    public static OffsetDateTime when(Object v) {
        String t = s(v).trim().replace(' ', 'T');
        if (t.isEmpty()) return null;
        try {
            if (t.length() == 10) return LocalDate.parse(t).atStartOfDay().atOffset(MY);
            if (search("(Z|[+-]\\d{2}:?\\d{2})$", t.substring(10))) return OffsetDateTime.parse(t);
            return LocalDateTime.parse(t).atOffset(MY);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // ------------------------------------------------------------ ids, hashes, urls
    public static String hex(int chars) {
        byte[] b = new byte[(chars + 1) / 2];
        RNG.nextBytes(b);
        return toHex(b).substring(0, chars);
    }

    public static String toHex(byte[] b) {
        return java.util.HexFormat.of().formatHex(b);
    }

    public static String hash(String algorithm, byte[] data) {
        try {
            return toHex(MessageDigest.getInstance(algorithm).digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public static String sha1(String t) {
        return hash("SHA-1", t.getBytes(StandardCharsets.UTF_8));
    }

    /** Percent-encoding for a path or query value: spaces become %20, '/' is kept. */
    public static String quote(String t) {
        return quotePlus(t).replace("+", "%20").replace("%2F", "/").replace("*", "%2A").replace("%7E", "~");
    }

    public static String quotePlus(String t) {
        return java.net.URLEncoder.encode(t, StandardCharsets.UTF_8);
    }

    public static String unquote(String t) {
        try {
            return java.net.URLDecoder.decode(t.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return t;
        }
    }

    /** HTML-escaped text. */
    public static String esc(Object v) {
        return s(v).replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#x27;");
    }

    public static void sleep(double seconds) {
        try {
            Thread.sleep((long) (seconds * 1000));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The message of an exception, never null. */
    public static String msg(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
