package com.enterprisebuddy.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Small JSON reader/writer. Objects become {@link D}, arrays ArrayList, whole numbers Long, decimals Double. */
public final class Json {
    private final String s;
    private int p;

    private Json(String s) {
        this.s = s;
    }

    public static class JsonException extends IllegalArgumentException {
        public JsonException(String m) {
            super(m);
        }
    }

    public static Object parse(String text) {
        Json j = new Json(text);
        Object v = j.value(0);
        j.ws();
        if (j.p != j.s.length()) throw j.err("extra data");
        return v;
    }

    public static D obj(String text) {
        if (parse(text) instanceof D d) return d;
        throw new JsonException("expected a JSON object");
    }

    private JsonException err(String m) {
        return new JsonException(m + " at character " + p);
    }

    private void ws() {
        while (p < s.length() && " \n\r\t﻿".indexOf(s.charAt(p)) >= 0) p++;
    }

    private Object value(int depth) {
        if (depth > 200) throw err("nested too deeply");
        ws();
        if (p >= s.length()) throw err("unexpected end");
        char c = s.charAt(p);
        if (c == '{') {
            D d = new D();
            p++;
            ws();
            if (peek('}')) return d;
            while (true) {
                ws();
                if (p >= s.length() || s.charAt(p) != '"') throw err("expected a key");
                String k = string();
                ws();
                if (!peek(':')) throw err("expected ':'");
                d.put(k, value(depth + 1));
                ws();
                if (peek(',')) continue;
                if (peek('}')) return d;
                throw err("expected ',' or '}'");
            }
        }
        if (c == '[') {
            List<Object> l = new ArrayList<>();
            p++;
            ws();
            if (peek(']')) return l;
            while (true) {
                l.add(value(depth + 1));
                ws();
                if (peek(',')) continue;
                if (peek(']')) return l;
                throw err("expected ',' or ']'");
            }
        }
        if (c == '"') return string();
        if (s.startsWith("true", p)) {
            p += 4;
            return true;
        }
        if (s.startsWith("false", p)) {
            p += 5;
            return false;
        }
        if (s.startsWith("null", p)) {
            p += 4;
            return null;
        }
        int st = p;
        while (p < s.length() && "0123456789+-.eE".indexOf(s.charAt(p)) >= 0) p++;
        String n = s.substring(st, p);
        try {
            if (n.indexOf('.') < 0 && n.indexOf('e') < 0 && n.indexOf('E') < 0) return Long.parseLong(n);
            return Double.parseDouble(n);
        } catch (NumberFormatException e) {
            p = st;
            throw err("unexpected character");
        }
    }

    private boolean peek(char c) {
        if (p < s.length() && s.charAt(p) == c) {
            p++;
            return true;
        }
        return false;
    }

    private String string() {
        StringBuilder b = new StringBuilder();
        p++;
        while (true) {
            if (p >= s.length()) throw err("unterminated string");
            char c = s.charAt(p++);
            if (c == '"') return b.toString();
            if (c < 0x20) throw err("control character in string");
            if (c != '\\') {
                b.append(c);
                continue;
            }
            if (p >= s.length()) throw err("unterminated string");
            char e = s.charAt(p++);
            switch (e) {
                case '"', '\\', '/' -> b.append(e);
                case 'n' -> b.append('\n');
                case 't' -> b.append('\t');
                case 'r' -> b.append('\r');
                case 'b' -> b.append('\b');
                case 'f' -> b.append('\f');
                case 'u' -> {
                    if (p + 4 > s.length()) throw err("bad unicode escape");
                    try {
                        b.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                    } catch (NumberFormatException x) {
                        throw err("bad unicode escape");
                    }
                    p += 4;
                }
                default -> throw err("bad escape");
            }
        }
    }

    /** One line: {"a": 1, "b": [2]} */
    public static String dumps(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, -1, 0, false);
        return b.toString();
    }

    /** Indented by two spaces. */
    public static String pretty(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, 2, 0, false);
        return b.toString();
    }

    /** One line with sorted keys. */
    public static String sorted(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v, -1, 0, true);
        return b.toString();
    }

    private static void nl(StringBuilder b, int ind, int lvl) {
        if (ind > 0) b.append('\n').append(" ".repeat(ind * lvl));
    }

    private static void write(StringBuilder b, Object v, int ind, int lvl, boolean sort) {
        if (v == null) b.append("null");
        else if (v instanceof String t) quote(b, t);
        else if (v instanceof Boolean) b.append(v);
        else if (v instanceof Double || v instanceof Float) {
            double x = ((Number) v).doubleValue();
            b.append(Double.isNaN(x) || Double.isInfinite(x) ? "null" : Py.repr(x));
        } else if (v instanceof Number) b.append(v);
        else if (v instanceof Map<?, ?> m) {
            if (m.isEmpty()) {
                b.append("{}");
                return;
            }
            b.append('{');
            boolean first = true;
            var keys = new ArrayList<Object>(m.keySet());
            if (sort) keys.sort((x, y) -> String.valueOf(x).compareTo(String.valueOf(y)));
            for (Object k : keys) {
                if (!first) b.append(ind > 0 ? "," : ", ");
                first = false;
                nl(b, ind, lvl + 1);
                quote(b, String.valueOf(k));
                b.append(": ");
                write(b, m.get(k), ind, lvl + 1, sort);
            }
            nl(b, ind, lvl);
            b.append('}');
        } else if (v instanceof Iterable<?> l) {
            var it = l.iterator();
            if (!it.hasNext()) {
                b.append("[]");
                return;
            }
            b.append('[');
            boolean first = true;
            while (it.hasNext()) {
                if (!first) b.append(ind > 0 ? "," : ", ");
                first = false;
                nl(b, ind, lvl + 1);
                write(b, it.next(), ind, lvl + 1, sort);
            }
            nl(b, ind, lvl);
            b.append(']');
        } else quote(b, v.toString());
    }

    private static void quote(StringBuilder b, String t) {
        b.append('"');
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        b.append('"');
    }
}
