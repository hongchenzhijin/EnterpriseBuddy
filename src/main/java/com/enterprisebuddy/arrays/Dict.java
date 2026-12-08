package com.enterprisebuddy.arrays;

import java.util.Arrays;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * Looks up a value by its key: two plain arrays, where keys[i] belongs to values[i], and one counter. Keys stay in the order they
 * were added. From nine keys on, a third array of numbers (places) says where a key is, so a big Dict does not search every key.
 */
public class Dict<K, V> {
    private static final int SMALL = 8;
    private Object[] keys = new Object[SMALL];
    private Object[] values = new Object[SMALL];
    private int count;
    /** At a spot chosen by the key's hash code: 1 + its position in keys; 0 is a free spot. Null while the Dict is small. */
    private int[] places;

    public Dict() {}

    public Dict(Dict<? extends K, ? extends V> other) {
        putAll(other);
    }

    public static <K, V> Dict<K, V> map() {
        return new Dict<>();
    }

    public static <K, V> Dict<K, V> map(K k, V v) {
        return ofEntries(Pair.of(k, v));
    }

    public static <K, V> Dict<K, V> map(K k1, V v1, K k2, V v2) {
        return ofEntries(Pair.of(k1, v1), Pair.of(k2, v2));
    }

    public static <K, V> Dict<K, V> map(K k1, V v1, K k2, V v2, K k3, V v3) {
        return ofEntries(Pair.of(k1, v1), Pair.of(k2, v2), Pair.of(k3, v3));
    }

    public static <K, V> Dict<K, V> map(K k1, V v1, K k2, V v2, K k3, V v3, K k4, V v4) {
        return ofEntries(Pair.of(k1, v1), Pair.of(k2, v2), Pair.of(k3, v3), Pair.of(k4, v4));
    }

    public static <K, V> Dict<K, V> map(K k1, V v1, K k2, V v2, K k3, V v3, K k4, V v4, K k5, V v5) {
        return ofEntries(Pair.of(k1, v1), Pair.of(k2, v2), Pair.of(k3, v3), Pair.of(k4, v4), Pair.of(k5, v5));
    }

    @SafeVarargs
    public static <K, V> Dict<K, V> ofEntries(Pair<? extends K, ? extends V>... pairs) {
        Dict<K, V> d = new Dict<>();
        for (Pair<? extends K, ? extends V> p : pairs) d.put(p.getKey(), p.getValue());
        return d;
    }

    // ------------------------------------------------------------ finding a key
    private int spot(Object key) {
        int h = Objects.hashCode(key);
        return (h ^ h >>> 16) & places.length - 1;
    }

    /** The position of a key; -1 when it is missing. */
    protected int find(Object key) {
        if (places == null) {
            for (int i = 0; i < count; i++) if (Objects.equals(key, keys[i])) return i;
            return -1;
        }
        for (int s = spot(key); places[s] != 0; s = s + 1 & places.length - 1) if (Objects.equals(key, keys[places[s] - 1])) return places[s] - 1;
        return -1;
    }

    /** Where a new key goes: at the end. */
    protected int placeFor(K key) {
        return count;
    }

    private void note(int i) {
        int s = spot(keys[i]);
        while (places[s] != 0) s = s + 1 & places.length - 1;
        places[s] = i + 1;
    }

    private void noteAll() {
        places = count > SMALL ? new int[keys.length * 2] : null;  // keys.length is 8, 16, 32 ...
        for (int i = 0; places != null && i < count; i++) note(i);
    }

    @SuppressWarnings("unchecked")
    protected final K keyAt(int i) {
        return (K) keys[i];
    }

    @SuppressWarnings("unchecked")
    private V valueAt(int i) {
        return i < 0 ? null : (V) values[i];
    }

    // ------------------------------------------------------------ reading
    public int size() {
        return count;
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public V get(Object key) {
        return valueAt(find(key));
    }

    public boolean containsKey(Object key) {
        return find(key) >= 0;
    }

    public V getOrDefault(Object key, V def) {
        int i = find(key);
        return i < 0 ? def : valueAt(i);
    }

    /** A copy of the keys, so the Dict may be changed while looping over them. */
    public Seq<K> keySet() {
        return Seq.wrap(Arrays.copyOf(keys, count));
    }

    /** A copy of the values. */
    public Seq<V> values() {
        return Seq.wrap(Arrays.copyOf(values, count));
    }

    public Seq<Pair<K, V>> entrySet() {
        Seq<Pair<K, V>> out = new Seq<>();
        for (int i = 0; i < count; i++) out.add(new Pair<>(keyAt(i), valueAt(i)));
        return out;
    }

    public void forEach(BiConsumer<? super K, ? super V> work) {
        for (Pair<K, V> p : entrySet()) work.accept(p.getKey(), p.getValue());
    }

    // ------------------------------------------------------------ changing
    /** Sets the value of a key and returns the one it had before. */
    public V put(K key, V value) {
        int i = find(key);
        if (i >= 0) {
            V old = valueAt(i);
            values[i] = value;
            return old;
        }
        int at = placeFor(key);
        boolean full = count == keys.length;
        if (full) {
            keys = Arrays.copyOf(keys, count * 2);
            values = Arrays.copyOf(values, count * 2);
        }
        for (int j = count; j > at; j--) {
            keys[j] = keys[j - 1];
            values[j] = values[j - 1];
        }
        keys[at] = key;
        values[at] = value;
        count++;
        if (places != null && !full && at == count - 1) note(at);
        else noteAll();
        return null;
    }

    public V remove(Object key) {
        int i = find(key);
        if (i < 0) return null;
        V old = valueAt(i);
        count--;
        for (int j = i; j < count; j++) {
            keys[j] = keys[j + 1];
            values[j] = values[j + 1];
        }
        keys[count] = values[count] = null;
        noteAll();
        return old;
    }

    public void clear() {
        keys = new Object[SMALL];
        values = new Object[SMALL];
        places = null;
        count = 0;
    }

    public void putAll(Dict<? extends K, ? extends V> other) {
        other.forEach(this::put);
    }

    public V putIfAbsent(K key, V value) {
        V old = get(key);
        if (old == null) put(key, value);
        return old;
    }

    /** The value of a key; made and kept when there is none. */
    public V computeIfAbsent(K key, Function<? super K, ? extends V> make) {
        V old = get(key);
        if (old != null) return old;
        V made = make.apply(key);
        if (made != null) put(key, made);
        return made;
    }

    /** Sets the value, or joins it with the one already there. */
    public V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> join) {
        V old = get(key), now = old == null ? value : join.apply(old, value);
        if (now == null) remove(key);
        else put(key, now);
        return now;
    }

    // ------------------------------------------------------------ comparing and showing
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Dict<?, ?> d) || d.size() != size()) return false;
        for (Pair<K, V> p : entrySet()) if (!d.containsKey(p.getKey()) || !Objects.equals(p.getValue(), d.get(p.getKey()))) return false;
        return true;
    }

    @Override
    public int hashCode() {
        int h = 0;
        for (Pair<K, V> p : entrySet()) h += Objects.hashCode(p.getKey()) ^ Objects.hashCode(p.getValue());
        return h;
    }

    @Override
    public String toString() {
        return "{" + entrySet().stream().map(p -> p.getKey() + "=" + p.getValue()).join(", ") + "}";
    }
}
