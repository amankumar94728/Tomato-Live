package com.tomato.live.dispatch;

import com.tomato.live.auth.Actor;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** The rider's side of dispatch. Lock order is always order row first, then one rider row. */
@Service
public class OfferService {
    public record OfferView(UUID offerId, UUID orderId, Instant expiresAt, int distanceMeters, boolean batched, Geo.Point pickup, Geo.Point drop) {}
    public record Accepted(UUID offerId, UUID orderId, UUID riderId, String status, OrderStatus orderStatus) {}
    record Offer(UUID id, UUID orderId, UUID riderId, String status, boolean expired) {}

    private final JdbcClient db;
    private final OrderRepository orders;
    private final TransactionTemplate tx;
    private final DispatchQueue queue;

    public OfferService(JdbcClient db, OrderRepository orders, TransactionTemplate tx, DispatchQueue queue) {
        this.db = db;
        this.orders = orders;
        this.tx = tx;
        this.queue = queue;
    }

    public List<OfferView> open(UUID riderId) {
        return db.sql("""
                select o.id, o.order_id, o.expires_at, o.distance_m, o.batched, r.pickup_lat, r.pickup_lng, r.drop_lat, r.drop_lng
                from offers o join orders r on r.id = o.order_id
                where o.rider_id = ? and o.status = 'PENDING' and o.expires_at > clock_timestamp() order by o.created_at""")
                .param(riderId).query(OfferService::view).list();
    }

    /**
     * An accept wins only if, while holding the order lock, the offer is still pending, still inside
     * its window by the database clock, and the order is READY with no rider.
     */
    public Accepted accept(Actor rider, UUID offerId) {
        return tx.execute(t -> {
            Order order = orders.lock(find(offerId, rider.id()).orderId());
            Offer offer = find(offerId, rider.id()); // re-read under the lock
            if (offer.status().equals("ACCEPTED")) return new Accepted(offerId, order.id(), rider.id(), "ACCEPTED", order.status());
            requireOpen(offer);
            if (order.status() != OrderStatus.READY || order.riderId() != null) {
                throw ApiException.conflict("ORDER_UNAVAILABLE", "This order is no longer available");
            }
            // Conditional on its own as well: assigns only while the order is still READY and has no rider.
            int assigned = db.sql("update orders set rider_id = ?, assigned_at = clock_timestamp(), version = version + 1 where id = ? and status = 'READY' and rider_id is null")
                    .params(rider.id(), order.id()).update();
            if (assigned != 1) throw ApiException.conflict("ORDER_UNAVAILABLE", "This order is no longer available");
            db.sql("update offers set status = 'ACCEPTED', responded_at = clock_timestamp() where id = ?").param(offerId).update();
            // The slot was reserved when the offer was made, so accepting can never exceed capacity.
            db.sql("update riders set reserved = reserved - 1, active_load = active_load + 1 where id = ?").param(rider.id()).update();
            orders.record(order.id(), rider.id(), "ASSIGNED", rider, null);
            return new Accepted(offerId, order.id(), rider.id(), "ACCEPTED", order.status());
        });
    }

    public void reject(Actor rider, UUID offerId) {
        UUID orderId = tx.execute(t -> {
            Order order = orders.lock(find(offerId, rider.id()).orderId());
            Offer offer = find(offerId, rider.id());
            if (offer.status().equals("REJECTED")) return order.id();
            requireOpen(offer);
            close(offer, "REJECTED", rider);
            return order.id();
        });
        // Separate transaction: the worker locks job then order, so touching the job while holding the order could deadlock.
        queue.runNow(orderId);
    }

    /** Ends a pending offer and gives the reserved slot back. The caller holds the order lock. */
    void close(Offer offer, String status, Actor by) {
        db.sql("update offers set status = ?, responded_at = clock_timestamp() where id = ? and status = 'PENDING'").params(status, offer.id()).update();
        db.sql("update riders set reserved = reserved - 1 where id = ?").param(offer.riderId()).update();
        orders.record(offer.orderId(), offer.riderId(), "OFFER_" + status, by, null);
    }

    private Offer find(UUID offerId, UUID riderId) {
        // Another rider's offer looks exactly like one that does not exist.
        return db.sql("select id, order_id, rider_id, status, expires_at <= clock_timestamp() as expired from offers where id = ? and rider_id = ?")
                .params(offerId, riderId).query(Offer.class).optional().orElseThrow(() -> ApiException.notFound("Offer"));
    }

    private static void requireOpen(Offer offer) {
        if (offer.status().equals("EXPIRED") || (offer.status().equals("PENDING") && offer.expired())) {
            throw ApiException.conflict("OFFER_EXPIRED", "This offer has timed out and moved to the next rider");
        }
        if (!offer.status().equals("PENDING")) throw ApiException.conflict("OFFER_CLOSED", "This offer is already " + offer.status().toLowerCase());
    }

    private static OfferView view(ResultSet rs, int row) throws SQLException {
        return new OfferView(rs.getObject("id", UUID.class), rs.getObject("order_id", UUID.class), rs.getTimestamp("expires_at").toInstant(),
                rs.getInt("distance_m"), rs.getBoolean("batched"), new Geo.Point(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                new Geo.Point(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")));
    }
}
