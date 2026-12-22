package com.tomato.live.tracking;

import com.tomato.live.common.Geo;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/**
 * ETA = time left in the kitchen + time to get a rider there + time along the rider's remaining stops.
 * Straight-line distance is scaled by a road factor; swap {@link #travelSeconds} for a routing API to go further.
 */
@Service
public class EtaService {
    static final double ROAD_FACTOR = 1.3;
    static final double METERS_PER_SECOND = 6.1; // about 22 km/h, a scooter in city traffic
    static final int STOP_SECONDS = 90;          // parking and handover at each stop before the last
    static final int ACCEPT_SECONDS = 120;
    static final int FIND_RIDER_SECONDS = 60;
    static final int APPROACH_SECONDS = 240;

    public static long travelSeconds(Geo.Point a, Geo.Point b) { return Math.round(Geo.meters(a, b) * ROAD_FACTOR / METERS_PER_SECOND); }

    /** What we promise when the order is paid: the expected time plus a 20% travel buffer. */
    public static long promiseSeconds(Geo.Point pickup, Geo.Point drop, int prepMinutes) {
        return ACCEPT_SECONDS + prepMinutes * 60L + FIND_RIDER_SECONDS + APPROACH_SECONDS + STOP_SECONDS + Math.round(travelSeconds(pickup, drop) * 1.2);
    }

    /** Seconds until delivery, or null when the order is finished. */
    public Integer seconds(Order order, List<Order> riderOrders, Geo.Point rider, int prepMinutes, Instant now) {
        long lastLeg = STOP_SECONDS + travelSeconds(order.pickup(), order.drop());
        long prep = prepMinutes * 60L;
        long eta = switch (order.status()) {
            case PLACED -> ACCEPT_SECONDS + prep + APPROACH_SECONDS + lastLeg;
            case ACCEPTED -> Math.max(60, prep - Duration.between(order.acceptedAt(), now).toSeconds()) + APPROACH_SECONDS + lastLeg;
            case READY -> order.riderId() == null ? FIND_RIDER_SECONDS + APPROACH_SECONDS + lastLeg
                    : rider == null ? APPROACH_SECONDS + lastLeg : alongRoute(order, riderOrders, rider);
            case PICKED_UP -> rider == null ? travelSeconds(order.pickup(), order.drop()) : alongRoute(order, riderOrders, rider);
            case DELIVERED, CANCELLED -> -1;
        };
        return eta < 0 ? null : (int) eta;
    }

    /** Walks the rider's stops: nearest pickup first until all food is collected, then nearest drop, until our drop. */
    private static long alongRoute(Order target, List<Order> riderOrders, Geo.Point rider) {
        List<Order> pickups = new ArrayList<>(), drops = new ArrayList<>();
        for (Order o : riderOrders) (o.status() == OrderStatus.READY ? pickups : drops).add(o);
        long total = 0;
        Geo.Point at = rider;
        while (!pickups.isEmpty()) {
            Order next = nearest(pickups, at, true);
            total += travelSeconds(at, next.pickup()) + (at.equals(next.pickup()) ? 0 : STOP_SECONDS);
            at = next.pickup();
            pickups.remove(next);
            drops.add(next);
        }
        while (!drops.isEmpty()) {
            Order next = nearest(drops, at, false);
            total += travelSeconds(at, next.drop());
            if (next.id().equals(target.id())) return total;
            total += STOP_SECONDS;
            at = next.drop();
            drops.remove(next);
        }
        return total + travelSeconds(at, target.drop());
    }

    private static Order nearest(List<Order> orders, Geo.Point from, boolean pickup) {
        Order best = null;
        double bestMeters = Double.MAX_VALUE;
        for (Order o : orders) {
            double meters = Geo.meters(from, pickup ? o.pickup() : o.drop());
            if (meters < bestMeters) {
                best = o;
                bestMeters = meters;
            }
        }
        return best;
    }
}
