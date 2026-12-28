package com.clydeexchange.engine.book;

import com.clydeexchange.engine.model.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/** The linked list inside PriceLevel: orders can leave from anywhere and the rest keep their turn. */
class PriceLevelQueueTest {

    private final PriceLevel level = new PriceLevel(100);

    private static Order order(long id, long qty) {
        return new Order(id, "MANN", Side.BUY, 100, qty, OrderType.LIMIT, "buyer");
    }

    /** Trades the queue away from the front and returns the ids in the order they were reached. */
    private List<Long> drain() {
        List<Long> ids = new ArrayList<>();
        while (!level.isEmpty()) {
            Order front = level.peek();
            ids.add(front.getId());
            level.fillFront(front.getRemaining());
        }
        return ids;
    }

    @Test
    void theFrontCanLeave() {
        PriceLevel.Node first = level.add(order(1, 10));
        level.add(order(2, 10));
        level.add(order(3, 10));
        level.remove(first);
        assertEquals(List.of(2L, 3L), drain());
    }

    @Test
    void theMiddleCanLeave() {
        level.add(order(1, 10));
        PriceLevel.Node middle = level.add(order(2, 10));
        level.add(order(3, 10));
        level.remove(middle);
        assertEquals(List.of(1L, 3L), drain());
    }

    @Test
    void theBackCanLeaveAndTheNextOrderStillJoinsBehindTheRest() {
        level.add(order(1, 10));
        PriceLevel.Node last = level.add(order(2, 10));
        level.remove(last);
        level.add(order(3, 10));
        assertEquals(List.of(1L, 3L), drain());
    }

    @Test
    void anEmptiedQueueCanBeUsedAgain() {
        level.remove(level.add(order(1, 10)));
        assertTrue(level.isEmpty());
        assertNull(level.peek());
        assertEquals(0, level.getTotalQty());
        level.add(order(2, 10));
        assertEquals(List.of(2L), drain());
    }

    /** 20,000 random adds, fills and cancels, checked after each one against a plain list that is too simple to be wrong. */
    @Test
    void behavesLikeAPlainListUnderRandomUse() {
        Random random = new Random(42);
        List<PriceLevel.Node> expected = new ArrayList<>();
        for (int id = 1; id <= 20_000; id++) {
            int roll = random.nextInt(100);
            if (expected.isEmpty() || roll < 50) {
                expected.add(level.add(order(id, 1 + random.nextInt(50))));
            } else if (roll < 75) {
                Order front = expected.getFirst().order;
                level.fillFront(1 + random.nextLong(front.getRemaining()));
                if (front.isFilled()) expected.removeFirst();
            } else {
                level.remove(expected.remove(random.nextInt(expected.size())));
            }
            assertSame(expected.isEmpty() ? null : expected.getFirst().order, level.peek());
            assertEquals(expected.stream().mapToLong(n -> n.order.getRemaining()).sum(), level.getTotalQty());
        }
        assertEquals(expected.stream().map(n -> n.order.getId()).toList(), drain());
    }
}
