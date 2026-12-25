package com.tomato.live.tracking;

import com.tomato.live.common.Geo;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import com.tomato.live.rider.RiderLocationStore;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

@Service
public class TrackingService {
    /** Everything needed to recompute an ETA when the rider moves, without touching the database. */
    public record Context(Order order, String riderName, List<Order> riderOrders, int prepMinutes) {}

    public record RiderPosition(UUID id, String name, Double lat, Double lng, Instant updatedAt, boolean online) {}

    /** The full tracking state. Every SSE event carries one, so a client never has to merge partial updates.
     *  riderId, latitude, longitude and eta (minutes) repeat the nested values for clients that want a flat payload. */
    public record View(UUID orderId, OrderStatus status, PaymentStatus paymentStatus, int version, RiderPosition rider,
                       Geo.Point pickup, Geo.Point drop, Integer etaSeconds, Integer etaMinutes, Instant etaAt,
                       Instant promisedAt, boolean late, Instant at,
                       UUID riderId, Double latitude, Double longitude, Integer eta) {}

    private final OrderRepository orders;
    private final RiderLocationStore locations;
    private final EtaService eta;
    private final JdbcClient db;

    public TrackingService(OrderRepository orders, RiderLocationStore locations, EtaService eta, JdbcClient db) {
        this.orders = orders;
        this.locations = locations;
        this.eta = eta;
        this.db = db;
    }

    public View load(Order order) {
        Context context = context(order);
        return view(context, position(context));
    }

    public Context context(UUID orderId) { return context(orders.get(orderId)); }

    private Context context(Order order) {
        int prep = db.sql("select prep_minutes from restaurants where id = ?").param(order.restaurantId()).query(Integer.class).single();
        if (order.riderId() == null) return new Context(order, null, List.of(), prep);
        String name = db.sql("select name from users where id = ?").param(order.riderId()).query(String.class).single();
        return new Context(order, name, order.status().isFinal() ? List.of() : orders.liveForRider(order.riderId()), prep);
    }

    public RiderLocationStore.Position position(Context context) {
        UUID rider = context.order().riderId();
        // Once the order is over, where the rider goes next is not the customer's business.
        return rider == null || context.order().status().isFinal() ? null : locations.last(rider).orElse(null);
    }

    public View view(Context c, RiderLocationStore.Position p) {
        Order o = c.order();
        Instant now = Instant.now();
        Integer seconds = eta.seconds(o, c.riderOrders(), p == null ? null : p.point(), c.prepMinutes(), now);
        Instant etaAt = seconds == null ? null : now.plusSeconds(seconds);
        boolean late = switch (o.status()) {
            case DELIVERED -> o.deliveredAt().isAfter(o.promisedAt());
            case CANCELLED -> false;
            default -> etaAt.isAfter(o.promisedAt().plus(Duration.ofMinutes(1)));
        };
        RiderPosition rider = o.riderId() == null ? null : new RiderPosition(o.riderId(), c.riderName(), p == null ? null : p.lat(),
                p == null ? null : p.lng(), p == null ? null : p.updatedAt(), p != null && p.online());
        Integer minutes = seconds == null ? null : (int) Math.ceil(seconds / 60.0);
        return new View(o.id(), o.status(), o.paymentStatus(), o.version(), rider, o.pickup(), o.drop(), seconds,
                minutes, etaAt, o.promisedAt(), late, now,
                o.riderId(), p == null ? null : p.lat(), p == null ? null : p.lng(), minutes);
    }
}
