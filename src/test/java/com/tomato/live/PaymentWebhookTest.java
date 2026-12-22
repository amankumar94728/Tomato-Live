package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class PaymentWebhookTest extends ApiTest {
    @Test
    void forgedStaleAndTamperedEventsAreRejected() {
        World w = world(0, 1, 2);
        var order = place(w, 0);
        String id = order.path("id").asText(), body = event("evt_forged_" + id, id, order.path("total"));
        long now = Instant.now().getEpochSecond();
        String good = sign(body, now, Infrastructure.WEBHOOK_SECRET);

        assertThat(webhook(body, sign(body, now, "wrong-secret")).code()).isEqualTo("INVALID_SIGNATURE");
        assertThat(webhook(body.replace("succeeded", "failed"), good).status()).isEqualTo(401);
        assertThat(webhook(body, good.replace("t=" + now, "t=" + (now + 1))).status()).isEqualTo(401);
        assertThat(webhook(body, "garbage").status()).isEqualTo(401);
        assertThat(webhook(body, "t=" + now + ",v1=zz").status()).isEqualTo(401);
        assertThat(post("/api/payments/webhook", null, body).status()).isEqualTo(401);
        assertThat(webhook(body, sign(body, now - 3600, Infrastructure.WEBHOOK_SECRET)).code()).isEqualTo("STALE_SIGNATURE");
        assertThat(webhook(body, sign(body, now + 3600, Infrastructure.WEBHOOK_SECRET)).code()).isEqualTo("STALE_SIGNATURE");
        assertThat(get("/api/orders/" + id, w.customer(0).token()).body().path("payment_status").asText()).isEqualTo("PENDING");
    }

    @Test
    void aReplayedEventIsAppliedOnce() {
        World w = world(0, 1, 2);
        var order = place(w, 0);
        String id = order.path("id").asText(), body = event("evt_replay_" + id, id, order.path("total"));
        var results = IntStream.range(0, 12).parallel().mapToObj(i -> webhook(body)).toList();
        assertThat(results).allMatch(r -> r.status() == 200);
        assertThat(results).filteredOn(r -> !r.body().path("duplicate").asBoolean()).hasSize(1);
        long paid = db.sql("select count(*) from order_events where order_id = ?::uuid and type = 'PAID'").param(id).query(Long.class).single();
        assertThat(paid).isEqualTo(1);
        assertThat(webhook(event("evt_replay_" + id, id, 1)).code()).isEqualTo("EVENT_ID_REUSED");
    }

    @Test
    void wrongAmountDoesNotPayTheOrder() {
        World w = world(0, 1, 2);
        String id = place(w, 0).path("id").asText();
        assertThat(webhook(event("evt_amount_" + id, id, 1)).code()).isEqualTo("AMOUNT_MISMATCH");
        assertThat(status(id, w.restaurant(), "ACCEPTED").code()).isEqualTo("PAYMENT_REQUIRED");
    }
}
