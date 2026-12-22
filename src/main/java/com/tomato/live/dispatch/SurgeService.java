package com.tomato.live.dispatch;

import com.tomato.live.common.Geo;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Compares unassigned READY orders around a pickup with the free rider slots around it. */
@Component
public class SurgeService {
    public enum Level {
        NORMAL(1.0, 0.6), BUSY(1.5, 0.45), SURGE(2.0, 0.3);

        /** How much further to look for riders. */
        public final double radiusFactor;
        /** Distance multiplier for riders who can batch; lower means batching is preferred more strongly. */
        public final double batchFactor;

        Level(double radiusFactor, double batchFactor) {
            this.radiusFactor = radiusFactor;
            this.batchFactor = batchFactor;
        }
    }

    public record Surge(Level level, int waitingOrders, int freeSlots) {}

    private final JdbcClient db;

    public SurgeService(JdbcClient db) { this.db = db; }

    public int waitingNear(Geo.Point p, double radiusMeters) {
        double dLat = radiusMeters / 111_000;
        double dLng = dLat / Math.max(0.1, Math.cos(Math.toRadians(p.lat())));
        return db.sql("""
                select count(*) from orders where status = 'READY' and rider_id is null
                and pickup_lat between ? and ? and pickup_lng between ? and ?""")
                .params(p.lat() - dLat, p.lat() + dLat, p.lng() - dLng, p.lng() + dLng).query(Integer.class).single();
    }

    public static Surge assess(int waiting, int freeSlots) {
        Level level = waiting <= 1 || waiting < freeSlots ? Level.NORMAL : waiting < 2 * freeSlots ? Level.BUSY : Level.SURGE;
        return new Surge(level, waiting, freeSlots);
    }
}
