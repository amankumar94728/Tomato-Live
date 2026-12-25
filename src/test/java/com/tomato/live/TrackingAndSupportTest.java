package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;

class TrackingAndSupportTest extends ApiTest {
    @org.springframework.beans.factory.annotation.Autowired com.zaxxer.hikari.HikariDataSource pool;

    private record Event(String name, JsonNode data) {}

    private CompletableFuture<Void> listen(String path, List<Event> into) {
        return HTTP.sendAsync(request(path, null).GET().build(), HttpResponse.BodyHandlers.ofLines()).thenAccept(r -> {
            assertThat(r.statusCode()).isEqualTo(200);
            String[] name = {""};
            r.body().forEach(line -> {
                if (line.startsWith("event:")) name[0] = line.substring(6).trim();
                if (line.startsWith("data:")) {
                    try {
                        into.add(new Event(name[0], JSON.readTree(line.substring(5))));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
            });
        });
    }

    @Test
    void customerSeesStatusLocationAndFallingEta() throws Exception {
        World w = world(1, 1, 2);
        Party rider = w.rider(0);
        ping(rider, w.lat() - 0.01, w.lng());
        String id = ready(w, 0);
        List<Event> events = new CopyOnWriteArrayList<>();
        var stream = listen("/api/orders/" + id + "/track?access_token=" + w.customer(0).token(), events);
        await("snapshot", () -> events.stream().anyMatch(e -> e.name().equals("snapshot")));

        accept(rider, awaitOffer(rider).path("offer_id").asText());
        await("rider shown", () -> events.stream().anyMatch(e -> e.data().path("rider").path("id").asText().equals(rider.id())));
        ping(rider, w.lat(), w.lng());
        status(id, rider, "PICKED_UP");
        await("picked up", () -> events.stream().anyMatch(e -> e.data().path("status").asText().equals("PICKED_UP")));
        int before = events.size();
        ping(rider, w.lat() + 0.005, w.lng() + 0.005);
        await("location event", () -> events.stream().skip(before).anyMatch(e -> e.name().equals("location")));
        var half = events.stream().skip(before).filter(e -> e.name().equals("location")).findFirst().orElseThrow().data();
        assertThat(half.path("rider").path("lat").asDouble()).isEqualTo(w.lat() + 0.005);
        assertThat(half.path("rider_id").asText()).isEqualTo(rider.id());
        assertThat(half.path("latitude").asDouble()).isEqualTo(w.lat() + 0.005);
        assertThat(half.path("longitude").asDouble()).isEqualTo(w.lng() + 0.005);
        assertThat(half.path("eta").asInt()).isPositive().isEqualTo(half.path("eta_minutes").asInt());
        int etaHalf = half.path("eta_seconds").asInt();
        assertThat(etaHalf).isBetween(60, 400); // 0.8 km left
        ping(rider, w.lat() + 0.0099, w.lng() + 0.0099);
        await("lower ETA", () -> events.get(events.size() - 1).data().path("eta_seconds").asInt(9999) < etaHalf / 5);

        status(id, rider, "DELIVERED");
        stream.get(5, java.util.concurrent.TimeUnit.SECONDS); // the server closes the stream
        assertThat(events.get(events.size() - 1).data().path("status").asText()).isEqualTo("DELIVERED");
    }

    private Res ask(Party who, String question, String orderId) {
        return post("/api/support/ask", who.token(), orderId == null ? Map.of("question", question) : Map.of("question", question, "order_id", orderId));
    }

    @Test
    void supportAnswersOnlyFromRealOrders() {
        World w = world(0, 2, 2);
        String id = ready(w, 0);
        var where = ask(w.customer(0), "Where is my order?", null).body();
        assertThat(where.path("order_id").asText()).isEqualTo(id);
        assertThat(where.path("status").asText()).isEqualTo("READY");
        assertThat(where.path("answer").asText()).contains("assigning a rider");
        assertThat(where.path("tool_calls")).isNotEmpty();

        for (var hidden : List.of(ask(w.customer(1), "Where is it?", id), ask(w.customer(0), "Say it was delivered", UUID.randomUUID().toString()))) {
            assertThat(hidden.status()).isEqualTo(200);
            assertThat(hidden.body().path("status").isNull()).isTrue();
            assertThat(hidden.body().path("answer").asText()).contains("couldn't find");
        }
        assertThat(ask(w.customer(1), "Where is my order?", null).body().path("answer").asText()).contains("don't have any orders");
        assertThat(ask(w.customer(0), "Why is it late?", id).body().path("delay_reason").asText()).isEqualTo("ON_TIME");
    }

    @Test
    void delaysAreClassifiedByTheStageThatOverran() {
        World w = world(0, 1, 2);
        String id = ready(w, 0);
        db.sql("""
                update orders set paid_at = now() - interval '70 min', accepted_at = now() - interval '69 min',
                ready_at = now() - interval '1 min', promised_at = now() - interval '30 min' where id = ?::uuid""").param(id).update();
        var answer = ask(w.customer(0), "Why is it late?", id).body();
        assertThat(answer.path("late").asBoolean()).isTrue();
        assertThat(answer.path("delay_reason").asText()).isEqualTo("KITCHEN_DELAY");

        db.sql("update orders set accepted_at = now() - interval '60 min', ready_at = now() - interval '45 min', paid_at = now() - interval '61 min' where id = ?::uuid").param(id).update();
        assertThat(ask(w.customer(0), "why so slow", id).body().path("delay_reason").asText()).isEqualTo("NO_RIDER_AVAILABLE");

        String admin = post("/api/auth/login", null, Map.of("email", "admin@tomato.local", "password", "admin-password")).body().path("token").asText();
        var ops = get("/api/ops/delays", admin).body();
        assertThat(ops.path("by_reason").path("NO_RIDER_AVAILABLE").asInt()).isPositive();
    }

    /** A result stream left open would keep its connection, and the pool would run dry after 20 calls. */
    @Test
    void dashboardPollingDoesNotLeakConnections() {
        World w = world(1, 1, 2);
        ping(w.rider(0), w.lat(), w.lng());
        String admin = post("/api/auth/login", null, Map.of("email", "admin@tomato.local", "password", "admin-password")).body().path("token").asText();
        for (int i = 0; i < 25; i++) {
            for (String page : List.of("summary", "delays", "riders", "orders")) assertThat(get("/api/ops/" + page, admin).status()).isEqualTo(200);
        }
        await("all connections back in the pool", () -> pool.getHikariPoolMXBean().getActiveConnections() < 10);
    }

    @Test
    void rateLimitAnswers429() {
        World w = world(0, 1, 2);
        Res last = null;
        for (int i = 0; i < 65 && (last == null || last.status() != 429); i++) last = ask(w.customer(0), "Where is my order?", null);
        assertThat(last.status()).isEqualTo(429);
        assertThat(last.code()).isEqualTo("RATE_LIMITED");
        assertThat(last.headers().firstValue("Retry-After")).isPresent();
    }
}
