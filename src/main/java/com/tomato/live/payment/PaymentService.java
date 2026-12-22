package com.tomato.live.payment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Actor;
import com.tomato.live.common.ApiException;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderService;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.tracking.EtaService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {
    /** received is always true for a 2xx: it tells the provider to stop retrying. */
    public record Receipt(boolean received, boolean duplicate, String outcome, UUID orderId) {}
    private record Seen(String payloadHash, String outcome) {}

    private final JdbcClient db;
    private final OrderRepository orders;
    private final OrderService orderService;
    private final WebhookVerifier verifier;
    private final ObjectMapper mapper;

    public PaymentService(JdbcClient db, OrderRepository orders, OrderService orderService, WebhookVerifier verifier, ObjectMapper mapper) {
        this.db = db;
        this.orders = orders;
        this.orderService = orderService;
        this.verifier = verifier;
        this.mapper = mapper;
    }

    @Transactional
    public Receipt handle(byte[] rawBody, String signature) {
        verifier.verify(rawBody, signature); // before parsing: unsigned input is never interpreted

        JsonNode event;
        try {
            event = mapper.readTree(rawBody);
        } catch (IOException e) {
            throw ApiException.badRequest("MALFORMED_REQUEST", "Webhook body is not valid JSON");
        }
        String eventId = event.path("id").asText("");
        String type = event.path("type").asText("");
        if (eventId.isBlank() || eventId.length() > 200 || type.isBlank()) {
            throw ApiException.badRequest("VALIDATION_FAILED", "Webhook needs id and type");
        }
        if (!type.equals("payment.succeeded") && !type.equals("payment.failed")) return new Receipt(true, false, "IGNORED", null);

        UUID orderId;
        try {
            orderId = UUID.fromString(event.path("data").path("order_id").asText());
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("VALIDATION_FAILED", "data.order_id is not valid");
        }
        String hash = OrderService.sha256(new String(rawBody, StandardCharsets.UTF_8));

        // The order lock makes simultaneous deliveries of the same event take turns.
        Order order = orders.lock(orderId);
        var seen = db.sql("select payload_hash, outcome from payment_events where id = ?").param(eventId).query(Seen.class).optional();
        if (seen.isPresent()) {
            if (!seen.get().payloadHash().equals(hash)) {
                throw ApiException.conflict("EVENT_ID_REUSED", "This event id was already used with a different payload");
            }
            return new Receipt(true, true, seen.get().outcome(), orderId);
        }

        BigDecimal amount = amount(event.path("data").path("amount"));
        String outcome = type.equals("payment.failed") ? failed(order) : succeeded(order, amount);
        // Different orders are not serialised by the lock above, so the primary key is the final word.
        int stored = db.sql("insert into payment_events (id, order_id, type, amount, payload_hash, outcome) values (?,?,?,?,?,?) on conflict (id) do nothing")
                .params(eventId, orderId, type, amount, hash, outcome).update();
        if (stored == 0) throw ApiException.conflict("EVENT_ID_REUSED", "This event id was already used with a different payload");
        return new Receipt(true, false, outcome, orderId);
    }

    private String succeeded(Order order, BigDecimal amount) {
        if (amount == null || amount.compareTo(order.total()) != 0) {
            throw ApiException.unprocessable("AMOUNT_MISMATCH", "Paid amount does not equal the order total");
        }
        if (order.paymentStatus() == PaymentStatus.PAID || order.paymentStatus() == PaymentStatus.REFUND_PENDING) return "ALREADY_PAID";
        if (order.status() == OrderStatus.CANCELLED) {
            db.sql("update orders set payment_status = 'REFUND_PENDING', paid_at = clock_timestamp(), version = version + 1 where id = ?")
                    .param(order.id()).update();
            orders.record(order.id(), null, "REFUND_PENDING", Actor.SYSTEM, "Payment arrived after cancellation");
            return "REFUND_PENDING";
        }
        // The delivery promise starts when the money arrives, not when the cart was submitted.
        int prep = orderService.restaurant(order.restaurantId()).prepMinutes();
        Instant promised = Instant.now().plusSeconds(EtaService.promiseSeconds(order.pickup(), order.drop(), prep));
        db.sql("update orders set payment_status = 'PAID', paid_at = clock_timestamp(), promised_at = ?, version = version + 1 where id = ?")
                .params(Timestamp.from(promised), order.id()).update();
        orders.record(order.id(), null, "PAID", Actor.SYSTEM, null);
        return "PAID";
    }

    private String failed(Order order) {
        if (order.paymentStatus() != PaymentStatus.PENDING) return "IGNORED";
        db.sql("update orders set payment_status = 'FAILED', version = version + 1 where id = ?").param(order.id()).update();
        orders.record(order.id(), null, "PAYMENT_FAILED", Actor.SYSTEM, null);
        return "FAILED";
    }

    private static BigDecimal amount(JsonNode node) {
        try {
            return node.isNumber() || node.isTextual() ? new BigDecimal(node.asText()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
