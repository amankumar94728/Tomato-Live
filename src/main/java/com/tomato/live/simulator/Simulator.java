package com.tomato.live.simulator;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.common.Geo;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Drives a running server over HTTP: moving riders accept, collect and deliver a stream of orders.
 * It judges the server only by its answers: which rider got a 200 for which order, and how many
 * orders each rider was holding at once. Exits with status 1 if any rule was broken.
 *
 * Options: --url (several instances: comma-separated, requests are spread at random), --orders 200, --riders 100, --seconds 30 (time over which orders arrive),
 * --speed 400 (rider metres per second, faster than life so a run stays short), --capacity 2, --lat, --lng
 */
public final class Simulator {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    private final String[] urls;
    private final int orderCount, riderCount, capacity, seconds;
    private final double speed;
    private final Geo.Point center;
    private final String secret = System.getenv().getOrDefault("WEBHOOK_SECRET", "whsec_aiopen_r2_test");

    private final Map<String, Set<String>> winners = new ConcurrentHashMap<>();
    private final Map<String, Long> readyAt = new ConcurrentHashMap<>();
    private final List<Long> assignMillis = new CopyOnWriteArrayList<>();
    private final Set<String> delivered = ConcurrentHashMap.newKeySet();
    private final AtomicInteger overCapacity = new AtomicInteger(), stolen = new AtomicInteger(), errors = new AtomicInteger(),
            pings = new AtomicInteger(), declined = new AtomicInteger(), trackEvents = new AtomicInteger(), placed = new AtomicInteger();
    private volatile boolean running = true;

    private record Reply(int status, JsonNode body) {}
    private record Job(String orderId, Geo.Point pickup, Geo.Point drop, boolean[] collected) {}

    private Simulator(Map<String, String> o) {
        urls = o.getOrDefault("url", "http://localhost:8080").split(",");
        orderCount = Integer.parseInt(o.getOrDefault("orders", "200"));
        riderCount = Integer.parseInt(o.getOrDefault("riders", "100"));
        seconds = Integer.parseInt(o.getOrDefault("seconds", "30"));
        capacity = Integer.parseInt(o.getOrDefault("capacity", "2"));
        speed = Double.parseDouble(o.getOrDefault("speed", "400"));
        center = new Geo.Point(Double.parseDouble(o.getOrDefault("lat", "12.9716")), Double.parseDouble(o.getOrDefault("lng", "77.5946")));
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> options = new java.util.HashMap<>();
        for (int i = 0; i + 1 < args.length; i += 2) options.put(args[i].replaceFirst("^--", ""), args[i + 1]);
        System.exit(new Simulator(options).run() ? 0 : 1);
    }

    private boolean run() throws Exception {
        System.out.printf("Simulating %d orders over %d s with %d riders (capacity %d) against %s%n", orderCount, seconds, riderCount, capacity, String.join(" and ", urls));
        List<JsonNode> restaurants = new ArrayList<>(), customers = new ArrayList<>();
        JsonNode riders = actors(riderCount, 1, 1, center).path("riders");
        for (int i = 0; i < 8; i++) { // spread eight kitchens over the city
            JsonNode a = actors(0, 1, 3, around(center, 2500));
            restaurants.add(a.path("restaurants").get(0));
            a.path("customers").forEach(customers::add);
        }

        ExecutorService riderPool = Executors.newFixedThreadPool(riderCount);
        for (int i = 0; i < riderCount; i++) {
            JsonNode rider = riders.get(i), rival = riders.get((i + 1) % riderCount);
            riderPool.submit(() -> ride(rider, rival));
        }
        Thread.sleep(1000);

        var orderPool = Executors.newScheduledThreadPool(24);
        for (int i = 0; i < orderCount; i++) {
            int n = i;
            orderPool.schedule(() -> cook(restaurants.get(n % restaurants.size()), customers.get(n % customers.size()), n % 10 == 0),
                    (long) (1000.0 * seconds * i / orderCount), TimeUnit.MILLISECONDS);
        }

        long start = System.nanoTime(), limit = TimeUnit.SECONDS.toNanos(seconds + 120L);
        while (delivered.size() + errors.get() < orderCount && System.nanoTime() - start < limit) {
            Thread.sleep(2000);
            System.out.printf("  %3d s   placed %3d   assigned %3d   delivered %3d%n", (System.nanoTime() - start) / 1_000_000_000, placed.get(), winners.size(), delivered.size());
        }
        running = false;
        riderPool.shutdown();
        riderPool.awaitTermination(10, TimeUnit.SECONDS);
        orderPool.shutdownNow();
        return report((System.nanoTime() - start) / 1e9);
    }

