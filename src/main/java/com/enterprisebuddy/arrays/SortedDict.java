package com.enterprisebuddy.arrays;

/** A {@link Dict} that keeps its keys from small to large, so it can find one by halving the search each time. */
public final class SortedDict<K extends Comparable<? super K>, V> extends Dict<K, V> {
    /** The position of the key, or of the first larger one. */
    private int search(K key) {
        int a = 0, b = size();
        while (a < b) {
            int mid = (a + b) / 2;
            if (keyAt(mid).compareTo(key) < 0) a = mid + 1;
            else b = mid;
        }
        return a;
    }

    @Override
    @SuppressWarnings("unchecked")
    protected int find(Object key) {
        int i = search((K) key);
        return i < size() && keyAt(i).compareTo((K) key) == 0 ? i : -1;
    }

    @Override
    protected int placeFor(K key) {
        return search(key);
    }
}
