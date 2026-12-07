package com.enterprisebuddy.agent;

import com.enterprisebuddy.util.D;
import com.enterprisebuddy.util.Json;
import com.enterprisebuddy.util.Py;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * One owner request from question to result. The map holds what the page sees and what is saved; the fields exist only while
 * it runs. Change nested plan data inside synchronized (run), so json() never sees half a change.
 */
public final class Run extends D {
    volatile Ilmu.Job job;
    volatile boolean stopped;
    boolean hasSlot;
    boolean autoRun;
    /** Everything the agent was shown, for the number check. */
    final StringBuilder seen = new StringBuilder();
    /** Web pages it really read: the plan's sources. */
    final Set<String> pages = new LinkedHashSet<>();

    public Run() {
        put("events", new CopyOnWriteArrayList<>());
        put("steps", new CopyOnWriteArrayList<>());
    }

    /** A run loaded from disk. */
    Run(D saved) {
        super(saved);
        put("events", new CopyOnWriteArrayList<>(saved.l("events")));
        put("steps", new CopyOnWriteArrayList<>(saved.l("steps")));
    }

    @Override
    public synchronized Object put(String k, Object v) {
        return super.put(k, v);
    }

    @Override
    public synchronized Object get(Object k) {
        return super.get(k);
    }

    @Override
    public synchronized boolean containsKey(Object k) {
        return super.containsKey(k);
    }

    @Override
    public synchronized Object remove(Object k) {
        return super.remove(k);
    }

    @Override
    public boolean equals(Object o) {
        return this == o;
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(this);
    }

    public synchronized String json() {
        return Json.dumps(this);
    }

    synchronized String pretty() {
        return Json.pretty(this);
    }

    public String id() {
        return s("run_id");
    }

    public String state() {
        return s("state");
    }

    public String bid() {
        return s("business_id", "campus-crumb");
    }

    public D plan() {
        return d("plan");
    }

    public List<D> events() {
        return ds("events");
    }

    public boolean live() {
        return state().equals("planning") || state().equals("executing");
    }

    synchronized void push(String kind, String text, Object... extra) {
        events().add(D.of("seq", events().size(), "t", Py.iso(), "kind", kind, "text", text).set(extra));
    }
}