    private boolean report(double elapsed) {
        long doubles = winners.values().stream().filter(s -> s.size() > 1).count();
        long[] waits = assignMillis.stream().mapToLong(Long::longValue).sorted().toArray();
        System.out.printf("""

                Result after %.0f s
                  delivered            %d of %d
                  double assignments   %d
                  over capacity        %d
                  stolen offers        %d
                  request errors       %d
                  READY to accepted    p50 %d ms, p95 %d ms, max %d ms
                  offers declined      %d (riders decline 5%% on purpose)
                  location pings       %d
                  tracking events      %d
                """, elapsed, delivered.size(), orderCount, doubles, overCapacity.get(), stolen.get(), errors.get(),
                at(waits, 0.5), at(waits, 0.95), at(waits, 1), declined.get(), pings.get(), trackEvents.get());
        boolean ok = doubles == 0 && overCapacity.get() == 0 && stolen.get() == 0 && errors.get() == 0 && delivered.size() == orderCount;
        System.out.println(ok ? "PASS" : "FAIL");
        return ok;
    }

    /** The life of an order until the food is ready. */
    private void cook(JsonNode restaurant, JsonNode customer, boolean track) {
        try {
            var home = around(new Geo.Point(restaurant.path("lat").asDouble(), restaurant.path("lng").asDouble()), 2500);
            Reply order = call("POST", "/api/orders", customer, Map.of("restaurant_id", restaurant.path("id").asText(),
                    "items", List.of(Map.of("name", "Veg Biryani", "qty", 1)), "drop", Map.of("lat", home.lat(), "lng", home.lng())), "Idempotency-Key", UUID.randomUUID().toString());
            expect(order, 201);
            placed.incrementAndGet();
            String id = order.body().path("id").asText();
            if (track) track(id, customer);
            String event = JSON.writeValueAsString(Map.of("id", "evt_sim_" + UUID.randomUUID(), "type", "payment.succeeded",
                    "data", Map.of("order_id", id, "amount", order.body().path("total"))));
            expect(call("POST", "/api/payments/webhook", null, event, "X-Signature", sign(event)), 200);
            expect(call("POST", "/api/orders/" + id + "/status", restaurant, Map.of("status", "ACCEPTED")), 200);
            readyAt.put(id, System.currentTimeMillis());
            expect(call("POST", "/api/orders/" + id + "/status", restaurant, Map.of("status", "READY")), 200);
        } catch (Exception e) {
            errors.incrementAndGet();
            System.out.println("  order failed: " + e.getMessage());
        }
    }

    private Void ride(JsonNode self, JsonNode rival) throws Exception {
        String me = "/api/riders/" + self.path("id").asText();
        Geo.Point at = around(center, 3000);
        List<Job> jobs = new ArrayList<>();
        Thread.sleep(ThreadLocalRandom.current().nextInt(1000));
        for (int tick = 0; running; tick++) {
            long began = System.currentTimeMillis();
            try {
                if (tick % 5 == 0) { // a ping every 5 seconds, like the real app
                    expect(call("POST", me + "/location", self, Map.of("lat", at.lat(), "lng", at.lng())), 200);
                    pings.incrementAndGet();
                }
                for (JsonNode offer : call("GET", me + "/offers", self, null).body().path("offers")) answer(offer, self, rival, jobs);
                if (jobs.isEmpty()) {
                    at = toward(at, around(at, 200), 10);
                } else {
                    Job job = jobs.stream().filter(j -> !j.collected()[0]).findFirst().orElse(jobs.get(0));
                    Geo.Point target = job.collected()[0] ? job.drop() : job.pickup();
                    at = toward(at, target, speed);
                    if (Geo.meters(at, target) < 5) {
                        String next = job.collected()[0] ? "DELIVERED" : "PICKED_UP";
                        expect(call("POST", "/api/orders/" + job.orderId() + "/status", self, Map.of("status", next)), 200);
                        if (job.collected()[0]) {
                            jobs.remove(job);
                            delivered.add(job.orderId());
                        }
                        job.collected()[0] = true;
                    }
                }
            } catch (Exception e) {
                errors.incrementAndGet();
                System.out.println("  rider error: " + e.getMessage());
            }
            Thread.sleep(Math.max(0, 1000 - (System.currentTimeMillis() - began)));
        }
        return null;
    }

