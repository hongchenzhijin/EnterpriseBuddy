package com.enterprisebuddy.arrays;

import java.util.Comparator;
import java.util.DoubleSummaryStatistics;
import java.util.Iterator;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.BinaryOperator;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;

/**
 * Takes items one at a time through steps such as filter and map. Nothing is fetched before the last step asks for it, so
 * findFirst and limit stop early. A Flow can be used once.
 */
public final class Flow<T> {
    private final Iterator<T> in;

    Flow(Iterator<T> in) {
        this.in = in;
    }

    @SafeVarargs
    public static <T> Flow<T> of(T... items) {
        return new Flow<>(Group.walk(items));
    }

    /** The lines of a text. */
    public static Flow<String> lines(String text) {
        return text.isEmpty() ? of() : of(text.replaceFirst("\\R\\z", "").split("\\R", -1));
    }

    /** An iterator that works out its next item when somebody asks for it. */
    private abstract static class Step<T> implements Iterator<T> {
        private T next;
        private boolean ready, over;

        /** Calls give() with the next item, or does nothing when there is none. */
        abstract void fetch();

        void give(T item) {
            next = item;
            ready = true;
        }

        @Override
        public boolean hasNext() {
            if (!ready && !over) {
                fetch();
                over = !ready;
            }
            return ready;
        }

        @Override
        public T next() {
            if (!hasNext()) throw new IllegalStateException("no more items");
            ready = false;
            return next;
        }
    }

    // ------------------------------------------------------------ steps
    public Flow<T> filter(Predicate<? super T> keep) {
        return new Flow<>(new Step<T>() {
            @Override
            void fetch() {
                while (in.hasNext()) {
                    T t = in.next();
                    if (!keep.test(t)) continue;
                    give(t);
                    return;
                }
            }
        });
    }

    public <R> Flow<R> map(Function<? super T, ? extends R> f) {
        return new Flow<>(new Step<R>() {
            @Override
            void fetch() {
                if (in.hasNext()) give(f.apply(in.next()));
            }
        });
    }

    public <R> Flow<R> flatMap(Function<? super T, Flow<R>> f) {
        return new Flow<>(new Step<R>() {
            private Iterator<R> part;

            @Override
            void fetch() {
                while (part == null || !part.hasNext()) {
                    if (!in.hasNext()) return;
                    part = f.apply(in.next()).in;
                }
                give(part.next());
            }
        });
    }

    public Flow<T> limit(long n) {
        return new Flow<>(new Step<T>() {
            private long left = n;

            @Override
            void fetch() {
                if (left-- > 0 && in.hasNext()) give(in.next());
            }
        });
    }

    public Flow<T> skip(long n) {
        return new Flow<>(new Step<T>() {
            private long left = n;

            @Override
            void fetch() {
                for (; left > 0 && in.hasNext(); left--) in.next();
                if (in.hasNext()) give(in.next());
            }
        });
    }

    /** Null is the natural order. */
    public Flow<T> sorted(Comparator<? super T> by) {
        return new Flow<>(new Step<T>() {
            private Iterator<T> all;

            @Override
            void fetch() {
                if (all == null) {
                    Seq<T> s = toList();
                    s.sort(by);
                    all = s.iterator();
                }
                if (all.hasNext()) give(all.next());
            }
        });
    }

    public Flow<T> sorted() {
        return sorted(null);
    }

    public Flow<T> distinct() {
        Bag<T> seen = new Bag<>();
        return filter(seen::add);
    }

    // ------------------------------------------------------------ last steps
    public void forEach(Consumer<? super T> work) {
        while (in.hasNext()) work.accept(in.next());
    }

    public Seq<T> toList() {
        Seq<T> out = new Seq<>();
        forEach(out::add);
        return out;
    }

    public Bag<T> toBag() {
        Bag<T> out = new Bag<>();
        forEach(out::add);
        return out;
    }

    /** The items in lists: one list for each answer of by. */
    public <K> Dict<K, Seq<T>> groupBy(Function<? super T, ? extends K> by) {
        Dict<K, Seq<T>> out = new Dict<>();
        forEach(t -> out.computeIfAbsent(by.apply(t), k -> new Seq<>()).add(t));
        return out;
    }

    public String join(String between) {
        StringBuilder b = new StringBuilder();
        for (boolean first = true; in.hasNext(); first = false) b.append(first ? "" : between).append(in.next());
        return b.toString();
    }

    public long count() {
        long n = 0;
        for (; in.hasNext(); n++) in.next();
        return n;
    }

    public Optional<T> findFirst() {
        return in.hasNext() ? Optional.of(in.next()) : Optional.empty();
    }

    public boolean anyMatch(Predicate<? super T> p) {
        while (in.hasNext()) if (p.test(in.next())) return true;
        return false;
    }

    public boolean allMatch(Predicate<? super T> p) {
        return !anyMatch(t -> !p.test(t));
    }

    public boolean noneMatch(Predicate<? super T> p) {
        return !anyMatch(p);
    }

    public T reduce(T start, BinaryOperator<T> join) {
        T all = start;
        while (in.hasNext()) all = join.apply(all, in.next());
        return all;
    }

    /** Of equal items, the last one. */
    public Optional<T> max(Comparator<? super T> by) {
        return in.hasNext() ? Optional.of(reduce(in.next(), (a, b) -> by.compare(a, b) > 0 ? a : b)) : Optional.empty();
    }

    /** Of equal items, the first one. */
    public Optional<T> min(Comparator<? super T> by) {
        return in.hasNext() ? Optional.of(reduce(in.next(), (a, b) -> by.compare(a, b) <= 0 ? a : b)) : Optional.empty();
    }

    // ------------------------------------------------------------ numbers
    public Numbers mapToDouble(ToDoubleFunction<? super T> f) {
        DoubleSummaryStatistics s = new DoubleSummaryStatistics();
        forEach(t -> s.accept(f.applyAsDouble(t)));
        return new Numbers(s);
    }

    public int sumInt(ToIntFunction<? super T> f) {
        int n = 0;
        while (in.hasNext()) n += f.applyAsInt(in.next());
        return n;
    }

    public long sumLong(ToLongFunction<? super T> f) {
        long n = 0;
        while (in.hasNext()) n += f.applyAsLong(in.next());
        return n;
    }

    /** The sum, average, smallest and largest of some numbers. */
    public record Numbers(DoubleSummaryStatistics s) {
        private OptionalDouble some(double v) {
            return s.getCount() == 0 ? OptionalDouble.empty() : OptionalDouble.of(v);
        }

        public double sum() {
            return s.getSum();
        }

        public OptionalDouble average() {
            return some(s.getAverage());
        }

        public OptionalDouble max() {
            return some(s.getMax());
        }

        public OptionalDouble min() {
            return some(s.getMin());
        }
    }
}
