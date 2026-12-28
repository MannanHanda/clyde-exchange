package com.clydeexchange.benchmarks;

import com.clydeexchange.engine.book.MatchingEngine;
import com.clydeexchange.engine.book.MatchingEngine.SubmitResult;
import com.clydeexchange.engine.model.OrderType;
import com.clydeexchange.engine.model.Side;
import org.openjdk.jmh.annotations.*;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * How long matching takes, with no cancels involved. The book has 10 prices a side and 10 orders
 * at each. Every call puts back exactly what it traded, so the book is the same every time.
 * Times are per order sent.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgs = {"-Xms2g", "-Xmx2g"})
public class MatchBenchmark {

    private static final String SYMBOL = "MANN";
    private static final long BEST_BID = 9_999;
    private static final long BEST_ASK = 10_001;
    private static final int PRICES = 10;
    private static final int ORDERS_PER_PRICE = 10;
    private static final long QTY = 10;

    private MatchingEngine engine;

    @Setup
    public void fillTheBook() {
        engine = new MatchingEngine(List.of(SYMBOL));
        for (int i = 0; i < PRICES * ORDERS_PER_PRICE; i++) {
            limit("buyer", Side.BUY, BEST_BID - i % PRICES);
            limit("seller", Side.SELL, BEST_ASK + i % PRICES);
        }
    }

    /** One sell waits at the back of the best price; one buy trades with the order at the front. */
    @Benchmark
    @OperationsPerInvocation(2)
    public SubmitResult restThenTrade() {
        limit("seller", Side.SELL, BEST_ASK);
        return limit("buyer", Side.BUY, BEST_ASK);
    }

    /** One market buy empties the whole best price (10 trades), then 10 sells fill it up again. */
    @Benchmark
    @OperationsPerInvocation(1 + ORDERS_PER_PRICE)
    public SubmitResult sweepAPriceThenRefill() {
        SubmitResult sweep = engine.submit("buyer", SYMBOL, Side.BUY, OrderType.MARKET, 0, QTY * ORDERS_PER_PRICE);
        for (int i = 0; i < ORDERS_PER_PRICE; i++) limit("seller", Side.SELL, BEST_ASK);
        return sweep;
    }

    @TearDown(Level.Iteration)
    public void bookIsStillTheSameSize() {
        int expected = 2 * PRICES * ORDERS_PER_PRICE;
        if (engine.openOrderCount() != expected) {
            throw new IllegalStateException("Expected " + expected + " open orders, found " + engine.openOrderCount());
        }
    }

    private SubmitResult limit(String account, Side side, long price) {
        return engine.submit(account, SYMBOL, side, OrderType.LIMIT, price, QTY);
    }
}
