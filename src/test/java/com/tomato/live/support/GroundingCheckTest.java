package com.tomato.live.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GroundingCheckTest {
    private static SupportTools tools(OrderStatus status, Integer eta) {
        var t = new SupportTools(null, null, null, null, null);
        t.calls.add("get_order_status");
        t.facts = new SupportTools.OrderFacts(UUID.randomUUID(), status, PaymentStatus.PAID, true, "Asha", eta, Instant.now(), false, null);
        return t;
    }

    @Test
    void acceptsAnswersThatMatchTheFacts() {
        assertThat(GroundingCheck.passes("Asha has picked up your order and should reach you in about 12 minutes.", tools(OrderStatus.PICKED_UP, 12))).isTrue();
        assertThat(GroundingCheck.passes("Your order will be delivered in 12 min.", tools(OrderStatus.PICKED_UP, 12))).isTrue();
        assertThat(GroundingCheck.passes("Your order has been delivered.", tools(OrderStatus.DELIVERED, null))).isTrue();
    }

    @Test
    void rejectsInventedStatusesAndTimes() {
        assertThat(GroundingCheck.passes("Good news, it has already been delivered!", tools(OrderStatus.READY, 12))).isFalse();
        assertThat(GroundingCheck.passes("Your order was cancelled.", tools(OrderStatus.ACCEPTED, 12))).isFalse();
        assertThat(GroundingCheck.passes("It will be there in 5 minutes.", tools(OrderStatus.PICKED_UP, 25))).isFalse();
        var noLookup = tools(OrderStatus.READY, 12);
        noLookup.calls.clear();
        assertThat(GroundingCheck.passes("It is on the way.", noLookup)).isFalse();
    }
}
