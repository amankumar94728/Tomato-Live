package com.tomato.live.order;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.live.auth.Actor;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    public record TimelineEntry(String type, String actorRole, String detail, Instant createdAt) {}

    private static final TypeReference<List<Order.Item>> ITEMS = new TypeReference<>() {};

    private final JdbcClient db;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;

    public OrderRepository(JdbcClient db, ObjectMapper mapper, ApplicationEventPublisher events) {
        this.db = db;
        this.mapper = mapper;
        this.events = events;
    }

    public Optional<Order> find(UUID id) {
        return db.sql("select * from orders where id = ?").param(id).query(this::map).optional();
    }

    public Order get(UUID id) { return find(id).orElseThrow(() -> ApiException.notFound("Order")); }

    /** Takes the row lock that serialises every change to an order. Always the first lock in a transaction. */
    public Order lock(UUID id) {
        return db.sql("select * from orders where id = ? for update").param(id).query(this::map).optional()
                .orElseThrow(() -> ApiException.notFound("Order"));
    }

    public Optional<Order> findByKey(UUID customerId, String key) {
        return db.sql("select * from orders where customer_id = ? and idempotency_key = ?").params(customerId, key)
                .query(this::map).optional();
    }

    public List<Order> liveForRider(UUID riderId) {
        return db.sql("select * from orders where rider_id = ? and status in ('READY','PICKED_UP') order by assigned_at")
                .param(riderId).query(this::map).list();
    }

    public List<Order> listFor(Actor actor, int limit) {
        String column = switch (actor.role()) {
            case CUSTOMER -> "customer_id";
            case RESTAURANT -> "restaurant_id";
            case RIDER -> "rider_id";
            default -> null;
        };
        if (column == null) return db.sql("select * from orders order by placed_at desc limit ?").param(limit).query(this::map).list();
        return db.sql("select * from orders where " + column + " = ? order by placed_at desc limit ?")
                .params(actor.id(), limit).query(this::map).list();
    }

    public List<Order> live(int limit) {
        return db.sql("select * from orders where status not in ('DELIVERED','CANCELLED') order by placed_at limit ?")
                .param(limit).query(this::map).list();
    }

    public List<TimelineEntry> timeline(UUID orderId) {
        return db.sql("select type, actor_role, detail, created_at from order_events where order_id = ? order by id")
                .param(orderId)
                .query((rs, n) -> new TimelineEntry(rs.getString(1), rs.getString(2), rs.getString(3), instant(rs, "created_at")))
                .list();
    }

    /** Appends to the audit trail and announces the change once the transaction commits. */
    public void record(UUID orderId, UUID riderId, String type, Actor actor, String detail) {
        db.sql("insert into order_events (order_id, type, actor_role, actor_id, detail) values (?,?,?,?,?)")
                .params(orderId, type, actor.role().name(), actor.id(), detail).update();
        events.publishEvent(new OrderChanged(orderId, riderId, type));
    }

    String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private Order map(ResultSet rs, int row) throws SQLException {
        List<Order.Item> items;
        try {
            items = mapper.readValue(rs.getString("items"), ITEMS);
        } catch (JsonProcessingException e) {
            throw new SQLException("Corrupt items column", e);
        }
        return new Order(uuid(rs, "id"), uuid(rs, "customer_id"), uuid(rs, "restaurant_id"), uuid(rs, "rider_id"),
                OrderStatus.valueOf(rs.getString("status")), PaymentStatus.valueOf(rs.getString("payment_status")),
                rs.getBigDecimal("total"), items,
                new Geo.Point(rs.getDouble("pickup_lat"), rs.getDouble("pickup_lng")),
                new Geo.Point(rs.getDouble("drop_lat"), rs.getDouble("drop_lng")),
                rs.getString("drop_address"), rs.getString("request_hash"), rs.getInt("version"),
                instant(rs, "promised_at"), instant(rs, "placed_at"), instant(rs, "paid_at"), instant(rs, "accepted_at"),
                instant(rs, "ready_at"), instant(rs, "assigned_at"), instant(rs, "picked_up_at"),
                instant(rs, "delivered_at"), instant(rs, "cancelled_at"));
    }

    private static UUID uuid(ResultSet rs, String column) throws SQLException { return rs.getObject(column, UUID.class); }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