    private void answer(JsonNode offer, JsonNode self, JsonNode rival, List<Job> jobs) throws Exception {
        String offerId = offer.path("offer_id").asText(), orderId = offer.path("order_id").asText();
        String mine = "/api/riders/" + self.path("id").asText() + "/offers/" + offerId;
        if (ThreadLocalRandom.current().nextInt(100) < 5) {
            call("POST", mine + "/reject", self, Map.of());
            declined.incrementAndGet();
            return;
        }
        // Another rider tries to take the same offer at the same moment. It must never work.
        var theft = HTTP.sendAsync(request("POST", "/api/riders/" + rival.path("id").asText() + "/offers/" + offerId + "/accept", rival, Map.of()), HttpResponse.BodyHandlers.discarding());
        Reply reply = call("POST", mine + "/accept", self, Map.of());
        if (theft.get(20, TimeUnit.SECONDS).statusCode() == 200) {
            stolen.incrementAndGet();
            winners.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(rival.path("id").asText());
        }
        if (reply.status() != 200) return;
        winners.computeIfAbsent(orderId, k -> ConcurrentHashMap.newKeySet()).add(self.path("id").asText());
        assignMillis.add(System.currentTimeMillis() - readyAt.getOrDefault(orderId, System.currentTimeMillis()));
        jobs.add(new Job(orderId, point(offer.path("pickup")), point(offer.path("drop")), new boolean[1]));
        if (jobs.size() > capacity) overCapacity.incrementAndGet();
    }

    private void track(String orderId, JsonNode customer) throws Exception {
        HTTP.sendAsync(request("GET", "/api/orders/" + orderId + "/track", customer, null), HttpResponse.BodyHandlers.ofLines())
                .thenAccept(r -> r.body().filter(l -> l.startsWith("data:")).forEach(l -> trackEvents.incrementAndGet()));
    }

    private JsonNode actors(int riders, int restaurants, int customers, Geo.Point near) throws Exception {
        Reply r = call("POST", "/api/eval/actors", null, Map.of("riders", riders, "restaurants", restaurants, "customers", customers,
                "near", Map.of("lat", near.lat(), "lng", near.lng()), "rider_capacity", capacity));
        if (r.status() == 404) throw new IllegalStateException("The server must run with EVAL_ENABLED=true");
        expect(r, 200);
        return r.body();
    }

    private HttpRequest request(String method, String path, JsonNode who, Object body, String... headers) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(urls[ThreadLocalRandom.current().nextInt(urls.length)].replaceAll("/$", "") + path)).header("Content-Type", "application/json");
        if (!path.endsWith("/track")) b.timeout(Duration.ofSeconds(20));
        if (who != null) b.header("Authorization", "Bearer " + who.path("token").asText());
        if (headers.length > 0) b.headers(headers);
        String text = body == null ? "" : body instanceof String s ? s : JSON.writeValueAsString(body);
        return b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(text)).build();
    }

    private Reply call(String method, String path, JsonNode who, Object body, String... headers) throws Exception {
        var r = HTTP.send(request(method, path, who, body, headers), HttpResponse.BodyHandlers.ofString());
        return new Reply(r.statusCode(), r.body().isBlank() ? JSON.nullNode() : JSON.readTree(r.body()));
    }

    private static void expect(Reply reply, int status) {
        if (reply.status() != status) throw new IllegalStateException("expected " + status + " but got " + reply.status() + " " + reply.body());
    }

    private String sign(String body) throws Exception {
        long t = System.currentTimeMillis() / 1000;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal((t + "." + body).getBytes(StandardCharsets.UTF_8)));
    }

    private static Geo.Point point(JsonNode n) { return new Geo.Point(n.path("lat").asDouble(), n.path("lng").asDouble()); }

    private static Geo.Point around(Geo.Point p, double meters) {
        double angle = ThreadLocalRandom.current().nextDouble(2 * Math.PI), r = meters * Math.sqrt(ThreadLocalRandom.current().nextDouble()) / 111_000;
        return new Geo.Point(p.lat() + r * Math.sin(angle), p.lng() + r * Math.cos(angle) / Math.cos(Math.toRadians(p.lat())));
    }

    private static Geo.Point toward(Geo.Point a, Geo.Point b, double meters) {
        double distance = Geo.meters(a, b);
        if (distance <= meters) return b;
        double f = meters / distance;
        return new Geo.Point(a.lat() + (b.lat() - a.lat()) * f, a.lng() + (b.lng() - a.lng()) * f);
    }

    private static long at(long[] sorted, double q) { return sorted.length == 0 ? 0 : sorted[(int) Math.min(sorted.length - 1, Math.floor(q * sorted.length))]; }
}
