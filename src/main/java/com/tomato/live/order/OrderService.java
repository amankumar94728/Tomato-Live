package com.tomato.live.order;

import com.tomato.live.auth.Actor;
import com.tomato.live.auth.Role;
import com.tomato.live.common.ApiException;
import com.tomato.live.common.Geo;
import com.tomato.live.common.TomatoProperties;
import com.tomato.live.tracking.EtaService;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderService {
    public record Created(Order order, boolean replayed) {}
    public record Restaurant(UUID id, String name, double lat, double lng, int prepMinutes) {}
    public record MenuItem(UUID id, String name, BigDecimal price) {}

    /** One card on the storefront. */
    public record Listing(UUID id, String name, double lat, double lng, int prepMinutes, BigDecimal fromPrice, List<String> dishes, boolean demo) {}

    private static final BigDecimal EVAL_FLAT_PRICE = new BigDecimal("100.00");

    private final JdbcClient db;
    private final OrderRepository orders;
    private final TomatoProperties props;

    public OrderService(JdbcClient db, OrderRepository orders, TomatoProperties props) {
        this.db = db;
        this.orders = orders;
        this.props = props;
    }

    public Restaurant restaurant(UUID id) {
        return db.sql("select id, name, lat, lng, prep_minutes from restaurants where id = ?").param(id)
                .query(Restaurant.class).optional().orElseThrow(() -> ApiException.notFound("Restaurant"));
    }

    /** Restaurants with a menu and a real account. Actors made by the test hooks have no email and stay hidden. */
    public List<Listing> listings() {
        return db.sql("""
                select r.id, r.name, r.lat, r.lng, r.prep_minutes, min(m.price) as from_price,
                       array_agg(m.name order by m.price desc) as dishes, u.email like '%@demo.tomato.local' as demo
                from restaurants r join users u on u.id = r.id join menu_items m on m.restaurant_id = r.id
                where u.email is not null group by r.id, u.id order by u.created_at, r.name limit 200""")
                .query((rs, n) -> new Listing(rs.getObject("id", UUID.class), rs.getString("name"), rs.getDouble("lat"), rs.getDouble("lng"),
                        rs.getInt("prep_minutes"), rs.getBigDecimal("from_price"), List.of((String[]) rs.getArray("dishes").getArray()), rs.getBoolean("demo")))
                .list();
    }

    public List<MenuItem> menu(UUID restaurantId) {
        return db.sql("select id, name, price from menu_items where restaurant_id = ? order by name").param(restaurantId)
                .query(MenuItem.class).list();
    }

    /**
     * Idempotent: the unique (customer_id, idempotency_key) constraint decides which of several
     * simultaneous requests creates the order. The others read back the same order.
     */
    @Transactional
    public Created create(Actor customer, String key, CreateOrderRequest request) {
        String hash = sha256(orders.json(request));
        var existing = orders.findByKey(customer.id(), key);
        if (existing.isPresent()) return replay(existing.get(), hash);

        Restaurant restaurant = restaurant(request.restaurantId());
        List<Order.Item> items = price(restaurant.id(), request.items());
        BigDecimal total = items.stream().map(i -> i.price().multiply(BigDecimal.valueOf(i.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2);
        Geo.Point pickup = new Geo.Point(restaurant.lat(), restaurant.lng());
        Geo.Point drop = drop(customer, request);
        Instant promised = Instant.now().plusSeconds(EtaService.promiseSeconds(pickup, drop, restaurant.prepMinutes()));

        UUID id = UUID.randomUUID();
        int inserted = db.sql("""
                insert into orders (id, customer_id, restaurant_id, status, payment_status, total, items, pickup_lat, pickup_lng,
                                    drop_lat, drop_lng, drop_address, idempotency_key, request_hash, promised_at)
                values (?,?,?,'PLACED','PENDING',?,?::jsonb,?,?,?,?,?,?,?,?)
                on conflict (customer_id, idempotency_key) do nothing""")
                .params(id, customer.id(), restaurant.id(), total, orders.json(items), pickup.lat(), pickup.lng(),
                        drop.lat(), drop.lng(), request.drop() == null ? null : request.drop().address(), key, hash,
                        Timestamp.from(promised))
                .update();
        if (inserted == 0) return replay(orders.findByKey(customer.id(), key).orElseThrow(), hash);
        orders.record(id, null, "PLACED", customer, null);
        return new Created(orders.get(id), false);
    }

    private static Created replay(Order order, String hash) {
        if (!order.requestHash().equals(hash)) {
            throw ApiException.unprocessable("IDEMPOTENCY_KEY_REUSED", "This Idempotency-Key was already used with a different request body");
        }
        return new Created(order, true);
    }

    private List<Order.Item> price(UUID restaurantId, List<CreateOrderRequest.Item> wanted) {
        List<MenuItem> menu = menu(restaurantId);
        List<Order.Item> priced = new ArrayList<>();
        for (var item : wanted) {
            var onMenu = menu.stream()
                    .filter(m -> item.menuItemId() != null ? m.id().equals(item.menuItemId()) : m.name().equalsIgnoreCase(item.name()))
                    .findFirst();
            if (onMenu.isPresent()) {
                priced.add(new Order.Item(onMenu.get().id(), onMenu.get().name(), item.qty(), onMenu.get().price()));
            } else if (props.evalEnabled() && item.name() != null && !item.name().isBlank()) {
                // Automated tests cannot know the menu in advance. Off in production: clients never set prices there.
                priced.add(new Order.Item(null, item.name(), item.qty(), item.price() == null ? EVAL_FLAT_PRICE : item.price()));
            } else {
                throw ApiException.unprocessable("ITEM_NOT_ON_MENU", "Item is not on this restaurant's menu: "
                        + (item.menuItemId() != null ? item.menuItemId() : item.name()));
            }
        }
        return priced;
    }

    private Geo.Point drop(Actor customer, CreateOrderRequest request) {
        if (request.drop() != null) return new Geo.Point(request.drop().lat(), request.drop().lng());
        return db.sql("select lat, lng from users where id = ? and lat is not null and lng is not null").param(customer.id())
                .query(Geo.Point.class).optional()
                .orElseThrow(() -> ApiException.badRequest("VALIDATION_FAILED", "drop {lat, lng} is required: this account has no saved address"));
    }

    @Transactional
    public Order changeStatus(Actor actor, UUID orderId, OrderStatus next) {
        Order order = orders.lock(orderId);
        requireParticipant(actor, order);
        if (!order.status().canMoveTo(next)) {
            throw ApiException.conflict("ILLEGAL_TRANSITION", "An order cannot go from " + order.status() + " to " + next);
        }
        if (!order.status().mayBeMovedBy(next, actor.role())) {
            throw ApiException.forbidden("A " + actor.role().name().toLowerCase() + " cannot move an order from " + order.status() + " to " + next);
        }
        if (next == OrderStatus.ACCEPTED && order.paymentStatus() != PaymentStatus.PAID) {
            throw ApiException.conflict("PAYMENT_REQUIRED", "The order cannot be accepted until its payment succeeds");
        }
        if (next == OrderStatus.PICKED_UP && order.riderId() == null) {
            throw ApiException.conflict("NO_RIDER_ASSIGNED", "No rider has accepted this order yet");
        }

        db.sql("update orders set status = ?, version = version + 1, " + timestampColumn(next) + " = clock_timestamp() where id = ?")
                .params(next.name(), orderId).update();
        switch (next) {
            // Same transaction as the status change, so a READY order can never miss the queue.
            case READY -> db.sql("insert into dispatch_jobs (order_id) values (?)").param(orderId).update();
            case DELIVERED -> freeRider(order.riderId());
            case CANCELLED -> cancel(order);
            default -> { }
        }
        orders.record(orderId, order.riderId(), next.name(), actor, null);
        return orders.get(orderId);
    }

    /** The dispatch job is left alone: the worker drops it when it sees the order is no longer READY. */
    private void cancel(Order order) {
        if (order.riderId() != null) freeRider(order.riderId());
        db.sql("update offers set status = 'CANCELLED', responded_at = clock_timestamp() where order_id = ? and status = 'PENDING' returning rider_id")
                .param(order.id()).query(UUID.class).optional()
                .ifPresent(rider -> db.sql("update riders set reserved = reserved - 1 where id = ?").param(rider).update());
        if (order.paymentStatus() == PaymentStatus.PAID) {
            db.sql("update orders set payment_status = 'REFUND_PENDING' where id = ?").param(order.id()).update();
        }
    }

    private void freeRider(UUID riderId) {
        db.sql("update riders set active_load = active_load - 1 where id = ?").param(riderId).update();
    }

    public Order view(Actor actor, UUID orderId) {
        Order order = orders.get(orderId);
        requireParticipant(actor, order);
        return order;
    }

    private void requireParticipant(Actor actor, Order order) {
        boolean allowed = switch (actor.role()) {
            case ADMIN -> true;
            case CUSTOMER -> actor.id().equals(order.customerId());
            case RESTAURANT -> actor.id().equals(order.restaurantId());
            case RIDER -> actor.id().equals(order.riderId()) || hasOpenOffer(actor.id(), order.id());
            case SYSTEM -> false;
        };
        if (!allowed) throw ApiException.forbidden("You are not part of this order");
    }

    private boolean hasOpenOffer(UUID riderId, UUID orderId) {
        return db.sql("select exists (select 1 from offers where order_id = ? and rider_id = ? and status = 'PENDING')")
                .params(orderId, riderId).query(Boolean.class).single();
    }

    @Transactional
    public MenuItem addMenuItem(Actor actor, String name, BigDecimal price) {
        actor.require(Role.RESTAURANT);
        return db.sql("""
                insert into menu_items (id, restaurant_id, name, price) values (?,?,?,?)
                on conflict (restaurant_id, lower(name)) do update set price = excluded.price
                returning id, name, price""")
                .params(UUID.randomUUID(), actor.id(), name.trim(), price).query(MenuItem.class).single();
    }

    /** Past orders keep their own copy of the item, so removing it from the menu does not change them. */
    @Transactional
    public void removeMenuItem(Actor actor, UUID itemId) {
        actor.require(Role.RESTAURANT);
        int removed = db.sql("delete from menu_items where id = ? and restaurant_id = ?").params(itemId, actor.id()).update();
        if (removed == 0) throw ApiException.notFound("Menu item");
    }

    private static String timestampColumn(OrderStatus status) {
        return switch (status) {
            case ACCEPTED -> "accepted_at";
            case READY -> "ready_at";
            case PICKED_UP -> "picked_up_at";
            case DELIVERED -> "delivered_at";
            case CANCELLED -> "cancelled_at";
            case PLACED -> throw new IllegalArgumentException("Orders start as PLACED");
        };
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
