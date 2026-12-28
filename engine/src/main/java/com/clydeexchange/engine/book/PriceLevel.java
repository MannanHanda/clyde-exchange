package com.clydeexchange.engine.book;

import com.clydeexchange.engine.model.Order;

/**
 * All resting orders at one price, oldest first (time priority), with their total remaining quantity.
 * The queue is a doubly linked list: each order sits in a Node that knows its two neighbours, so an
 * order can leave from anywhere in the queue without searching for it.
 */
public class PriceLevel {

    /** One place in the queue. The book keeps it, and hands it back to cancel the order. */
    static final class Node {
        final Order order;
        private Node ahead;    // older; null at the front
        private Node behind;   // newer; null at the back

        private Node(Order order) {
            this.order = order;
        }
    }

    private final long price;
    private Node front;
    private Node back;
    private long totalQty;

    public PriceLevel(long price) {
        this.price = price;
    }

    Node add(Order order) {
        Node node = new Node(order);
        node.ahead = back;
        if (back == null) front = node;
        else back.behind = node;
        back = node;
        totalQty += order.getRemaining();
        return node;
    }

    /** The oldest order, or null if there are none. */
    Order peek() {
        return (front == null) ? null : front.order;
    }

    void fillFront(long qty) {
        front.order.fill(qty);
        totalQty -= qty;
        if (front.order.isFilled()) unlink(front);
    }

    /** The node must be one this level's add() returned, and still be in the queue. */
    void remove(Node node) {
        unlink(node);
        totalQty -= node.order.getRemaining();
    }

    /** Joins the two neighbours to each other, which leaves this node out. */
    private void unlink(Node node) {
        if (node.ahead == null) front = node.behind;
        else node.ahead.behind = node.behind;
        if (node.behind == null) back = node.ahead;
        else node.behind.ahead = node.ahead;
        node.ahead = null;    // so nodes that have left don't keep each other in memory
        node.behind = null;
    }

    boolean isEmpty() {
        return front == null;
    }

    long getPrice() {
        return price;
    }

    long getTotalQty() {
        return totalQty;
    }
}
