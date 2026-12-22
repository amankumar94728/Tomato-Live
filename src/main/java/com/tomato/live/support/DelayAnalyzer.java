package com.tomato.live.support;

import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.tracking.EtaService;
import com.tomato.live.tracking.TrackingService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Finds why an order is late by comparing the time spent in each stage with its budget and
 * naming the stage that overran most. Plain rules, so ops can trust and audit every label.
 */
@Service
public class DelayAnalyzer {
    public enum Reason {
        ON_TIME("The order is on schedule"),
        RESTAURANT_SLOW_TO_ACCEPT("The restaurant took longer than usual to accept the order"),
        KITCHEN_DELAY("The kitchen is taking longer than usual to prepare the food"),
        NO_RIDER_AVAILABLE("Finding a free rider nearby is taking longer than usual"),
        RIDER_DECLINES("Riders declined or missed the offer, so assignment took longer than usual"),
        RIDER_LATE_TO_PICKUP("The rider is taking longer than usual to reach the restaurant"),
        RIDER_OFFLINE("The rider's phone has stopped sending its location"),
        SLOW_TRANSIT("The trip to the delivery address is taking longer than usual"),
        LONG_ROUTE("The remaining trip is longer than planned, for example because of another stop on the way");

        public final String explanation;
        Reason(String explanation) { this.explanation = explanation; }
    }

    public record Stage(String name, long actualSeconds, long budgetSeconds, long overrunSeconds) {}
    public record Diagnosis(boolean late, Reason reason, String explanation, long lateBySeconds, int offersMissed, List<Stage> stages) {}

    private final TrackingService tracking;
    private final JdbcClient db;

    public DelayAnalyzer(TrackingService tracking, JdbcClient db) {
        this.tracking = tracking;
        this.db = db;
    }

    public Diagnosis diagnose(Order o) {
        var view = tracking.load(o);
        Instant now = Instant.now();
        int missed = db.sql("select count(*) from offers where order_id = ? and status in ('EXPIRED','REJECTED')").param(o.id()).query(Integer.class).single();
        int prep = db.sql("select prep_minutes from restaurants where id = ?").param(o.restaurantId()).query(Integer.class).single();

        List<Stage> stages = new ArrayList<>();
        stage(stages, "restaurant_accept", o.paidAt(), o.acceptedAt(), 180, o, now);
        stage(stages, "kitchen", o.acceptedAt(), o.readyAt(), prep * 60L, o, now);
        stage(stages, "find_rider", o.readyAt(), o.assignedAt(), 90, o, now);
        stage(stages, "rider_to_restaurant", o.assignedAt(), o.pickedUpAt(), 480, o, now);
        stage(stages, "rider_to_customer", o.pickedUpAt(), o.deliveredAt(), Math.round(EtaService.travelSeconds(o.pickup(), o.drop()) * 1.2) + 90, o, now);

        long lateBy = 0;
        if (o.status() == OrderStatus.DELIVERED) lateBy = Duration.between(o.promisedAt(), o.deliveredAt()).toSeconds();
        else if (view.etaAt() != null) lateBy = Duration.between(o.promisedAt(), view.etaAt()).toSeconds();
        if (!view.late()) return new Diagnosis(false, Reason.ON_TIME, Reason.ON_TIME.explanation, 0, missed, stages);

        Reason reason = reason(o, view, stages, missed);
        return new Diagnosis(true, reason, reason.explanation, Math.max(0, lateBy), missed, stages);
    }

    private static Reason reason(Order o, TrackingService.View view, List<Stage> stages, int missed) {
        if (!o.status().isFinal() && o.riderId() != null && !view.rider().online()) return Reason.RIDER_OFFLINE;
        Stage worst = null;
        for (Stage s : stages) if (s.overrunSeconds() > 0 && (worst == null || s.overrunSeconds() > worst.overrunSeconds())) worst = s;
        if (worst == null) return Reason.LONG_ROUTE;
        return switch (worst.name()) {
            case "restaurant_accept" -> Reason.RESTAURANT_SLOW_TO_ACCEPT;
            case "kitchen" -> Reason.KITCHEN_DELAY;
            case "find_rider" -> missed > 0 ? Reason.RIDER_DECLINES : Reason.NO_RIDER_AVAILABLE;
            case "rider_to_restaurant" -> Reason.RIDER_LATE_TO_PICKUP;
            default -> Reason.SLOW_TRANSIT;
        };
    }

    private static void stage(List<Stage> out, String name, Instant from, Instant to, long budget, Order o, Instant now) {
        if (from == null || (to == null && o.status().isFinal())) return;
        long actual = Math.max(0, Duration.between(from, to == null ? now : to).toSeconds());
        out.add(new Stage(name, actual, budget, Math.max(0, actual - budget)));
    }
}
