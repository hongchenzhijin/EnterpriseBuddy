package com.enterprisebuddy.util;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An ordered JSON object with forgiving typed getters. Whole numbers are always Long, decimals always Double. */
public class D extends LinkedHashMap<String, Object> {
    public D() {}

    public D(Map<String, ?> other) {
        if (other != null) other.forEach(this::put);
    }

    /** D.of("a", 1, "b", "x") */
    public static D of(Object... kv) {
        return new D().set(kv);
    }

    @Override
    public Object put(String k, Object v) {
        return super.put(k, norm(v));
    }

    static Object norm(Object v) {
        if (v instanceof Integer || v instanceof Short || v instanceof Byte) return ((Number) v).longValue();
        if (v instanceof Float f) return f.doubleValue();
        return v;
    }

    /** A copy with more keys set. */
    public D with(Object... kv) {
        return new D(this).set(kv);
    }

    public D set(Object... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) put(String.valueOf(kv[i]), kv[i + 1]);
        return this;
    }

    public Object get(String k, Object def) {
        return containsKey(k) ? get(k) : def;
    }

    /** True when the value is "truthy": not null, false, 0, "" or empty. */
    public boolean b(String k) {
        return Py.truthy(get(k));
    }

    /** The value as text; "" when missing or null. */
    public String s(String k) {
        Object v = get(k);
        return v == null ? "" : Py.str(v);
    }

    /** The value as text, or def when it is missing, null or empty. */
    public String s(String k, String def) {
        return b(k) ? s(k) : def;
    }

    public double f(String k) {
        return Py.num(get(k), 0);
    }

    public double f(String k, double def) {
        return Py.num(get(k), def);
    }

    public int i(String k) {
        return (int) Py.num(get(k), 0);
    }

    public int i(String k, int def) {
        return (int) Py.num(get(k), def);
    }

    public long lng(String k) {
        return (long) Py.num(get(k), 0);
    }

    /** The nested object; an empty detached one when missing. */
    public D d(String k) {
        return get(k) instanceof D d ? d : new D();
    }

    /** The nested object, created and attached when missing. */
    public D dd(String k) {
        if (!(get(k) instanceof D)) put(k, new D());
        return (D) get(k);
    }

    @SuppressWarnings("unchecked")
    public List<Object> l(String k) {
        return get(k) instanceof List<?> l ? (List<Object>) l : new ArrayList<>();
    }

    /** The nested list, created and attached when missing. */
    @SuppressWarnings("unchecked")
    public List<Object> ll(String k) {
        if (!(get(k) instanceof List<?>)) put(k, new ArrayList<>());
        return (List<Object>) get(k);
    }

    /** The nested list viewed as objects (for lists known to hold only objects). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public List<D> ds(String k) {
        return (List) l(k);
    }

    /** Like ds(), created and attached when missing. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public List<D> dds(String k) {
        return (List) ll(k);
    }

    /** Only the objects in a nested list that may hold anything (untrusted input). */
    public List<D> onlyDicts(String k) {
        List<D> out = new ArrayList<>();
        for (Object o : l(k)) if (o instanceof D d) out.add(d);
        return out;
    }

    public List<String> strs(String k) {
        List<String> out = new ArrayList<>();
        for (Object o : l(k)) out.add(Py.str(o));
        return out;
    }
}
