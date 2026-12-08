package com.enterprisebuddy.arrays;

/** A {@link Bag} that keeps its items from small to large. */
public final class SortedBag<T extends Comparable<? super T>> extends Bag<T> {
    public SortedBag() {
        super(new SortedDict<T, Boolean>());
    }

    public SortedBag(Iterable<? extends T> from) {
        this();
        for (T t : from) add(t);
    }
}
