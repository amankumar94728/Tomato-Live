package com.tomato.live;

import static org.assertj.core.api.Assertions.assertThat;

import com.tomato.live.common.Geo;
import com.tomato.live.rider.RiderLocationStore;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

class DispatchRaceTest extends ApiTest {
    @Autowired RiderLocationStore locations;
    @Autowired StringRedisTemplate redis;

    @Test
    void nearestRiderIsAskedFirstThenTheNext() {
        World w = world(3, 1, 2);
        ping(w.rider(0), w.lat() + 0.02, w.lng());
        ping(w.rider(1), w.lat() + 0.005, w.lng());
        ping(w.rider(2), w.lat() + 3, w.lng()); // far outside the radius
        String order = ready(w, 0);
        var first = awaitOffer(w.rider(1));
        assertThat(first.path("order_id").asText()).isEqualTo(order);
        assertThat(offers(w.rider(0))).isEmpty();

        // Rider 1 stays silent, so after the window the offer moves on.
        assertThat(awaitOffer(w.rider(0)).path("order_id").asText()).isEqualTo(order);
        var late = accept(w.rider(1), first.path("offer_id").asText());
        assertThat(late.status()).isEqualTo(409);
        assertThat(late.code()).isEqualTo("OFFER_EXPIRED");
        assertThat(accept(w.rider(0), offers(w.rider(0)).get(0).path("offer_id").asText()).status()).isEqualTo(200);
        assertThat(get("/api/orders/" + order, w.customer(0).token()).body().path("rider_id").asText()).isEqualTo(w.rider(0).id());
        assertThat(offers(w.rider(2))).isEmpty();
    }

    @Test
    void rejectingMovesTheOfferOnImmediately() {
        World w = world(2, 1, 2);
        ping(w.rider(0), w.lat(), w.lng());
        ping(w.rider(1), w.lat() + 0.01, w.lng());
        ready(w, 0);
        String offer = awaitOffer(w.rider(0)).path("offer_id").asText();
        long start = System.nanoTime();
        assertThat(post("/api/riders/" + w.rider(0).id() + "/offers/" + offer + "/reject", w.rider(0).token(), Map.of()).status()).isEqualTo(200);
        awaitOffer(w.rider(1));
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(1500);
        assertThat(accept(w.rider(0), offer).code()).isEqualTo("OFFER_CLOSED");
    }

    @Test
    void anotherRiderCannotTakeAnOffer() {
        World w = world(2, 1, 2);
        ping(w.rider(0), w.lat(), w.lng());
        ready(w, 0);
        String offer = awaitOffer(w.rider(0)).path("offer_id").asText();
        assertThat(accept(w.rider(1), offer).status()).isEqualTo(404);
        assertThat(post("/api/riders/" + w.rider(0).id() + "/offers/" + offer + "/accept", w.rider(1).token(), Map.of()).status()).isEqualTo(403);
        var parallel = IntStream.range(0, 10).parallel().mapToObj(i -> accept(w.rider(0), offer)).toList();
        assertThat(parallel).allMatch(r -> r.status() == 200);
        assertThat(get("/api/riders/" + w.rider(0).id(), w.rider(0).token()).body().path("active_load").asInt()).isEqualTo(1);
    }

    @Test
    void aRiderNeverHoldsMoreThanTheirCapacity() throws Exception {
        World w = world(1, 1, 2);
        ping(w.rider(0), w.lat(), w.lng());
        for (int i = 0; i < 5; i++) ready(w, 0);
        await("both slots offered", () -> offers(w.rider(0)).size() == 2);
        for (var o : offers(w.rider(0))) assertThat(accept(w.rider(0), o.path("offer_id").asText()).status()).isEqualTo(200);
        Thread.sleep(1500); // several dispatch rounds for the three orders left over
        assertThat(offers(w.rider(0))).isEmpty();
    }

    /** 40 riders race for 60 orders while others decline, stay silent, or try to steal offers. */
    @Test
    void raceKeepsEveryOrderSingleAndEveryRiderWithinCapacity() throws Exception {
        int riders = 40, orderCount = 60;
        World w = world(riders, 5, 2);
        for (int i = 0; i < riders; i++) ping(w.rider(i), w.lat() + i * 0.0002, w.lng());
        List<String> ids = IntStream.range(0, orderCount).parallel().mapToObj(i -> ready(w, i % 5)).toList();

        Map<String, Set<String>> winners = new ConcurrentHashMap<>();
        var pool = Executors.newFixedThreadPool(riders);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        for (int i = 0; i < riders; i++) {
            int me = i;
            pool.submit(() -> {
                Party self = w.rider(me), thief = w.rider((me + 1) % riders);
                boolean moody = me % 10 == 0;
                while (System.nanoTime() < deadline && winners.size() < orderCount) {
                    for (var o : offers(self)) {
                        String offer = o.path("offer_id").asText(), order = o.path("order_id").asText();
                        if (moody && Math.random() < 0.5) continue;
                        IntStream.range(0, 3).parallel().forEach(n -> {
                            Party who = n == 2 ? thief : self;
                            if (accept(who, offer).status() == 200) winners.computeIfAbsent(order, k -> ConcurrentHashMap.newKeySet()).add(who.id());
                        });
                    }
                    Thread.sleep(50);
                }
                return null;
            });
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(40, TimeUnit.SECONDS)).isTrue();

        assertThat(winners.keySet()).containsExactlyInAnyOrderElementsOf(ids);
        assertThat(winners.values()).allMatch(s -> s.size() == 1);
        assertThat(winners.values().stream().flatMap(Set::stream).collect(java.util.stream.Collectors.groupingBy(r -> r, java.util.stream.Collectors.counting())).values())
                .allMatch(n -> n <= 2);
        for (int i = 0; i < riders; i++) {
            String id = w.rider(i).id();
            long held = winners.values().stream().filter(s -> s.contains(id)).count();
            assertThat(get("/api/riders/" + id, w.rider(i).token()).body().path("active_load").asLong()).isEqualTo(held);
        }
    }

    @Test
    void silentRidersGoOffline() {
        World w = world(1, 1, 2);
        Party rider = w.rider(0);
        ping(rider, w.lat(), w.lng());
        var here = new Geo.Point(w.lat(), w.lng());
        assertThat(locations.nearest(here, 1000, 10)).hasSize(1);

        // Pretend the last ping was 61 seconds ago.
        redis.opsForZSet().add("riders:seen", rider.id(), System.currentTimeMillis() - 61_000);
        assertThat(locations.nearest(here, 1000, 10)).isEmpty(); // even before the sweeper runs
        ReflectionTestUtils.invokeMethod(locations, "sweepSilentRiders");
        assertThat(redis.opsForZSet().score("riders:geo", rider.id())).isNull();
        assertThat(redis.opsForZSet().score("riders:seen", rider.id())).isNull();

        ping(rider, w.lat(), w.lng());
        assertThat(locations.nearest(here, 1000, 10)).extracting(RiderLocationStore.Nearby::riderId).containsExactly(UUID.fromString(rider.id()));
    }

    @Test
    void sameRouteOrdersAreBatched() {
        World w = world(2, 1, 2);
        ping(w.rider(0), w.lat() + 0.0035, w.lng());
        ready(w, 0);
        accept(w.rider(0), awaitOffer(w.rider(0)).path("offer_id").asText());
        ping(w.rider(1), w.lat() + 0.0025, w.lng()); // slightly closer, but empty
        ready(w, 0);
        assertThat(awaitOffer(w.rider(0)).path("batched").asBoolean()).isTrue();
    }
}
