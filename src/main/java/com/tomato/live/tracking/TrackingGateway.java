package com.tomato.live.tracking;

import com.tomato.live.common.ApiException;
import com.tomato.live.order.OrderChanged;
import com.tomato.live.rider.RiderLocationStore;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Pushes tracking updates over SSE. Changes travel through Redis pub/sub, so it does not matter which
 * instance took the rider's ping and which one holds the customer's connection.
 */
@Component
public class TrackingGateway {
    private static final Logger log = LoggerFactory.getLogger(TrackingGateway.class);
    static final String ORDER_CHANNEL = "tomato:order-changed";
    private static final int MAX_STREAMS_PER_ORDER = 20;

    /** All local viewers of one order. Its monitor keeps the events of that order in sequence. */
    private static final class Tracker {
        final List<SseEmitter> viewers = new CopyOnWriteArrayList<>();
        TrackingService.Context context;
    }

    private final Map<UUID, Tracker> trackers = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> ordersByRider = new ConcurrentHashMap<>();
    private final ExecutorService sender = Executors.newFixedThreadPool(8, r -> new Thread(r, "tracking"));
    private final TrackingService tracking;
    private final RiderLocationStore locations;
    private final StringRedisTemplate redis;

    public TrackingGateway(TrackingService tracking, RiderLocationStore locations, StringRedisTemplate redis) {
        this.tracking = tracking;
        this.locations = locations;
        this.redis = redis;
    }

    public SseEmitter subscribe(UUID orderId) {
        SseEmitter emitter = new SseEmitter(0L); // no timeout: the periodic event finds dead connections
        Tracker tracker = trackers.compute(orderId, (id, existing) -> {
            Tracker t = existing == null ? new Tracker() : existing;
            if (t.viewers.size() >= MAX_STREAMS_PER_ORDER) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_STREAMS", "Too many open streams for this order");
            }
            t.viewers.add(emitter);
            return t;
        });
        Runnable leave = () -> leave(orderId, emitter);
        emitter.onCompletion(leave);
        emitter.onTimeout(leave);
        emitter.onError(e -> leave.run());
        // Registered before reading, so a change that lands in between is still delivered afterwards.
        refresh(orderId, tracker, "snapshot", List.of(emitter));
        return emitter;
    }

    private void leave(UUID orderId, SseEmitter emitter) {
        trackers.computeIfPresent(orderId, (id, t) -> {
            t.viewers.remove(emitter);
            return t.viewers.isEmpty() ? null : t;
        });
    }

    /** Reloads the order from the database and sends it. */
    private void refresh(UUID orderId, Tracker tracker, String event, List<SseEmitter> to) {
        synchronized (tracker) {
            tracker.context = tracking.context(orderId);
            UUID rider = tracker.context.order().riderId();
            boolean over = tracker.context.order().status().isFinal();
            if (rider != null && !over) ordersByRider.computeIfAbsent(rider, r -> ConcurrentHashMap.newKeySet()).add(orderId);
            send(orderId, to, event, tracking.view(tracker.context, tracking.position(tracker.context)));
            if (over) to.forEach(SseEmitter::complete);
        }
    }

    private void send(UUID orderId, List<SseEmitter> to, String event, TrackingService.View view) {
        for (SseEmitter emitter : to) {
            try {
                emitter.send(SseEmitter.event().name(event).id(view.version() + "-" + view.at().toEpochMilli()).data(view, MediaType.APPLICATION_JSON));
            } catch (IOException | IllegalStateException e) { // viewer has gone
                leave(orderId, emitter);
            }
        }
    }

    // --- publishing -------------------------------------------------------

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void publish(OrderChanged change) {
        try {
            redis.convertAndSend(ORDER_CHANNEL, change.orderId() + "," + (change.riderId() == null ? "" : change.riderId()));
        } catch (DataAccessException e) {
            log.warn("Could not publish a change; viewers catch up on the next periodic refresh: {}", e.getMessage());
        }
    }

    // --- receiving --------------------------------------------------------

    void onOrderChanged(String message) {
        String[] parts = message.split(",", -1);
        UUID changed = UUID.fromString(parts[0]);
        refreshLater(changed, "status");
        // A change to one order of a batch shifts the ETA of the rider's other orders.
        if (!parts[1].isEmpty()) {
            for (UUID other : ordersByRider.getOrDefault(UUID.fromString(parts[1]), Set.of())) {
                if (!other.equals(changed)) refreshLater(other, "eta");
            }
        }
    }

    private void refreshLater(UUID orderId, String event) {
        Tracker tracker = trackers.get(orderId);
        if (tracker != null) run(() -> refresh(orderId, tracker, event, tracker.viewers));
    }

    void onRiderMoved(String message) {
        var moved = locations.decode(message);
        UUID rider = moved.getKey();
        Set<UUID> orderIds = ordersByRider.get(rider);
        if (orderIds == null) return;
        for (UUID orderId : orderIds) {
            Tracker tracker = trackers.get(orderId);
            if (tracker == null) {
                orderIds.remove(orderId);
                continue;
            }
            run(() -> {
                synchronized (tracker) {
                    if (tracker.context == null || !rider.equals(tracker.context.order().riderId()) || tracker.context.order().status().isFinal()) return;
                    send(orderId, tracker.viewers, "location", tracking.view(tracker.context, moved.getValue()));
                }
            });
        }
        ordersByRider.computeIfPresent(rider, (r, ids) -> ids.isEmpty() ? null : ids);
    }

    /** Keeps ETAs moving between pings, detects closed connections, and repairs any missed pub/sub message. */
    @Scheduled(fixedRate = 10_000)
    void periodicRefresh() { trackers.keySet().forEach(id -> refreshLater(id, "eta")); }

    private void run(Runnable task) {
        sender.execute(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                log.warn("Tracking update failed: {}", e.getMessage());
            }
        });
    }

    @PreDestroy
    void close() {
        trackers.values().forEach(t -> t.viewers.forEach(SseEmitter::complete));
        sender.shutdownNow();
    }

    @Configuration
    static class Subscriptions {
        @Bean
        RedisMessageListenerContainer trackingSubscriptions(RedisConnectionFactory connections, TrackingGateway gateway) {
            var container = new RedisMessageListenerContainer();
            container.setConnectionFactory(connections);
            // One thread per channel keeps a rider's pings in order.
            container.setTaskExecutor(Executors.newFixedThreadPool(2, r -> new Thread(r, "tracking-sub")));
            container.addMessageListener((m, p) -> gateway.onOrderChanged(new String(m.getBody())), new ChannelTopic(ORDER_CHANNEL));
            container.addMessageListener((m, p) -> gateway.onRiderMoved(new String(m.getBody())), new ChannelTopic(RiderLocationStore.CHANNEL));
            return container;
        }
    }
}
