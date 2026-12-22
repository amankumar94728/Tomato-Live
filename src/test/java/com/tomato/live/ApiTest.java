package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Black-box base: every test talks to the running server over HTTP, as the graders do. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"tomato.dispatch.offer-ttl=2s", "tomato.dispatch.retry-cooldown=1s", "tomato.rate-limit-enabled=true", "tomato.ai.api-key="})
abstract class ApiTest {
    static final Map<String, String> INFRA = Infrastructure.start();
    static final AtomicInteger AREA = new AtomicInteger();
    static final ObjectMapper JSON = new ObjectMapper();
    static final HttpClient HTTP = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) { INFRA.forEach((k, v) -> registry.add(k, () -> v)); }

    @LocalServerPort int port;
    @Autowired JdbcClient db;

    record Res(int status, JsonNode body, java.net.http.HttpHeaders headers) {
        String code() { return body.path("error").path("code").asText(); }
    }

    record Party(String id, String token) {}

    record World(JsonNode json, double lat, double lng) {
        Party rider(int i) { return party("riders", i); }
        Party restaurant() { return party("restaurants", 0); }
        Party customer(int i) { return party("customers", i); }
        private Party party(String kind, int i) { return new Party(json.path(kind).get(i).path("id").asText(), json.path(kind).get(i).path("token").asText()); }
    }

    /** Each world is 100+ km from the others, so one test's riders are never offered another's orders. */
    World world(int riders, int customers, int capacity) {
        double lat = -60 + AREA.incrementAndGet(), lng = 77.6;
        Res r = post("/api/eval/actors", null, Map.of("riders", riders, "restaurants", 1, "customers", customers,
                "near", Map.of("lat", lat, "lng", lng), "rider_capacity", capacity));
        assertThat(r.status()).isEqualTo(200);
        return new World(r.body(), lat, lng);
    }

    HttpRequest.Builder request(String path, String token) {
        var b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(20));
        if (token != null) b.header("Authorization", "Bearer " + token);
        return b;
    }

    Res send(HttpRequest request) {
        try {
            var r = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode body = r.body().isBlank() ? JSON.nullNode() : JSON.readTree(r.body());
            return new Res(r.statusCode(), body, r.headers());
        } catch (Exception e) {
            throw new AssertionError(request.uri() + " failed", e);
        }
    }

    Res get(String path, String token) { return send(request(path, token).GET().build()); }

    Res post(String path, String token, Object body, String... headers) {
        try {
            String text = body instanceof String s ? s : JSON.writeValueAsString(body);
            var b = request(path, token).header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(text));
            if (headers.length > 0) b.headers(headers);
            return send(b.build());
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new AssertionError(e);
        }
    }

    Map<String, Object> cart(World w) {
        return Map.of("restaurant_id", w.restaurant().id(), "items", java.util.List.of(Map.of("name", "Masala Dosa", "qty", 2)),
                "drop", Map.of("lat", w.lat() + 0.01, "lng", w.lng() + 0.01));
    }

    JsonNode place(World w, int customer) {
        Res r = post("/api/orders", w.customer(customer).token(), cart(w), "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(r.status()).as(r.body().toString()).isEqualTo(201);
        return r.body();
    }

    static String event(String id, String orderId, Object amount) {
        return "{\"id\":\"" + id + "\",\"type\":\"payment.succeeded\",\"data\":{\"order_id\":\"" + orderId + "\",\"amount\":" + amount + "}}";
    }

    static String sign(String body, long timestamp, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    Res webhook(String body, String signature) { return post("/api/payments/webhook", null, body, "X-Signature", signature); }

    Res webhook(String body) { return webhook(body, sign(body, Instant.now().getEpochSecond(), Infrastructure.WEBHOOK_SECRET)); }

    Res status(String orderId, Party who, String status) { return post("/api/orders/" + orderId + "/status", who.token(), Map.of("status", status)); }

    /** Places, pays, accepts and cooks an order. */
    String ready(World w, int customer) {
        JsonNode order = place(w, customer);
        String id = order.path("id").asText();
        assertThat(webhook(event("evt_" + UUID.randomUUID(), id, order.path("total"))).status()).isEqualTo(200);
        assertThat(status(id, w.restaurant(), "ACCEPTED").status()).isEqualTo(200);
        assertThat(status(id, w.restaurant(), "READY").status()).isEqualTo(200);
        return id;
    }

    void ping(Party rider, double lat, double lng) {
        assertThat(post("/api/riders/" + rider.id() + "/location", rider.token(), Map.of("lat", lat, "lng", lng)).status()).isEqualTo(200);
    }

    JsonNode offers(Party rider) { return get("/api/riders/" + rider.id() + "/offers", rider.token()).body().path("offers"); }

    JsonNode awaitOffer(Party rider) {
        await("an offer for the rider", () -> !offers(rider).isEmpty());
        return offers(rider).get(0);
    }

    Res accept(Party rider, String offerId) { return post("/api/riders/" + rider.id() + "/offers/" + offerId + "/accept", rider.token(), Map.of()); }

    static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        throw new AssertionError("Timed out waiting for " + what);
    }
}
