package com.clydeexchange.server.mothership;

import com.clydeexchange.server.account.AccountView;
import com.clydeexchange.server.news.NewsFeed;
import com.clydeexchange.server.service.ExchangeService;
import com.clydeexchange.server.service.MarketSummary;
import com.clydeexchange.server.sim.Simulator;
import com.clydeexchange.server.sim.SimulatorRunner;
import com.clydeexchange.server.store.StateSaver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Mothership Protocol (MSP/1, see the Pi hub's PROTOCOL.md): lets the Raspberry Pi's Mothership
 * dashboard show the market's status, list the bots and the saver as its crew, pause or restart them,
 * and stream the news wire (headlines and halts) into its Comms feed. Reading needs no login, like the rest
 * of the market data API. Orders to the crew (pause, run) need the fleet key: see FleetKey.
 */
@RestController
@RequestMapping("/api/mothership")
public class MothershipController {

    private static final String VERSION = "0.1.0";

    private final ExchangeService exchange;
    private final NewsFeed news;
    private final CrewLedger ledger;
    private final FleetKey fleetKey;
    private final ObjectProvider<SimulatorRunner> runner;
    private final ObjectProvider<StateSaver> saver;

    public MothershipController(ExchangeService exchange, NewsFeed news, CrewLedger ledger, FleetKey fleetKey,
                                ObjectProvider<SimulatorRunner> runner, ObjectProvider<StateSaver> saver) {
        this.exchange = exchange;
        this.news = news;
        this.ledger = ledger;
        this.fleetKey = fleetKey;
        this.runner = runner;
        this.saver = saver;
    }

    public record PauseRequest(boolean paused) {}

    @GetMapping
    public Map<String, Object> manifest() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("protocol", 1);
        m.put("app", Map.of("name", "Clyde Exchange", "tagline", "Stock exchange simulator with trading bots",
                "icon", "exchange", "color", "#f5b14c", "version", VERSION));
        m.put("status", status());
        m.put("crew", crew());
        m.put("links", List.of(List.of("Market", "/")));
        m.put("actions", List.of());
        m.put("capabilities", List.of("events", "crew"));
        return m;
    }

    /** The news wire, oldest first after the cursor. The first call (after=0) gets the latest 10. */
    @GetMapping("/events")
    public Map<String, Object> events(@RequestParam(defaultValue = "0") long after,
                                      @RequestParam(defaultValue = "50") int limit) {
        List<NewsFeed.Item> newer = news.latest(50).stream()          // the feed keeps the last 50 in memory
                .filter(i -> i.id() > after)
                .sorted(Comparator.comparingLong(NewsFeed.Item::id))
                .toList();
        int max = Math.max(1, Math.min(limit, 200));
        List<NewsFeed.Item> picked = after == 0
                ? newer.subList(Math.max(0, newer.size() - 10), newer.size())   // first contact: just the latest few
                : newer.subList(0, Math.min(max, newer.size()));
        List<Map<String, Object>> out = picked.stream().map(i -> {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", i.id());
            e.put("ts", CrewLedger.iso(i.timestamp()));
            e.put("level", switch (i.kind()) { case HALT -> "warn"; case GOOD -> "ok"; case BAD -> "info"; });
            e.put("source", i.kind() == NewsFeed.Kind.HALT ? "circuit breaker" : "news");
            e.put("text", (i.symbol() != null ? i.symbol() + ": " : i.sector() + ": ") + i.headline());
            e.put("link", "/");
            return e;
        }).toList();
        return Map.of("events", out, "cursor", picked.isEmpty() ? after : picked.get(picked.size() - 1).id());
    }

    @PostMapping("/crew/{id}/run")
    public Map<String, Object> run(@PathVariable String id,
                                   @RequestHeader(name = FleetKey.HEADER, required = false) String key) {
        fleetKey.check(key);
        if (id.equals("saver")) {
            StateSaver s = saver.getIfAvailable();
            if (s == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No saver running");
            s.save();
            return Map.of("ok", !s.isFailing(), "message", s.isFailing() ? "Database unreachable" : "Saved");
        }
        if (id.equals("simulator") || Simulator.PERSONAS.containsKey(id)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Bots act every 250 ms on their own: pause or resume them instead");
        }
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such crew member");
    }

    @PostMapping("/crew/{id}/pause")
    public Map<String, Object> pause(@PathVariable String id, @RequestBody PauseRequest body,
                                     @RequestHeader(name = FleetKey.HEADER, required = false) String key) {
        fleetKey.check(key);
        SimulatorRunner sim = runner.getIfAvailable();
        if (sim == null || !(id.equals("simulator") || Simulator.PERSONAS.containsKey(id))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such crew member");
        }
        if (id.equals("simulator")) sim.setPaused(body.paused());
        else sim.simulator().setPaused(id, body.paused());
        news.publish(null, "Exchange", (body.paused() ? "Paused " : "Resumed ") + crewName(id) + " from Mothership",
                NewsFeed.Kind.GOOD);
        return Map.of("ok", true, "paused", body.paused());
    }

    // ------------------------------------------------------------ status

    private Map<String, Object> status() {
        List<MarketSummary> rows = exchange.market();
        SimulatorRunner sim = runner.getIfAvailable();
        StateSaver s = saver.getIfAvailable();
        long volume = rows.stream().mapToLong(MarketSummary::volume).sum();
        List<MarketSummary> halted = rows.stream().filter(MarketSummary::halted).toList();
        MarketSummary top = rows.stream().max(Comparator.comparingDouble(r -> Math.abs(change(r)))).orElse(null);

        List<Map<String, String>> metrics = new ArrayList<>();
        metrics.add(metric("Volume", compact(volume), "", "shares today"));
        if (top != null) {
            double pct = change(top);
            metrics.add(metric("Top mover", top.symbol(), Math.abs(pct) < 0.005 ? "" : pct > 0 ? "ok" : "bad",
                    String.format(Locale.UK, "%+.2f%%", pct)));
        }
        metrics.add(metric("Halted", String.valueOf(halted.size()), halted.isEmpty() ? "" : "warn", ""));
        long active = sim == null || sim.isPaused() ? 0
                : Simulator.PERSONAS.keySet().stream().filter(p -> !sim.simulator().isPaused(p)).count();
        metrics.add(metric("Bots", active + "/" + Simulator.PERSONAS.size(), "", "trading"));

        List<Map<String, String>> alerts = new ArrayList<>();
        for (MarketSummary h : halted) {
            alerts.add(Map.of("level", "warn", "text", "Trading in " + h.symbol() + " is halted (circuit breaker)", "link", "/"));
        }
        if (s != null && s.isFailing()) {
            alerts.add(Map.of("level", "bad", "text", "Clyde can't reach its database: the market isn't being saved", "link", "/"));
        }
        if (sim != null && sim.isPaused()) {
            alerts.add(Map.of("level", "info", "text", "Clyde's market simulator is paused", "link", "/"));
        }

        String headline = sim == null ? rows.size() + " stocks listed"
                : sim.isPaused() ? "Market simulator paused"
                : top == null ? "Market open"
                : String.format(Locale.UK, "%d stocks trading · %s %+.2f%%", rows.size(), top.symbol(), change(top));
        Map<String, Object> st = new LinkedHashMap<>();
        st.put("headline", headline);
        st.put("metrics", metrics);
        st.put("alerts", alerts);
        return st;
    }

    private List<Map<String, Object>> crew() {
        long now = System.currentTimeMillis();
        SimulatorRunner sim = runner.getIfAvailable();
        List<Map<String, Object>> out = new ArrayList<>();
        if (sim != null) {
            out.add(member("simulator", "Market simulator", "Moves fair values, writes the news and wakes every bot",
                    "every 250 ms", sim.isPaused(), false, true, now));
            for (String persona : Simulator.PERSONAS.keySet()) {
                Map<String, Object> m = member(persona, CrewReporter.personaName(persona), CrewReporter.personaRole(persona),
                        "every 250 ms", sim.isPaused() || sim.simulator().isPaused(persona), false, true, now);
                equity(persona).ifPresent(e -> m.put("role", m.get("role") + " · equity " + pounds(e)));
                out.add(m);
            }
        }
        if (saver.getIfAvailable() != null) {
            out.add(member("saver", "State saver", "Saves the market to the database so a restart carries on",
                    "every second", false, true, false, now));
        }
        return out;
    }

    private Map<String, Object> member(String id, String name, String role, String schedule, boolean paused,
                                       boolean canRun, boolean canPause, long now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("role", role);
        m.put("schedule", schedule);
        m.putAll(ledger.view(id, now));
        if (paused) m.put("state", "paused");
        m.put("next_run", null);
        m.put("can_run", canRun);
        m.put("can_pause", canPause);
        return m;
    }

    private java.util.Optional<Long> equity(String persona) {
        String account = switch (persona) {
            case "value" -> "bot-value";
            case "momentum" -> "bot-momentum";
            case "investor" -> "bot-investor";
            default -> null;   // the maker and noise traders have unlimited money, so equity means nothing
        };
        return account == null ? java.util.Optional.empty() : exchange.account(account).map(AccountView::equity);
    }

    private static String crewName(String id) {
        return id.equals("simulator") ? "the market simulator" : CrewReporter.personaName(id).toLowerCase(Locale.UK);
    }

    private static double change(MarketSummary r) {
        long base = r.previousClose() > 0 ? r.previousClose() : r.open();
        return base > 0 ? (r.last() - base) * 100.0 / base : 0;
    }

    private static Map<String, String> metric(String label, String value, String tone, String sub) {
        return Map.of("label", label, "value", value, "tone", tone, "sub", sub);
    }

    static String compact(long n) {
        if (n >= 1_000_000) return String.format(Locale.UK, "%.1fM", n / 1_000_000.0);
        if (n >= 10_000) return String.format(Locale.UK, "%.0fk", n / 1_000.0);
        return String.format(Locale.UK, "%,d", n);
    }

    private static String pounds(long ticks) {
        return String.format(Locale.UK, "£%,d", ticks / 100);
    }
}
