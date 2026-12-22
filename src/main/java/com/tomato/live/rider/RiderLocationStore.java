package com.tomato.live.rider;

import com.tomato.live.common.Geo;
import com.tomato.live.common.TomatoProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Live rider positions, held only in Redis. Postgres never sees a ping.
 *
 * riders:geo   GEO set    where each online rider is (one entry per rider, overwritten in place)
 * riders:seen  sorted set when each rider last pinged, by the Redis clock
 * rider:last:* string     last known position, kept for an hour so tracking can show a stale marker
 */
@Component
public class RiderLocationStore {
    private static final Logger log = LoggerFactory.getLogger(RiderLocationStore.class);

    public static final String CHANNEL = "tomato:rider-moved";
    private static final String GEO = "riders:geo";
    private static final String SEEN = "riders:seen";

    public record Nearby(UUID riderId, double meters) {}
    public record Position(double lat, double lng, Instant updatedAt, boolean online) {
        public Geo.Point point() { return new Geo.Point(lat, lng); }
    }

    /** One round trip per ping: update position, mark as seen, publish to the tracking gateways. */
    private static final RedisScript<Long> PING = RedisScript.of("""
            local t = redis.call('TIME')
            local now = t[1] * 1000 + math.floor(t[2] / 1000)
            redis.call('GEOADD', KEYS[1], ARGV[2], ARGV[1], ARGV[3])
            redis.call('ZADD', KEYS[2], now, ARGV[3])
            local value = ARGV[1] .. ',' .. ARGV[2] .. ',' .. string.format('%.0f', now)
            redis.call('SET', KEYS[3], value, 'EX', 3600)
            redis.call('PUBLISH', ARGV[4], ARGV[3] .. ',' .. value)
            return 1""", Long.class);

    /** Nearest first, ignoring anyone silent for too long even if the sweeper has not removed them yet. */
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> NEAREST = RedisScript.of("""
            local t = redis.call('TIME')
            local cutoff = t[1] * 1000 + math.floor(t[2] / 1000) - tonumber(ARGV[4])
            local found = redis.call('GEOSEARCH', KEYS[1], 'FROMLONLAT', ARGV[2], ARGV[1], 'BYRADIUS', ARGV[3], 'm', 'ASC', 'COUNT', ARGV[5], 'WITHDIST')
            local out = {}
            for _, hit in ipairs(found) do
              local seen = redis.call('ZSCORE', KEYS[2], hit[1])
              if seen and tonumber(seen) > cutoff then
                out[#out + 1] = hit[1]
                out[#out + 1] = hit[2]
              end
            end
            return out""", List.class);

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SWEEP = RedisScript.of("""
            local t = redis.call('TIME')
            local cutoff = t[1] * 1000 + math.floor(t[2] / 1000) - tonumber(ARGV[1])
            local gone = redis.call('ZRANGEBYSCORE', KEYS[2], '-inf', string.format('%.0f', cutoff), 'LIMIT', 0, 1000)
            for _, id in ipairs(gone) do
              redis.call('ZREM', KEYS[1], id)
              redis.call('ZREM', KEYS[2], id)
            end
            return gone""", List.class);

    private final StringRedisTemplate redis;
    private final long offlineAfterMs;

    public RiderLocationStore(StringRedisTemplate redis, TomatoProperties props) {
        this.redis = redis;
        this.offlineAfterMs = props.dispatch().riderOfflineAfter().toMillis();
    }

    public void ping(UUID riderId, double lat, double lng) {
        redis.execute(PING, List.of(GEO, SEEN, lastKey(riderId)), Double.toString(lat), Double.toString(lng), riderId.toString(), CHANNEL);
    }

    public List<Nearby> nearest(Geo.Point from, double radiusMeters, int limit) {
        List<?> flat = redis.execute(NEAREST, List.of(GEO, SEEN), Double.toString(from.lat()), Double.toString(from.lng()),
                Double.toString(radiusMeters), Long.toString(offlineAfterMs), Integer.toString(limit));
        List<Nearby> out = new ArrayList<>();
        for (int i = 0; flat != null && i + 1 < flat.size(); i += 2) {
            out.add(new Nearby(UUID.fromString(flat.get(i).toString()), Double.parseDouble(flat.get(i + 1).toString())));
        }
        return out;
    }

    public Optional<Position> last(UUID riderId) { return Optional.ofNullable(lastOf(List.of(riderId)).get(riderId)); }

    public Map<UUID, Position> lastOf(Collection<UUID> riderIds) {
        Map<UUID, Position> out = new LinkedHashMap<>();
        if (riderIds.isEmpty()) return out;
        List<String> values = redis.opsForValue().multiGet(riderIds.stream().map(RiderLocationStore::lastKey).toList());
        int i = 0;
        for (UUID id : riderIds) {
            String value = values == null ? null : values.get(i);
            i++;
            if (value != null) out.put(id, parse(value.split(","), 0));
        }
        return out;
    }

    public List<UUID> online() {
        var ids = redis.opsForZSet().rangeByScore(SEEN, System.currentTimeMillis() - offlineAfterMs, Double.MAX_VALUE);
        return ids == null ? List.of() : ids.stream().map(UUID::fromString).toList();
    }

    Position parse(String[] parts, int offset) {
        long at = Long.parseLong(parts[offset + 2]);
        return new Position(Double.parseDouble(parts[offset]), Double.parseDouble(parts[offset + 1]), Instant.ofEpochMilli(at),
                System.currentTimeMillis() - at < offlineAfterMs);
    }

    /** Decodes a message from {@link #CHANNEL}. */
    public Map.Entry<UUID, Position> decode(String message) {
        String[] parts = message.split(",");
        return Map.entry(UUID.fromString(parts[0]), parse(parts, 1));
    }

    @Scheduled(fixedDelay = 5000)
    void sweepSilentRiders() {
        List<?> gone = redis.execute(SWEEP, List.of(GEO, SEEN), Long.toString(offlineAfterMs));
        if (gone != null && !gone.isEmpty()) log.info("{} rider(s) went offline", gone.size());
    }

    private static String lastKey(UUID riderId) { return "rider:last:" + riderId; }
}
