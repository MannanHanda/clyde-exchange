package com.clydeexchange.server.mothership;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * What each crew member (a kind of bot, the simulator, the saver) has been doing, in the shape the
 * Mothership Protocol reports: totals, the last result, the last few reports, and a 24-hour tally.
 *
 * The bots act four times a second, so they aren't recorded one act at a time: CrewReporter adds up
 * each minute and records it here as one entry.
 */
@Component
public class CrewLedger {

    public record Report(long timestamp, boolean ok, String result) {}

    public static final class Member {
        long runs;
        long errors;
        long lastRun;
        long lastOk;
        String lastResult = "";
        String lastError = "";
        boolean lastFailed;
        final Deque<Report> recent = new ArrayDeque<>();
        final TreeMap<Long, long[]> hours = new TreeMap<>();   // hour (epoch ms / 3600000) -> {runs, errors}
    }

    private final Map<String, Member> members = new LinkedHashMap<>();

    /** One reporting period for a crew member: how many times it acted, how many failed, and a one-line summary. */
    public synchronized void record(String id, long runs, long errors, boolean ok, String result, long now) {
        Member m = members.computeIfAbsent(id, k -> new Member());
        m.runs += runs;
        m.errors += errors;
        m.lastRun = now;
        if (ok) m.lastOk = now;
        m.lastFailed = !ok;
        m.lastResult = result;
        if (!ok) m.lastError = result;
        m.recent.addFirst(new Report(now, ok, result));
        while (m.recent.size() > 12) m.recent.removeLast();
        long hour = now / 3_600_000L;
        long[] slot = m.hours.computeIfAbsent(hour, k -> new long[2]);
        slot[0] += runs;
        slot[1] += errors;
        m.hours.headMap(hour - 24).clear();
    }

    /** Member's state as protocol fields; idle if it has never reported. */
    public synchronized Map<String, Object> view(String id, long now) {
        Member m = members.get(id);
        Map<String, Object> out = new LinkedHashMap<>();
        long hourNow = now / 3_600_000L;
        List<List<Long>> hours = new ArrayList<>();
        for (long h = hourNow - 23; h <= hourNow; h++) {
            long[] slot = m == null ? null : m.hours.get(h);
            hours.add(slot == null ? List.of(0L, 0L) : List.of(slot[0], slot[1]));
        }
        out.put("hours", hours);
        if (m == null) {
            out.put("state", "idle");
            out.put("runs", 0L);
            out.put("errors", 0L);
            out.put("recent", List.of());
            return out;
        }
        out.put("state", m.lastFailed ? "error" : "ok");
        out.put("last_run", iso(m.lastRun));
        out.put("last_ok", m.lastOk == 0 ? null : iso(m.lastOk));
        out.put("last_result", m.lastResult);
        out.put("last_error", m.lastFailed ? m.lastError : "");
        out.put("runs", m.runs);
        out.put("errors", m.errors);
        out.put("recent", m.recent.stream().map(r -> {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("ts", iso(r.timestamp()));
            x.put("ok", r.ok());
            x.put("result", r.result());
            return x;
        }).toList());
        return out;
    }

    static String iso(long millis) {
        return Instant.ofEpochMilli(millis).toString();
    }
}
