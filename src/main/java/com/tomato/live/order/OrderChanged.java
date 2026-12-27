package com.tomato.live.order;

import java.util.UUID;

public record OrderChanged(UUID orderId, UUID riderId, String type) {}
