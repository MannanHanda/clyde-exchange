package com.clydeexchange.benchmarks;

import com.clydeexchange.engine.book.MatchingEngine;
import com.clydeexchange.engine.book.MatchingEngine.SubmitResult;
import com.clydeexchange.engine.model.OrderType;
import com.clydeexchange.engine.model.Side;
import com.clydeexchange.engine.model.Trade;
import org.openjdk.jmh.annotations.*;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/**
 * How many messages a second one engine thread handles when limit orders, market orders and cancels
 * are mixed together. The 100,000 messages are made up once from a fixed seed, then the same list
 * is replayed into a new engine each time, so every run and every version does identical work.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(TimeUnit.SECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgs = {"-Xms2g", "-Xmx2g"})
public class MixedFlowBenchmark {

    private static final int MESSAGES = 100_000;
    private static final String SYMBOL = "MANN";
    private static final long MID_PRICE = 10_000;
    private static final int PRICE_RANGE = 20;

    /** type is null for a cancel, and then cancelId says which order. */
    private record Message(OrderType type, Side side, long price, long qty, long cancelId) {}

    /** The book is kept at about this many open orders, spread over about 40 prices. */
    @Param({"1000", "10000"})
    int openOrders;

    private Message[] messages;
    private long expectedFingerprint;

    @Setup
    public void makeUpTheMessages() {
        SplittableRandom random = new SplittableRandom(42);
        MatchingEngine engine = new MatchingEngine(List.of(SYMBOL));
        List<Long> maybeOpen = new ArrayList<>();
        messages = new Message[MESSAGES];
        long fingerprint = 0;
        int cancels = 0, markets = 0, trades = 0;

        for (int i = 0; i < MESSAGES; i++) {
            int roll = random.nextInt(100);
            boolean bookIsFull = engine.openOrderCount() >= openOrders;
            Message message;
            if (roll < 10) {
                message = new Message(OrderType.MARKET, side(random), 0, 1 + random.nextInt(100), 0);
                markets++;
            } else if (bookIsFull) {
                message = new Message(null, null, 0, 0, pickOpenOrder(engine, maybeOpen, random));
                cancels++;
            } else {
                Side side = side(random);
                // From 2 ticks through the middle (trades at once) to 20 ticks away (waits)
                long distance = random.nextInt(PRICE_RANGE + 3) - 2;
                long price = (side == Side.BUY) ? MID_PRICE - distance : MID_PRICE + distance;
                message = new Message(OrderType.LIMIT, side, price, 1 + random.nextInt(100), 0);
            }
            messages[i] = message;
            SubmitResult result = send(engine, message);
            if (result != null) {
                maybeOpen.add(result.orderId());
                trades += result.trades().size();
            }
            fingerprint = mix(fingerprint, result);
        }
        expectedFingerprint = fingerprint;
        System.out.printf("# Mix: %d limit, %d market, %d cancel; %d trades; %d orders open at the end; fingerprint %x%n",
                MESSAGES - markets - cancels, markets, cancels, trades, engine.openOrderCount(), fingerprint);
    }

    @Benchmark
    @OperationsPerInvocation(MESSAGES)
    public long replay() {
        MatchingEngine engine = new MatchingEngine(List.of(SYMBOL));
        long fingerprint = 0;
        for (Message message : messages) fingerprint = mix(fingerprint, send(engine, message));
        if (fingerprint != expectedFingerprint) throw new IllegalStateException("The replay traded differently");
        return fingerprint;
    }

    private static SubmitResult send(MatchingEngine engine, Message m) {
        if (m.type() == null) {
            if (!engine.cancel(SYMBOL, m.cancelId())) throw new IllegalStateException("Order " + m.cancelId() + " was not open");
            return null;
        }
        String account = (m.side() == Side.BUY) ? "buyer" : "seller";   // two accounts, so nobody trades with themselves
        return engine.submit(account, SYMBOL, m.side(), m.type(), m.price(), m.qty());
    }

    /** Boils every trade down to one number: if any trade changes, or their order does, so does the number. */
    private static long mix(long fingerprint, SubmitResult result) {
        if (result == null) return fingerprint;
        for (Trade t : result.trades()) {
            fingerprint = 31 * fingerprint + t.buyOrderId();
            fingerprint = 31 * fingerprint + t.sellOrderId();
            fingerprint = 31 * fingerprint + t.price();
            fingerprint = 31 * fingerprint + t.qty();
        }
        return fingerprint;
    }

    private static Side side(SplittableRandom random) {
        return random.nextBoolean() ? Side.BUY : Side.SELL;
    }

    private static long pickOpenOrder(MatchingEngine engine, List<Long> maybeOpen, SplittableRandom random) {
        while (true) {
            int pick = random.nextInt(maybeOpen.size());
            long id = maybeOpen.get(pick);
            maybeOpen.set(pick, maybeOpen.getLast());
            maybeOpen.removeLast();
            if (engine.openOrder(SYMBOL, id) != null) return id;   // others were filled since
        }
    }
}
