package com.tomato.live.dispatch;

import com.tomato.live.auth.Actor;
import com.tomato.live.common.Geo;
import com.tomato.live.common.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.RiderLocationStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Handles one queue job per call: finds a rider for a READY order, or moves a timed-out offer on. */
@Service
public class Dispatcher {
    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);
    private static final int SEARCH_LIMIT = 300;
    private static final double SAME_ROUTE_METERS = 2_000;

    private record Slots(UUID id, int activeLoad, int free) {}
    private record History(UUID riderId, boolean coolingDown) {}
    private record Carried(UUID riderId, double dropLat, double dropLng) {}
    private record Candidate(UUID riderId, double meters, double cost, boolean batched, boolean triedBefore) {}

    private final JdbcClient db;
    private final TransactionTemplate tx;
    private final DispatchQueue queue;
    private final OrderRepository orders;
    private final OfferService offers;
    private final RiderLocationStore locations;
    private final SurgeService surge;
    private final TomatoProperties.Dispatch config;

    public Dispatcher(JdbcClient db, TransactionTemplate tx, DispatchQueue queue, OrderRepository orders, OfferService offers,
                      RiderLocationStore locations, SurgeService surge, TomatoProperties props) {
        this.db = db;
        this.tx = tx;
        this.queue = queue;
        this.orders = orders;
        this.offers = offers;
        this.locations = locations;
        this.surge = surge;
        this.config = props.dispatch();
    }

    /** Returns false when no job was due. */
    public boolean processNext() {
        UUID[] claimed = new UUID[1];
        try {
            return Boolean.TRUE.equals(tx.execute(t -> {
                var job = queue.claim();
                if (job.isEmpty()) return false;
                claimed[0] = job.get().orderId();
                process(job.get());
                return true;
            }));
        } catch (RuntimeException e) {
            if (claimed[0] == null) throw e;
            // Everything rolled back. Push the job back so one bad order cannot block the rest.
            log.error("Dispatch failed for order {}, will retry", claimed[0], e);
            tx.executeWithoutResult(t -> queue.retryIn(claimed[0], Duration.ofSeconds(2)));
            return true;
        }
    }

    private void process(DispatchQueue.Job job) {
        Order order = orders.lock(job.orderId());
        if (order.status() != OrderStatus.READY || order.riderId() != null) {
            queue.done(order.id()); // assigned or cancelled meanwhile
            return;
        }
        var open = db.sql("select id, order_id, rider_id, status, expires_at <= clock_timestamp() as expired from offers where order_id = ? and status = 'PENDING'")
                .param(order.id()).query(OfferService.Offer.class).optional();
        if (open.isPresent()) {
            if (open.get().expired()) {
                // Release now, re-offer in the next transaction: holding two rider rows at once could deadlock.
                offers.close(open.get(), "EXPIRED", Actor.SYSTEM);
                queue.runNow(order.id());
            } else {
                queue.waitForOffer(order.id(), open.get().id());
            }
            return;
        }
        if (!offerToBest(order, job.attempts())) queue.retryIn(order.id(), Duration.ofSeconds(Math.min(3, 1 + job.attempts())));
    }

    private boolean offerToBest(Order order, int attempts) {
        for (Candidate c : rank(order, attempts)) {
            // The decisive step: reserve a slot only if one is still free. Parallel workers queue on this row.
            int reserved = db.sql("update riders set reserved = reserved + 1 where id = ? and active_load + reserved < capacity").param(c.riderId()).update();
            if (reserved == 0) continue;
            UUID offerId = UUID.randomUUID();
            db.sql("""
                    insert into offers (id, order_id, rider_id, status, distance_m, batched, expires_at)
                    values (?,?,?,'PENDING',?,?, clock_timestamp() + ? * interval '1 millisecond')""")
                    .params(offerId, order.id(), c.riderId(), (int) Math.round(c.meters()), c.batched(), config.offerTtl().toMillis()).update();
            queue.waitForOffer(order.id(), offerId);
            orders.record(order.id(), c.riderId(), "OFFERED", Actor.SYSTEM, Math.round(c.meters()) + " m away" + (c.batched() ? ", batched" : ""));
            return true;
        }
        return false;
    }

    private List<Candidate> rank(Order order, int attempts) {
        var nearby = locations.nearest(order.pickup(), config.maxRadiusMeters(), SEARCH_LIMIT);
        if (nearby.isEmpty()) return List.of();
        List<UUID> ids = nearby.stream().map(RiderLocationStore.Nearby::riderId).toList();
        Map<UUID, Slots> free = db.sql("select id, active_load, capacity - active_load - reserved as free from riders where id in (:ids) and active_load + reserved < capacity")
                .param("ids", ids).query(Slots.class).list().stream().collect(Collectors.toMap(Slots::id, s -> s));
        if (free.isEmpty()) return List.of();

        int slotsInBase = nearby.stream().filter(n -> n.meters() <= config.baseRadiusMeters() && free.containsKey(n.riderId()))
                .mapToInt(n -> free.get(n.riderId()).free()).sum();
        var level = SurgeService.assess(surge.waitingNear(order.pickup(), config.baseRadiusMeters()), slotsInBase).level();
        // The circle grows with demand and with every failed search.
        double radius = Math.min(config.maxRadiusMeters(), config.baseRadiusMeters() * level.radiusFactor * (1 + attempts * 0.5));

        Set<UUID> tried = new HashSet<>();
        Set<UUID> coolingDown = new HashSet<>();
        db.sql("select rider_id, max(responded_at) > clock_timestamp() - ? * interval '1 millisecond' as cooling_down from offers where order_id = ? group by rider_id")
                .params(config.retryCooldown().toMillis(), order.id()).query(History.class).list().stream().forEach(h -> {
                    tried.add(h.riderId());
                    if (h.coolingDown()) coolingDown.add(h.riderId());
                });
        Set<UUID> batchable = batchable(order, free);

        List<Candidate> out = new ArrayList<>();
        for (var n : nearby) {
            if (n.meters() > radius || !free.containsKey(n.riderId()) || coolingDown.contains(n.riderId())) continue;
            boolean batch = batchable.contains(n.riderId());
            out.add(new Candidate(n.riderId(), n.meters(), n.meters() * (batch ? level.batchFactor : 1), batch, tried.contains(n.riderId())));
        }
        // Riders who already passed on this order come last, whatever their distance.
        out.sort(Comparator.comparing(Candidate::triedBefore).thenComparingDouble(Candidate::cost));
        return out;
    }

    /** Riders still waiting at the same restaurant for an order going the same way. */
    private Set<UUID> batchable(Order order, Map<UUID, Slots> free) {
        List<UUID> loaded = free.values().stream().filter(s -> s.activeLoad() > 0).map(Slots::id).toList();
        if (loaded.isEmpty()) return Set.of();
        Map<UUID, Boolean> sameWay = new HashMap<>();
        db.sql("select rider_id, drop_lat, drop_lng from orders where status = 'READY' and restaurant_id = :restaurant and rider_id in (:ids)")
                .param("restaurant", order.restaurantId()).param("ids", loaded).query(Carried.class).list().stream()
                .forEach(c -> sameWay.merge(c.riderId(),
                        Geo.meters(order.drop(), new Geo.Point(c.dropLat(), c.dropLng())) <= SAME_ROUTE_METERS, Boolean::logicalAnd));
        return sameWay.entrySet().stream().filter(Map.Entry::getValue).map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}
