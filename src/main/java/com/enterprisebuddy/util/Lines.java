package com.enterprisebuddy.util;

import com.enterprisebuddy.arrays.Dict;
import com.enterprisebuddy.arrays.Seq;

/**
 * The format of the app's .txt data files: one record on each line, as name=value fields with | between them.
 * <pre>
 * rules[]|id=R2|material=Flour|trigger.type=schedule|enabled=true     one of the "rules"
 * []|id=S1|item=Banana Muffin|qty=3|price=5.0                         one record of a file that is a single list
 * last_check=2026-12-08T09:00:00+08:00                                a single value
 * </pre>
 * "a.b" is field b inside a, and "a[0]" the first item of list a. Text that looks like a number, true, false, null, {} or [] is
 * put in quotes. A \ goes before a special character, and \n is a new line.
 */
public final class Lines {
    private Lines() {}

    /** A data file has a line that cannot be read. */
    public static class BadLineException extends IllegalArgumentException {
        BadLineException(String line, String why) {
            super("unreadable data line (" + why + "): " + Py.cut(line, 80));
        }
    }

    private static final String NUMBER = "-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?";

    // ------------------------------------------------------------ writing
    /** The whole file for a D, a list or a single value. */
    public static String write(Object v) {
        StringBuilder b = new StringBuilder();
        if (v instanceof Dict<?, ?> d && !d.isEmpty()) d.forEach((k, x) -> part(b, name(String.valueOf(k)), x));
        else part(b, "", v);
        return b.toString();
    }

    private static void part(StringBuilder b, String name, Object v) {
        if (v instanceof Dict<?, ?> d && !d.isEmpty()) b.append(name).append('|').append(record(d)).append('\n');
        else if (v instanceof Iterable<?> l && l.iterator().hasNext()) for (Object x : l) b.append(name).append("[]|").append(record(x)).append('\n');
        else b.append(name).append('=').append(value(v)).append('\n');
    }

    /** One record as a line, without the line end. */
    public static String record(Object v) {
        StringBuilder b = new StringBuilder();
        fields(b, "", v);
        return b.toString();
    }

    private static void fields(StringBuilder b, String path, Object v) {
        if (v instanceof Dict<?, ?> d && !d.isEmpty()) d.forEach((k, x) -> fields(b, path + (path.isEmpty() ? "" : ".") + name(String.valueOf(k)), x));
        else if (v instanceof Iterable<?> l && l.iterator().hasNext()) {
            int i = 0;
            for (Object x : l) fields(b, path + "[" + i++ + "]", x);
        } else b.append(b.isEmpty() ? "" : "|").append(path).append('=').append(value(v));
    }

    /** An empty name is written as \e, so that it is not taken for "no name". */
    private static String name(String t) {
        return t.isEmpty() ? "\\e" : escape(t, "\\|=.[]");
    }

    private static String value(Object v) {
        if (v == null) return "null";
        if (v instanceof Dict) return "{}";
        if (v instanceof Iterable) return "[]";
        if (v instanceof Boolean || v instanceof Number) return Json.dumps(v);
        String t = v.toString();
        boolean quote = Py.full("(?s)" + NUMBER + "|true|false|null|\\{}|\\[]|\".*|\\s.*|.*\\s", t);
        return quote ? '"' + escape(t, "\\|") + '"' : escape(t, "\\|");
    }

    private static String escape(String t, String special) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (special.indexOf(c) >= 0) b.append('\\').append(c);
            else b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------ reading
    /** What write() was given: a D, a Seq or a single value. */
    public static Object read(String text) {
        D all = new D();
        Seq<Object> list = new Seq<>();
        Object single = null;
        boolean any = false;
        for (String line : text.split("\r?\n")) {
            if (line.isEmpty()) continue;
            any = true;
            int bar = end(line, 0, "|"), eq = end(line, 0, "=");
            String name = line.substring(0, Math.min(bar, eq));
            if (eq < bar) {
                if (name.isEmpty()) single = plain(line.substring(eq + 1), line);
                else all.put(unescape(name), plain(line.substring(eq + 1), line));
            } else if (bar == line.length()) throw new BadLineException(line, "no value");
            else {
                Object v = readRecord(line.substring(bar + 1));
                if (name.equals("[]")) list.add(v);
                else if (name.endsWith("[]")) all.ll(unescape(name.substring(0, name.length() - 2))).add(v);
                else all.put(unescape(name), v);
            }
        }
        if (!any) throw new BadLineException("", "empty file");
        return !all.isEmpty() ? all : !list.isEmpty() ? list : single;
    }

    /** The record on one line. */
    public static Object readRecord(String line) {
        Object record = null;
        for (int a = 0; a <= line.length(); ) {
            int b = end(line, a, "|"), eq = end(line, a, "=");
            if (eq >= b) throw new BadLineException(line, "a field has no =");
            record = put(record, line.substring(a, eq), plain(line.substring(eq + 1, b), line), line);
            a = b + 1;
        }
        return record;
    }

    /** Stores a value at a path below a D or a list (a new one when into is null) and returns that D or list. */
    @SuppressWarnings("unchecked")
    private static Object put(Object into, String path, Object v, String line) {
        if (path.isEmpty()) return v;
        if (path.startsWith("[")) {
            Seq<Object> l = into == null ? new Seq<>() : into instanceof Seq ? (Seq<Object>) into : null;
            int close = path.indexOf(']'), i = close < 2 || l == null ? -1 : (int) Py.num(path.substring(1, close), -1);
            if (i < 0 || i > l.size()) throw new BadLineException(line, "bad list field");
            if (i == l.size()) l.add(null);
            l.set(i, put(l.get(i), rest(path, close + 1), v, line));
            return l;
        }
        D d = into == null ? new D() : into instanceof D x ? x : null;
        if (d == null) throw new BadLineException(line, "bad field");
        int b = end(path, 0, ".[");
        String k = unescape(path.substring(0, b));
        d.put(k, put(d.get(k), rest(path, b), v, line));
        return d;
    }

    private static String rest(String path, int from) {
        return path.startsWith(".", from) ? path.substring(from + 1) : path.substring(from);
    }

    /** The first place from here on with one of these characters and no \ before it; else the end. */
    private static int end(String t, int from, String stop) {
        for (int i = from; i < t.length(); i++) {
            if (t.charAt(i) == '\\') i++;
            else if (stop.indexOf(t.charAt(i)) >= 0) return i;
        }
        return t.length();
    }

    private static Object plain(String t, String line) {
        if (t.startsWith("\"")) {
            if (t.length() < 2 || !t.endsWith("\"")) throw new BadLineException(line, "a quote is missing");
            return unescape(t.substring(1, t.length() - 1));
        }
        return switch (t) {
            case "null" -> null;
            case "true" -> true;
            case "false" -> false;
            case "{}" -> new D();
            case "[]" -> new Seq<>();
            default -> Py.full(NUMBER, t) ? number(t) : unescape(t);
        };
    }

    private static Object number(String t) {
        try {
            return Long.parseLong(t);
        } catch (NumberFormatException e) {  // a decimal, or too big for a long
            return Double.parseDouble(t);
        }
    }

    private static String unescape(String t) {
        if (t.indexOf('\\') < 0) return t;
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '\\' && i + 1 < t.length()) {
                c = t.charAt(++i);
                if (c == 'e') continue;
                if (c == 'n') c = '\n';
                else if (c == 'r') c = '\r';
            }
            b.append(c);
        }
        return b.toString();
    }
}
