package com.enterprisebuddy.arrays;

/** A key and its value. */
public record Pair<K, V>(K getKey, V getValue) {
    public static <K, V> Pair<K, V> of(K key, V value) {
        return new Pair<>(key, value);
    }
}
