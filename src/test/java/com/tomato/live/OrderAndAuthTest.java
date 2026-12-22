package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OrderAndAuthTest extends ApiTest {
    @Test
    void registerLoginAndRoles() {
        String email = "c" + UUID.randomUUID() + "@example.com";
        var body = Map.of("role", "CUSTOMER", "name", "Test", "email", email, "password", "long-enough");
        assertThat(post("/api/auth/register", null, body).status()).isEqualTo(201);
        assertThat(post("/api/auth/register", null, body).code()).isEqualTo("EMAIL_TAKEN");
        var login = post("/api/auth/login", null, Map.of("email", email.toUpperCase(), "password", "long-enough"));
        assertThat(login.status()).isEqualTo(200);
        assertThat(get("/api/orders", login.body().path("token").asText()).status()).isEqualTo(200);
        assertThat(post("/api/auth/login", null, Map.of("email", email, "password", "wrong-password")).status()).isEqualTo(401);
        assertThat(get("/api/ops/summary", login.body().path("token").asText()).status()).isEqualTo(403);
        assertThat(post("/api/auth/register", null, Map.of("role", "ADMIN", "name", "x", "email", "x@x.co", "password", "long-enough")).status()).isEqualTo(403);
        var admin = post("/api/auth/login", null, Map.of("email", "admin@tomato.local", "password", "admin-password"));
        assertThat(get("/api/ops/summary", admin.body().path("token").asText()).status()).isEqualTo(200);
    }

    @Test
    void everyErrorHasTheSameShape() {
        World w = world(1, 2, 2);
        String customer = w.customer(0).token(), order = place(w, 0).path("id").asText();
        var failures = List.of(
                Map.entry(401, get("/api/orders", null)),
                Map.entry(401, get("/api/orders", "not-a-token")),
                Map.entry(400, post("/api/orders", customer, cart(w))), // no Idempotency-Key
                Map.entry(400, post("/api/orders", customer, "{oops", "Idempotency-Key", "a")),
                Map.entry(400, post("/api/orders", customer, Map.of(), "Idempotency-Key", "b")),
                Map.entry(400, post("/api/orders", customer, Map.of("restaurant_id", w.restaurant().id(), "items", List.of(Map.of("name", "Dosa", "qty", -1))), "Idempotency-Key", "c")),
                Map.entry(403, post("/api/orders", w.rider(0).token(), cart(w), "Idempotency-Key", "d")),
                Map.entry(400, get("/api/orders/not-a-uuid", customer)),
                Map.entry(404, get("/api/orders/" + UUID.randomUUID(), customer)),
                Map.entry(403, get("/api/orders/" + order, w.customer(1).token())),
                Map.entry(403, get("/api/orders/" + order + "/track", w.customer(1).token())),
                Map.entry(404, get("/api/nope", customer)),
                Map.entry(405, get("/api/support/ask", customer)),
                Map.entry(400, post("/api/riders/" + w.rider(0).id() + "/location", w.rider(0).token(), Map.of("lat", 200, "lng", 0))),
                Map.entry(403, post("/api/riders/" + w.rider(0).id() + "/location", customer, Map.of("lat", 1, "lng", 1))));
        for (var f : failures) {
            assertThat(f.getValue().status()).as(f.getValue().body().toString()).isEqualTo(f.getKey());
            var error = f.getValue().body().path("error");
            assertThat(error.path("code").asText()).isNotBlank();
            assertThat(error.path("message").asText()).isNotBlank();
            assertThat(error.path("details").isArray()).isTrue();
        }
    }

    @Test
    void simultaneousCreatesWithOneKeyMakeOneOrder() {
        World w = world(0, 1, 2);
        String key = UUID.randomUUID().toString();
        var results = IntStream.range(0, 20).parallel()
                .mapToObj(i -> post("/api/orders", w.customer(0).token(), cart(w), "Idempotency-Key", key)).toList();
        assertThat(results).allMatch(r -> r.status() == 200 || r.status() == 201);
        assertThat(results).filteredOn(r -> r.status() == 201).hasSize(1);
        assertThat(new HashSet<>(results.stream().map(r -> r.body().path("id").asText()).toList())).hasSize(1);
        assertThat(get("/api/orders", w.customer(0).token()).body()).hasSize(1);

        var different = Map.of("restaurant_id", w.restaurant().id(), "items", List.of(Map.of("name", "Cold Coffee", "qty", 1)));
        assertThat(post("/api/orders", w.customer(0).token(), different, "Idempotency-Key", key).code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
    }

    @Test
    void menuPriceBeatsClientPrice() {
        World w = world(0, 1, 2);
        var cheat = Map.of("restaurant_id", w.restaurant().id(), "items", List.of(Map.of("name", "masala dosa", "quantity", 2, "price", 1)));
        assertThat(post("/api/orders", w.customer(0).token(), cheat, "Idempotency-Key", "k").body().path("total").asDouble()).isEqualTo(240.0);
    }

    @Test
    void onlyLegalTransitionsByTheRightRole() {
        World w = world(1, 1, 2);
        var order = place(w, 0);
        String id = order.path("id").asText();
        for (String s : List.of("READY", "PICKED_UP", "DELIVERED", "PLACED")) assertThat(status(id, w.restaurant(), s).status()).isEqualTo(409);
        assertThat(status(id, w.restaurant(), "BURNT").status()).isEqualTo(400);
        assertThat(status(id, w.restaurant(), "ACCEPTED").code()).isEqualTo("PAYMENT_REQUIRED");
        assertThat(webhook(event("evt_" + id, id, order.path("total"))).body().path("outcome").asText()).isEqualTo("PAID");
        assertThat(status(id, w.customer(0), "ACCEPTED").status()).isEqualTo(403);
        assertThat(status(id, w.restaurant(), "ACCEPTED").status()).isEqualTo(200);
        assertThat(status(id, w.restaurant(), "ACCEPTED").code()).isEqualTo("ILLEGAL_TRANSITION");
        assertThat(status(id, w.restaurant(), "READY").status()).isEqualTo(200);
        assertThat(status(id, w.customer(0), "CANCELLED").status()).isEqualTo(403);

        ping(w.rider(0), w.lat(), w.lng());
        String offer = awaitOffer(w.rider(0)).path("offer_id").asText();
        assertThat(status(id, w.rider(0), "PICKED_UP").code()).isEqualTo("NO_RIDER_ASSIGNED");
        assertThat(accept(w.rider(0), offer).status()).isEqualTo(200);
        assertThat(status(id, w.rider(0), "DELIVERED").code()).isEqualTo("ILLEGAL_TRANSITION");
        assertThat(status(id, w.rider(0), "PICKED_UP").status()).isEqualTo(200);
        assertThat(status(id, w.rider(0), "DELIVERED").status()).isEqualTo(200);
        assertThat(status(id, w.rider(0), "DELIVERED").status()).isEqualTo(409);
        assertThat(get("/api/riders/" + w.rider(0).id(), w.rider(0).token()).body().path("active_load").asInt()).isZero();
    }

    @Test
    void cancellingAPaidOrderAsksForARefund() {
        World w = world(0, 1, 2);
        var order = place(w, 0);
        String id = order.path("id").asText();
        webhook(event("evt_" + id, id, order.path("total")));
        var cancelled = status(id, w.customer(0), "CANCELLED");
        assertThat(cancelled.body().path("status").asText()).isEqualTo("CANCELLED");
        assertThat(cancelled.body().path("payment_status").asText()).isEqualTo("REFUND_PENDING");
        assertThat(status(id, w.restaurant(), "ACCEPTED").status()).isEqualTo(409);
    }

    @Test
    void openApiIsServed() {
        var spec = get("/openapi.json", null);
        assertThat(spec.body().path("paths").has("/api/orders")).isTrue();
        assertThat(spec.body().path("components").path("schemas").path("CreateOrderRequest").path("properties").has("restaurant_id")).isTrue();
        assertThat(send(request("/docs", null).method("HEAD", java.net.http.HttpRequest.BodyPublishers.noBody()).build()).status()).isIn(200, 302);
    }
}
