package com.tomato.live.order;

import com.tomato.live.auth.Role;
import java.util.Map;
import java.util.Set;

/**
 * The whole state machine in one place: which moves are legal, and who may make them.
 * Anything not listed here is rejected.
 */
public enum OrderStatus {
    PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED;

    private static final Map<OrderStatus, Map<OrderStatus, Set<Role>>> MOVES = Map.of(
            PLACED, Map.of(
                    ACCEPTED, Set.of(Role.RESTAURANT, Role.ADMIN),
                    CANCELLED, Set.of(Role.CUSTOMER, Role.RESTAURANT, Role.ADMIN)),
            ACCEPTED, Map.of(
                    READY, Set.of(Role.RESTAURANT, Role.ADMIN),
                    CANCELLED, Set.of(Role.CUSTOMER, Role.RESTAURANT, Role.ADMIN)),
            READY, Map.of( // food is cooked: only ops can still cancel
                    PICKED_UP, Set.of(Role.RIDER, Role.ADMIN),
                    CANCELLED, Set.of(Role.ADMIN)),
            PICKED_UP, Map.of(
                    DELIVERED, Set.of(Role.RIDER, Role.ADMIN)),
            DELIVERED, Map.of(),
            CANCELLED, Map.of());

    public boolean canMoveTo(OrderStatus next) { return MOVES.get(this).containsKey(next); }

    public boolean mayBeMovedBy(OrderStatus next, Role role) { return MOVES.get(this).getOrDefault(next, Set.of()).contains(role); }

    public boolean isFinal() { return MOVES.get(this).isEmpty(); }
}
