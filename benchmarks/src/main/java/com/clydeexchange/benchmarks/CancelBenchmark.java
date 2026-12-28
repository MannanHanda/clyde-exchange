package com.clydeexchange.benchmarks;

import com.clydeexchange.engine.book.MatchingEngine;
import com.clydeexchange.engine.model.OrderType;
import com.clydeexchange.engine.model.Side;
import org.openjdk.jmh.annotations.*;

import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.TimeUnit;

/**
 * How long a cancel takes when many orders queue at the same price.
 * Each call cancels one order from a random place in the queue and adds a new one at the back,
 * so the queue is the same length every time. The time is for the pair, not the cancel alone.
 */
@State(Scope.Thread)
@BenchmarkMode({Mode.AverageTime, Mode.SampleTime})   // the average, and the spread (p50, p99, ...)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgs = {"-Xms2g", "-Xmx2g"})
public class CancelBenchmark {

    private static final String SYMBOL = "MANN";
    private static final long PRICE = 10_000;

    @Param({"10", "100", "1000", "10000"})
    int ordersAtPrice;

    private MatchingEngine engine;
    private SplittableRandom random;
    private long[] openIds;

    @Setup
    public void fillTheQueue() {
        engine = new MatchingEngine(List.of(SYMBOL));
        random = new SplittableRandom(42);
        openIds = new long[ordersAtPrice];
        for (int i = 0; i < ordersAtPrice; i++) openIds[i] = addOrder();
    }

    @Benchmark
    public boolean cancelAndReplace() {
        int pick = random.nextInt(ordersAtPrice);
        boolean cancelled = engine.cancel(SYMBOL, openIds[pick]);
        openIds[pick] = addOrder();
        return cancelled;
    }

    /** Guards against timing the wrong thing: every cancel must have found its order. */
    @TearDown(Level.Iteration)
    public void queueIsStillTheSameLength() {
        if (engine.openOrderCount() != ordersAtPrice) {
            throw new IllegalStateException("Expected " + ordersAtPrice + " open orders, found " + engine.openOrderCount());
        }
    }

    private long addOrder() {
        return engine.submit("trader", SYMBOL, Side.BUY, OrderType.LIMIT, PRICE, 10).orderId();
    }
}
