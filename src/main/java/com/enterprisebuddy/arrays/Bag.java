package com.enterprisebuddy.arrays;

import java.util.Iterator;

/** Items without repeats, in the order they were added. They are the keys of a {@link Dict}. */
public class Bag<T> extends Group<T> {
    private final Dict<T, Boolean> items;

    public Bag() {
        this(new Dict<T, Boolean>());
    }

    /** For subclasses that keep their items in another kind of Dict. */
    protected Bag(Dict<T, Boolean> empty) {
        items = empty;
    }

    public Bag(Iterable<? extends T> from) {
        this();
        for (T t : from) add(t);
    }

    @SafeVarargs
    public static <T> Bag<T> of(T... items) {
        return new Bag<>(Seq.of(items));
    }

    @Override
    public int size() {
        return items.size();
    }

    @Override
    public boolean add(T item) {
        return items.putIfAbsent(item, true) == null;
    }

    @Override
    public boolean remove(Object item) {
        return items.remove(item) != null;
    }

    @Override
    public boolean contains(Object item) {
        return items.containsKey(item);
    }

    @Override
    public void clear() {
        items.clear();
    }

    @Override
    public Object[] toArray() {
        return items.keySet().toArray();
    }

    @Override
    public Iterator<T> iterator() {
        return items.keySet().iterator();
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof Bag<?> b && items.equals(b.items);
    }

    @Override
    public int hashCode() {
        return items.hashCode();
    }
}
