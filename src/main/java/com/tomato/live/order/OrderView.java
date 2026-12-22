package com.tomato.live.order;

import com.tomato.live.common.Geo;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Order JSON returned by the API. */
public record OrderView(
        UUID id, OrderStatus status, BigDecimal total, String currency, PaymentStatus paymentStatus,
        UUID customerId, UUID restaurantId, UUID riderId, List<Order.Item> items,
        Geo.Point pickup, Geo.Point drop, String dropAddress, Instant promisedAt,
        Instant placedAt, Instant paidAt, Instant acceptedAt, Instant readyAt, Instant assignedAt,
        Instant pickedUpAt, Instant deliveredAt, Instant cancelledAt,
        Integer etaSeconds, List<OrderRepository.TimelineEntry> timeline) {

    public static OrderView of(Order o) { return of(o, null, null); }

    public static OrderView of(Order o, Integer etaSeconds, List<OrderRepository.TimelineEntry> timeline) {
        return new OrderView(o.id(), o.status(), o.total(), "INR", o.paymentStatus(), o.customerId(), o.restaurantId(), o.riderId(),
                o.items(), o.pickup(), o.drop(), o.dropAddress(), o.promisedAt(), o.placedAt(), o.paidAt(), o.acceptedAt(),
                o.readyAt(), o.assignedAt(), o.pickedUpAt(), o.deliveredAt(), o.cancelledAt(), etaSeconds, timeline);
    }
}
