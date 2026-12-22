package com.tomato.live.order;

import com.tomato.live.auth.Actor;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.RateLimit;
import com.tomato.live.tracking.TrackingGateway;
import com.tomato.live.tracking.TrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders")
public class OrderController {
    public record StatusRequest(
            @NotBlank @Schema(allowableValues = {"ACCEPTED", "READY", "PICKED_UP", "DELIVERED", "CANCELLED"}) String status) {}

    private final OrderService service;
    private final OrderRepository orders;
    private final TrackingService tracking;
    private final TrackingGateway gateway;

    public OrderController(OrderService service, OrderRepository orders, TrackingService tracking, TrackingGateway gateway) {
        this.service = service;
        this.orders = orders;
        this.tracking = tracking;
        this.gateway = gateway;
    }

    @PostMapping
    @RateLimit(name = "orders", perMinute = 600)
    @Operation(summary = "Place an order (customer)",
            description = "201 on creation. Repeating the call with the same Idempotency-Key and body returns 200 and the same order. "
                    + "The same key with a different body is rejected with 422.")
    public ResponseEntity<OrderView> create(Actor actor, @RequestHeader("Idempotency-Key") String key,
                                            @Valid @RequestBody CreateOrderRequest request) {
        actor.require(Role.CUSTOMER);
        if (key.isBlank() || key.length() > 200) throw ApiException.badRequest("INVALID_IDEMPOTENCY_KEY", "Idempotency-Key must be 1 to 200 characters");
        var created = service.create(actor, key.trim(), request);
        return ResponseEntity.status(created.replayed() ? 200 : 201)
                .header("Idempotent-Replayed", String.valueOf(created.replayed()))
                .body(OrderView.of(created.order()));
    }

    @GetMapping
    @Operation(summary = "List my orders, newest first")
    public List<OrderView> list(Actor actor, @RequestParam(defaultValue = "50") int limit) {
        return orders.listFor(actor, Math.max(1, Math.min(limit, 200))).stream().map(OrderView::of).toList();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get one order with its ETA and timeline")
    public OrderView get(Actor actor, @PathVariable UUID id) {
        Order order = service.view(actor, id);
        return OrderView.of(order, tracking.load(order).etaSeconds(), orders.timeline(id));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Move an order to its next status",
            description = """
                    Restaurant: ACCEPTED (only once paid), READY. Rider: PICKED_UP, DELIVERED. \
                    CANCELLED: customer or restaurant until the food is READY, admin until it is picked up. \
                    Illegal moves return 409 ILLEGAL_TRANSITION.""")
    public OrderView status(Actor actor, @PathVariable UUID id, @Valid @RequestBody StatusRequest request) {
        OrderStatus next;
        try {
            next = OrderStatus.valueOf(request.status().trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("UNKNOWN_STATUS", "Unknown status: " + request.status());
        }
        return OrderView.of(service.changeStatus(actor, id, next));
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Live tracking stream (Server-Sent Events)",
            description = "Events: snapshot, status, location, eta. Each one carries the full tracking state. "
                    + "Browsers using EventSource may pass the token as ?access_token=.")
    public SseEmitter track(Actor actor, @PathVariable UUID id, HttpServletResponse response) {
        Order order = service.view(actor, id);
        response.setHeader("Cache-Control", "no-cache, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        return gateway.subscribe(order.id());
    }
}
