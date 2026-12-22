package com.tomato.live.order;

import java.util.UUID;

/** Published inside the transaction, handled only after it commits. */
public record OrderChanged(UUID orderId, UUID riderId, String type) {}
