package com.tomato.live.payment;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Actor;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments")
public class PaymentController {
    private final PaymentService payments;
    private final OrderService orders;
    private final WebhookVerifier verifier;
    private final TomatoProperties props;
    private final ObjectMapper mapper;

    public PaymentController(PaymentService payments, OrderService orders, WebhookVerifier verifier, TomatoProperties props, ObjectMapper mapper) {
        this.payments = payments;
        this.orders = orders;
        this.verifier = verifier;
        this.props = props;
        this.mapper = mapper;
    }

    @PostMapping("/webhook")
    @SecurityRequirements
    @Operation(summary = "Payment provider webhook",
            description = "Signed with X-Signature: t=unix-seconds,v1=hex HMAC-SHA256(secret, \"t.raw-body\"). Forged or stale signatures get 401. "
                    + "A repeated event id returns 200 with duplicate=true and changes nothing.")
    public PaymentService.Receipt webhook(@RequestBody(required = false) byte[] body,
                                          @RequestHeader(value = "X-Signature", required = false) String signature) {
        return payments.handle(body == null ? new byte[0] : body, signature);
    }

    @PostMapping("/mock/{orderId}/pay")
    @Operation(summary = "Mock provider: pay for my order",
            description = "Builds a signed event and passes it through the same verification as the real webhook. Needs MOCK_PAYMENTS_ENABLED.")
    public PaymentService.Receipt pay(Actor actor, @PathVariable UUID orderId) throws JsonProcessingException {
        if (!props.mockPaymentsEnabled()) throw ApiException.notFound("Endpoint");
        actor.require(Role.CUSTOMER);
        Order order = orders.view(actor, orderId);
        byte[] body = mapper.writeValueAsBytes(Map.of("id", "evt_mock_" + UUID.randomUUID(), "type", "payment.succeeded",
                "data", Map.of("order_id", order.id(), "amount", order.total())));
        return payments.handle(body, verifier.sign(body));
    }
}
