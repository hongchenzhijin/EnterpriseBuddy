package com.enterprisebuddy.arrays;

import java.util.Comparator;
import java.util.Iterator;
import java.util.function.Predicate;

/** A {@link Seq} that several threads may use at once. A loop over it sees the items there were when the loop began. */
public final class SafeSeq<T> extends Seq<T> {
    public SafeSeq() {}

    public SafeSeq(Iterable<? extends T> from) {
        super(from);
    }

    @Override
    public synchronized int size() {
        return super.size();
    }

    @Override
    public synchronized T get(int i) {
        return super.get(i);
    }

    @Override
    public synchronized T set(int i, T item) {
        return super.set(i, item);
    }

    @Override
    public synchronized boolean add(T item) {
        return super.add(item);
    }

    @Override
    public synchronized void add(int i, T item) {
        super.add(i, item);
    }

    @Override
    public synchronized T remove(int i) {
        return super.remove(i);
    }

    @Override
    public synchronized boolean remove(Object item) {
        return super.remove(item);
    }

    @Override
    public synchronized boolean removeIf(Predicate<? super T> gone) {
        return super.removeIf(gone);
    }

    @Override
    public synchronized int indexOf(Object item) {
        return super.indexOf(item);
    }

    @Override
    public synchronized Seq<T> subList(int a, int b) {
        return super.subList(a, b);
    }

    @Override
    public synchronized void clear() {
        super.clear();
    }

    @Override
    public synchronized void sort(Comparator<? super T> by) {
        super.sort(by);
    }

    @Override
    public synchronized void reverse() {
        super.reverse();
    }

    @Override
    public synchronized Object[] toArray() {
        return super.toArray();
    }

    @Override
    public Iterator<T> iterator() {
        return walk(toArray());
    }
}
