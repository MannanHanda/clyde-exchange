package com.clydeexchange.server.sim;

import com.clydeexchange.server.service.ExchangeService;
import com.clydeexchange.server.service.Instrument;
import com.clydeexchange.server.service.MarketSummary;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;

/**
 * The simulated market: one PriceModel for all the stocks, and a cast of bots trading each one.
 * Call tick() and everything moves forward one step. Plain Java: Spring only supplies the clock
 * (see SimulatorRunner), so a test can run hours of market in a few seconds.
 *
 * Who is trading, in every symbol:
 *
 *   bot-maker        the market maker. Unlimited money, because it must always be able to quote.
 *   bot-noise-1..3   random small orders. Unlimited too, as there is no skill to limit.
 *   bot-value        knows roughly what the stock is worth and trades towards it.
 *   bot-momentum     buys what has been going up, sells what has been going down.
 *   bot-investor     now and then works a large order in small slices.
 *
 * The last three have real accounts, with a fixed pot of cash and shares shared across all symbols,
 * and go through the same risk checks as a human trader. You can look them up at /api/accounts/bot-value etc.
 *
 * Each kind of bot is a "persona" (maker, noise, value, momentum, investor) that can be paused on its own,
 * and the simulator counts how often each one acted and was turned away, for the Mothership crew deck.
 */
public class Simulator {

    /** The kinds of bot, in the order the crew deck lists them. */
    public static final Map<String, String> PERSONAS = personas();

    private static Map<String, String> personas() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("maker", MAKER);
        m.put("noise", "bot-noise-1..3");
        m.put("value", VALUE);
        m.put("momentum", MOMENTUM);
        m.put("investor", INVESTOR);
        return m;
    }

    private record Member(String persona, Bot bot) {}

    static final String MAKER = "bot-maker";
    static final List<String> NOISE = List.of("bot-noise-1", "bot-noise-2", "bot-noise-3");
    static final String VALUE = "bot-value";
    static final String MOMENTUM = "bot-momentum";
    static final String INVESTOR = "bot-investor";

    private final ExchangeService exchange;
    private final PriceModel model;
    private final Consumer<PriceModel.Headline> news;
    private final Map<String, List<Member>> bots = new HashMap<>();
    private final Set<String> paused = ConcurrentHashMap.newKeySet();
    private final Map<String, LongAdder[]> tally = new ConcurrentHashMap<>();   // persona -> {acted, rejected}
    private final Map<String, Double> unseenNews = new HashMap<>();   // news that broke while a symbol was halted

    public Simulator(ExchangeService exchange, Random random, Consumer<PriceModel.Headline> news) {
        this.exchange = exchange;
        this.news = news;

        // After a restart the exchange remembers its last prices, so fair value carries on from there
        Map<String, Long> lastPrices = new HashMap<>();
        for (MarketSummary row : exchange.market()) lastPrices.put(row.symbol(), row.last());
        this.model = new PriceModel(exchange.instruments(), random, lastPrices);

        // Opening an account that already exists (restored from the database) does nothing and returns false.
        // Only a brand-new account is given its starting shares, or the bots would get richer on every restart.
        exchange.openBotAccount(MAKER);
        NOISE.forEach(exchange::openBotAccount);
        boolean newValue = exchange.openBotAccount(VALUE, pounds(2_000_000));
        boolean newMomentum = exchange.openBotAccount(MOMENTUM, pounds(500_000));
        boolean newInvestor = exchange.openBotAccount(INVESTOR, pounds(2_000_000));

        for (Instrument instrument : exchange.instruments()) {
            String symbol = instrument.symbol();
            long price = instrument.startPrice();
            if (newValue) exchange.seedShares(VALUE, symbol, Sizing.shares(100_000, price), price);
            if (newMomentum) exchange.seedShares(MOMENTUM, symbol, Sizing.shares(20_000, price), price);
            if (newInvestor) exchange.seedShares(INVESTOR, symbol, Sizing.shares(100_000, price), price);

            List<Member> cast = new ArrayList<>();
            cast.add(new Member("maker", new MarketMakerBot(MAKER, symbol, exchange, random)));   // first, so there is always a book to trade against
            cast.add(new Member("noise", new NoiseTraderBot(NOISE.get(0), symbol, exchange, random, 0.6)));
            cast.add(new Member("noise", new NoiseTraderBot(NOISE.get(1), symbol, exchange, random, 0.6)));
            cast.add(new Member("noise", new NoiseTraderBot(NOISE.get(2), symbol, exchange, random, 0.3)));
            cast.add(new Member("value", new ValueTraderBot(VALUE, symbol, exchange, random)));
            cast.add(new Member("momentum", new MomentumBot(MOMENTUM, symbol, exchange)));
            cast.add(new Member("investor", new InvestorBot(INVESTOR, symbol, exchange, random)));
            bots.put(symbol, cast);
        }
    }

    public void tick() {
        model.step().forEach(news);

        for (MarketSummary row : exchange.market()) {
            String symbol = row.symbol();
            double newsJump = unseenNews.merge(symbol, model.newsJump(symbol), Double::sum);
            if (row.halted()) continue;   // nobody can trade; the news waits until they can
            unseenNews.put(symbol, 0.0);

            MarketState state = new MarketState(model.value(symbol), row.last(), newsJump);
            for (Member member : bots.get(symbol)) {
                if (paused.contains(member.persona())) continue;
                LongAdder[] counts = tally.computeIfAbsent(member.persona(), k -> new LongAdder[]{new LongAdder(), new LongAdder()});
                counts[0].increment();
                try {
                    member.bot().act(state);
                } catch (IllegalArgumentException rejected) {
                    // The exchange said no (e.g. a halt began a moment ago). Bots just try again next tick.
                    counts[1].increment();
                }
            }
        }
    }

    /** Stop (or restart) one kind of bot. Unknown personas are refused. */
    public void setPaused(String persona, boolean pause) {
        if (!PERSONAS.containsKey(persona)) throw new IllegalArgumentException("No such bot: " + persona);
        if (pause) paused.add(persona);
        else paused.remove(persona);
    }

    public boolean isPaused(String persona) {
        return paused.contains(persona);
    }

    /** How often each persona acted and was rejected since the last call, then starts counting again. */
    public Map<String, long[]> drainTally() {
        Map<String, long[]> out = new LinkedHashMap<>();
        for (String persona : PERSONAS.keySet()) {
            LongAdder[] c = tally.get(persona);
            out.put(persona, c == null ? new long[]{0, 0} : new long[]{c[0].sumThenReset(), c[1].sumThenReset()});
        }
        return out;
    }

    /** The fair value of a symbol, in ticks. For tests and tuning; the dashboard never shows it. */
    public long fairValue(String symbol) {
        return model.value(symbol);
    }

    private static long pounds(long pounds) {
        return pounds * 100;
    }
}
