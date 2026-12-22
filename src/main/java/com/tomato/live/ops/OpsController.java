package com.tomato.live.ops;

import com.tomato.live.common.Geo;
import com.tomato.live.dispatch.SurgeService;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.RiderLocationStore;
import com.tomato.live.support.DelayAnalyzer;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/ops")
@Tag(name = "Operations (admin)")
public class OpsController {
    public record Summary(Map<String, Integer> ordersByStatus, int ridersOnline, SurgeService.Surge surge,
                          Double medianAssignSeconds, int offersLastHour, int offersMissedLastHour, Integrity integrity) {}
    /** All zero unless something is badly wrong. */
    public record Integrity(int ordersWithTwoRiders, int ridersOverCapacity, int ridersWithWrongLoad) {}
    public record Delay(UUID orderId, OrderStatus status, DelayAnalyzer.Reason reason, long lateBySeconds, List<DelayAnalyzer.Stage> stages) {}
    public record Delays(Map<DelayAnalyzer.Reason, Integer> byReason, List<Delay> orders) {}
    public record LiveRider(UUID id, String name, int capacity, int activeLoad, int pendingOffers, double lat, double lng) {}
    public record LiveOrder(UUID id, OrderStatus status, UUID riderId, Geo.Point pickup, Geo.Point drop) {}
    private record Row(UUID id, String name, int capacity, int activeLoad, int reserved) {}

    private final JdbcClient db;
    private final RiderLocationStore locations;
    private final OrderRepository orders;
    private final DelayAnalyzer delays;

    public OpsController(JdbcClient db, RiderLocationStore locations, OrderRepository orders, DelayAnalyzer delays) {
        this.db = db;
        this.locations = locations;
        this.orders = orders;
        this.delays = delays;
    }

    @GetMapping("/summary")
    @Operation(summary = "Order counts, online riders, surge level, dispatch speed and integrity checks")
    public Summary summary() {
        Map<String, Integer> counts = db.sql("select status, count(*)::int as n from orders group by status")
                .query((rs, i) -> Map.entry(rs.getString(1), rs.getInt(2))).list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<UUID> online = locations.online();
        int slots = online.isEmpty() ? 0 : db.sql("select coalesce(sum(capacity - active_load - reserved), 0)::int from riders where id in (:ids)")
                .param("ids", online).query(Integer.class).single();
        int waiting = count("select count(*) from orders where status = 'READY' and rider_id is null");
        Double median = db.sql("""
                select percentile_cont(0.5) within group (order by extract(epoch from assigned_at - ready_at))
                from orders where assigned_at > now() - interval '1 hour'""").query(Double.class).optional().orElse(null);
        return new Summary(counts, online.size(), SurgeService.assess(waiting, slots), median,
                count("select count(*) from offers where created_at > now() - interval '1 hour'"),
                count("select count(*) from offers where status in ('EXPIRED','REJECTED') and created_at > now() - interval '1 hour'"), integrity());
    }

    private Integrity integrity() {
        return new Integrity(
                count("select count(*) from (select order_id from offers where status = 'ACCEPTED' group by order_id having count(distinct rider_id) > 1) x"),
                count("select count(*) from riders where active_load + reserved > capacity"),
                count("""
                        select count(*) from riders r where active_load <>
                        (select count(*) from orders o where o.rider_id = r.id and o.status in ('READY','PICKED_UP'))"""));
    }

    @GetMapping("/delays")
    @Operation(summary = "Live orders that are running late, classified by cause")
    public Delays delays() {
        Map<DelayAnalyzer.Reason, Integer> byReason = new EnumMap<>(DelayAnalyzer.Reason.class);
        List<Delay> late = orders.live(200).stream().filter(o -> o.paidAt() != null).map(o -> {
            var d = delays.diagnose(o);
            return d.late() ? new Delay(o.id(), o.status(), d.reason(), d.lateBySeconds(), d.stages()) : null;
        }).filter(java.util.Objects::nonNull).toList();
        late.forEach(d -> byReason.merge(d.reason(), 1, Integer::sum));
        return new Delays(byReason, late);
    }

    @GetMapping("/riders")
    @Operation(summary = "Online riders with position and load")
    public List<LiveRider> riders() {
        List<UUID> online = locations.online();
        if (online.isEmpty()) return List.of();
        var positions = locations.lastOf(online);
        return db.sql("select r.id, u.name, r.capacity, r.active_load, r.reserved from riders r join users u on u.id = r.id where r.id in (:ids)")
                .param("ids", online).query(Row.class).list().stream().filter(r -> positions.containsKey(r.id()))
                .map(r -> new LiveRider(r.id(), r.name(), r.capacity(), r.activeLoad(), r.reserved(), positions.get(r.id()).lat(), positions.get(r.id()).lng()))
                .toList();
    }

    @GetMapping("/orders")
    @Operation(summary = "Live orders for the map")
    public List<LiveOrder> liveOrders() {
        return orders.live(500).stream().map(o -> new LiveOrder(o.id(), o.status(), o.riderId(), o.pickup(), o.drop())).toList();
    }

    private int count(String sql) { return db.sql(sql).query(Integer.class).single(); }
}
