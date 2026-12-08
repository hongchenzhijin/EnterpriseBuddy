package com.enterprisebuddy.arrays;

import java.util.Arrays;
import java.util.Comparator;
import java.util.Iterator;
import java.util.Objects;
import java.util.function.Predicate;

/** Items in order: a plain array and a counter of how many places are used. A full array is replaced by one twice as long. */
public class Seq<T> extends Group<T> {
    private Object[] items = new Object[8];
    private int count;

    public Seq() {}

    public Seq(Iterable<? extends T> from) {
        for (T t : from) add(t);
    }

    @SafeVarargs
    public static <T> Seq<T> of(T... items) {
        return wrap(items);
    }

    /** A list with a copy of these items. */
    static <T> Seq<T> wrap(Object[] items) {
        Seq<T> s = new Seq<>();
        s.items = Arrays.copyOf(items, Math.max(8, items.length), Object[].class);
        s.count = items.length;
        return s;
    }

    @Override
    public int size() {
        return count;
    }

    @SuppressWarnings("unchecked")
    public T get(int i) {
        if (i < 0 || i >= count) throw new IndexOutOfBoundsException("item " + i + " of " + count);
        return (T) items[i];
    }

    public T set(int i, T item) {
        T old = get(i);
        items[i] = item;
        return old;
    }

    @Override
    public boolean add(T item) {
        if (count == items.length) items = Arrays.copyOf(items, count * 2);
        items[count++] = item;
        return true;
    }

    /** Puts the item at place i; the items after it move up by one. */
    public void add(int i, T item) {
        if (i < 0 || i > count) throw new IndexOutOfBoundsException("item " + i + " of " + count);
        add(item);
        for (int j = count - 1; j > i; j--) items[j] = items[j - 1];
        items[i] = item;
    }

    /** Takes out the item at place i; the items after it move down by one. */
    public T remove(int i) {
        T old = get(i);
        for (int j = i; j < count - 1; j++) items[j] = items[j + 1];
        items[--count] = null;
        return old;
    }

    @Override
    public boolean remove(Object item) {
        int i = indexOf(item);
        if (i >= 0) remove(i);
        return i >= 0;
    }

    public boolean removeIf(Predicate<? super T> gone) {
        Object[] kept = new Object[items.length];
        int n = 0;
        for (int i = 0; i < count; i++) if (!gone.test(get(i))) kept[n++] = items[i];
        if (n == count) return false;
        items = kept;
        count = n;
        return true;
    }

    @Override
    public void clear() {
        items = new Object[8];
        count = 0;
    }

    public int indexOf(Object item) {
        for (int i = 0; i < count; i++) if (Objects.equals(item, items[i])) return i;
        return -1;
    }

    @Override
    public boolean contains(Object item) {
        return indexOf(item) >= 0;
    }

    /** A new list of the items from place a up to, but not including, place b. */
    public Seq<T> subList(int a, int b) {
        if (a < 0 || a > b || b > count) throw new IndexOutOfBoundsException(a + " to " + b + " of " + count);
        return wrap(Arrays.copyOfRange(items, a, b));
    }

    /** Sorts in place; null is the natural order. Equal items keep their order. */
    @SuppressWarnings("unchecked")
    public void sort(Comparator<? super T> by) {
        Arrays.sort((T[]) items, 0, count, by);
    }

    public void reverse() {
        for (int a = 0, b = count - 1; a < b; a++, b--) {
            Object t = items[a];
            items[a] = items[b];
            items[b] = t;
        }
    }

    @Override
    public Object[] toArray() {
        return Arrays.copyOf(items, count);
    }

    @Override
    public Iterator<T> iterator() {
        return new Iterator<>() {
            private int next;

            @Override
            public boolean hasNext() {
                return next < count;
            }

            @Override
            public T next() {
                return get(next++);
            }
        };
    }

    @Override
    public boolean equals(Object o) {
        return this == o || o instanceof Seq<?> s && Arrays.equals(toArray(), s.toArray());
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(toArray());
    }
}
