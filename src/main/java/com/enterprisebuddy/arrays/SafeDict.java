package com.enterprisebuddy.arrays;

import java.util.function.BiFunction;
import java.util.function.Function;

/** A {@link Dict} that several threads may use at once. Loops work on a copy. */
public final class SafeDict<K, V> extends Dict<K, V> {
    @Override
    public synchronized int size() {
        return super.size();
    }

    @Override
    public synchronized V get(Object key) {
        return super.get(key);
    }

    @Override
    public synchronized boolean containsKey(Object key) {
        return super.containsKey(key);
    }

    @Override
    public synchronized V getOrDefault(Object key, V def) {
        return super.getOrDefault(key, def);
    }

    @Override
    public synchronized Seq<K> keySet() {
        return super.keySet();
    }

    @Override
    public synchronized Seq<V> values() {
        return super.values();
    }

    @Override
    public synchronized Seq<Pair<K, V>> entrySet() {
        return super.entrySet();
    }

    @Override
    public synchronized V put(K key, V value) {
        return super.put(key, value);
    }

    @Override
    public synchronized V remove(Object key) {
        return super.remove(key);
    }

    @Override
    public synchronized void clear() {
        super.clear();
    }

    @Override
    public synchronized V putIfAbsent(K key, V value) {
        return super.putIfAbsent(key, value);
    }

    @Override
    public synchronized V computeIfAbsent(K key, Function<? super K, ? extends V> make) {
        return super.computeIfAbsent(key, make);
    }

    @Override
    public synchronized V merge(K key, V value, BiFunction<? super V, ? super V, ? extends V> join) {
        return super.merge(key, value, join);
    }
}
