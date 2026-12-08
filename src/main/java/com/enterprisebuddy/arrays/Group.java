package com.enterprisebuddy.arrays;

import java.util.Iterator;
import java.util.function.Consumer;

/**
 * The parent of everything here that holds a number of items: {@link Seq} keeps them in order, {@link Bag} keeps each one once.
 * The items are stored in plain arrays with a counter; no Java Collections class is used.
 */
public abstract class Group<T> implements Iterable<T> {
    public abstract int size();

    /** Adds an item; false when the group did not change. */
    public abstract boolean add(T item);

    /** Removes the first item equal to this one. */
    public abstract boolean remove(Object item);

    public abstract boolean contains(Object item);

    /** The items in a new array of exactly the right length. */
    public abstract Object[] toArray();

    public abstract void clear();

    public boolean isEmpty() {
        return size() == 0;
    }

    public boolean addAll(Iterable<? extends T> more) {
        boolean changed = false;
        for (T t : more == this ? copy() : more) changed |= add(t);
        return changed;
    }

    /** A separate list of the same items. */
    public Seq<T> copy() {
        return Seq.wrap(toArray());
    }

    public Flow<T> stream() {
        return new Flow<>(iterator());
    }

    @Override
    public void forEach(Consumer<? super T> work) {
        for (T t : this) work.accept(t);
    }

    /** Walks over an array. */
    static <T> Iterator<T> walk(Object[] items) {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                return next < items.length;
            }

            @Override
            @SuppressWarnings("unchecked")
            public T next() {
                return (T) items[next++];
            }
        };
    }

    @Override
    public String toString() {
        return "[" + stream().join(", ") + "]";
    }
}
