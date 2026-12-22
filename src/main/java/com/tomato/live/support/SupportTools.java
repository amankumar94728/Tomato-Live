package com.tomato.live.support;

import com.tomato.live.auth.Actor;
import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.tracking.TrackingService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The only way the assistant can learn anything about an order. One instance per question, bound to the
 * caller: whatever the question says, these tools can only read orders the caller may see.
 */
class SupportTools {
    record OrderFacts(UUID orderId, OrderStatus status, PaymentStatus paymentStatus, boolean riderAssigned, String riderName,
                      Integer etaMinutes, Instant promisedAt, boolean late, Instant deliveredAt) {}
    record OrderSummary(UUID orderId, OrderStatus status, Instant placedAt) {}
    record NotFound(String error) {}

    private static final NotFound NOT_FOUND = new NotFound("No such order for this user");

    final List<String> calls = new ArrayList<>();
    /** The latest facts read, which is what the final answer is checked against. */
    OrderFacts facts;
    DelayAnalyzer.Diagnosis diagnosis;

    private final Actor actor;
    private final OrderService service;
    private final OrderRepository orders;
    private final TrackingService tracking;
    private final DelayAnalyzer delays;

    SupportTools(Actor actor, OrderService service, OrderRepository orders, TrackingService tracking, DelayAnalyzer delays) {
        this.actor = actor;
        this.service = service;
        this.orders = orders;
        this.tracking = tracking;
        this.delays = delays;
    }

    List<OrderSummary> listOrders(int limit) {
        calls.add("list_my_orders");
        return orders.listFor(actor, Math.max(1, Math.min(limit, 5))).stream().map(o -> new OrderSummary(o.id(), o.status(), o.placedAt())).toList();
    }

    Object orderStatus(String orderId) {
        calls.add("get_order_status");
        Order order = visible(orderId);
        return order == null ? NOT_FOUND : read(order);
    }

    Object delayReason(String orderId) {
        calls.add("get_delay_reason");
        Order order = visible(orderId);
        if (order == null) return NOT_FOUND;
        read(order);
        diagnosis = delays.diagnose(order);
        return diagnosis;
    }

    private OrderFacts read(Order o) {
        if (facts != null && !facts.orderId().equals(o.id())) diagnosis = null;
        var v = tracking.load(o);
        facts = new OrderFacts(o.id(), o.status(), o.paymentStatus(), o.riderId() != null, v.rider() == null ? null : v.rider().name(),
                v.etaMinutes(), o.promisedAt(), v.late(), o.deliveredAt());
        return facts;
    }

    private Order visible(String orderId) {
        try {
            return service.view(actor, UUID.fromString(orderId.trim()));
        } catch (IllegalArgumentException | NullPointerException | ApiException e) {
            return null; // someone else's order and a missing order look the same
        }
    }
}
