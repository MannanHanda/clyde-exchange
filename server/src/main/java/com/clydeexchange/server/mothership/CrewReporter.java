package com.clydeexchange.server.mothership;

import com.clydeexchange.server.service.ExchangeService;
import com.clydeexchange.server.sim.Simulator;
import com.clydeexchange.server.sim.SimulatorRunner;
import com.clydeexchange.server.store.StateSaver;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;

/**
 * Once a minute, adds up what the simulator, each kind of bot and the saver did, and records it in the
 * CrewLedger. Works with the simulator switched off too (the API tests do that): then only the saver reports.
 */
@Component
public class CrewReporter {

    private final CrewLedger ledger;
    private final ObjectProvider<SimulatorRunner> runner;
    private final ObjectProvider<StateSaver> saver;
    private final ExchangeService exchange;

    public CrewReporter(CrewLedger ledger, ObjectProvider<SimulatorRunner> runner, ObjectProvider<StateSaver> saver,
                        ExchangeService exchange) {
        this.ledger = ledger;
        this.runner = runner;
        this.saver = saver;
        this.exchange = exchange;
    }

    @Scheduled(initialDelay = 20_000, fixedRate = 60_000)
    public void report() {
        report(System.currentTimeMillis());
    }

    public void report(long now) {
        SimulatorRunner sim = runner.getIfAvailable();
        if (sim != null) {
            long[] t = sim.drainTicks();
            if (!sim.isPaused()) {
                ledger.record("simulator", t[0], t[1], t[1] == 0,
                        t[1] == 0 ? String.format(Locale.UK, "%,d ticks, %d stocks moving", t[0], exchange.symbols().size())
                                  : t[1] + " ticks failed (see the server log)", now);
            }
            Map<String, long[]> tally = sim.simulator().drainTally();
            tally.forEach((persona, c) -> {
                if (sim.isPaused() || sim.simulator().isPaused(persona)) return;
                long acted = c[0];
                long rejected = c[1];
                // Rejections are normal (a halt, not enough cash): only call it a failure if most were refused
                boolean ok = acted == 0 || rejected * 2 < acted;
                ledger.record(persona, acted, ok ? 0 : rejected, ok,
                        String.format(Locale.UK, "%,d moves, %,d turned away", acted, rejected), now);
            });
        }
        StateSaver s = saver.getIfAvailable();
        if (s != null) {
            long[] c = s.drainCounts();
            boolean ok = !s.isFailing();
            ledger.record("saver", c[0] + c[1], c[1], ok,
                    ok ? String.format(Locale.UK, "Saved %,d times", c[0]) : "Database unreachable: changes are waiting in memory", now);
        }
    }

    static String personaName(String persona) {
        return switch (persona) {
            case "maker" -> "Market maker";
            case "noise" -> "Noise traders";
            case "value" -> "Value trader";
            case "momentum" -> "Momentum trader";
            case "investor" -> "Investor";
            default -> persona;
        };
    }

    static String personaRole(String persona) {
        return switch (persona) {
            case "maker" -> "Always quotes both sides, so there is a price to trade at (" + Simulator.PERSONAS.get(persona) + ")";
            case "noise" -> "Three traders sending small random orders";
            case "value" -> "Knows roughly what each stock is worth and trades towards it";
            case "momentum" -> "Buys what's rising, sells what's falling";
            case "investor" -> "Now and then works a large order in small slices";
            default -> "";
        };
    }
}
