package com.enterprisebuddy.arrays;

/** A {@link Bag} that several threads may use at once. */
public final class SafeBag<T> extends Bag<T> {
    public SafeBag() {
        super(new SafeDict<T, Boolean>());
    }
}
