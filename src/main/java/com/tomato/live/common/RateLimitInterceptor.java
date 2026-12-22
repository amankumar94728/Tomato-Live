package com.tomato.live.common;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/** Fixed one-minute windows in Redis, so the limit holds across all app instances. */
@Component
public class RateLimitInterceptor implements HandlerInterceptor {
    private static final Logger log = LoggerFactory.getLogger(RateLimitInterceptor.class);
    private static final RedisScript<Long> HIT = RedisScript.of("""
            local n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], 60) end
            return n""", Long.class);

    private final StringRedisTemplate redis;
    private final TomatoProperties props;

    public RateLimitInterceptor(StringRedisTemplate redis, TomatoProperties props) {
        this.redis = redis;
        this.props = props;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!props.rateLimitEnabled() || request.getDispatcherType() != DispatcherType.REQUEST) return true;
        if (!(handler instanceof HandlerMethod method)) return true;
        RateLimit limit = method.getMethodAnnotation(RateLimit.class);
        if (limit == null) return true;

        String who = request.getUserPrincipal() != null ? request.getUserPrincipal().getName() : request.getRemoteAddr();
        long window = System.currentTimeMillis() / 60_000;
        Long hits;
        try {
            hits = redis.execute(HIT, List.of("rl:" + limit.name() + ":" + who + ":" + window));
        } catch (DataAccessException e) {
            log.warn("Rate limiter unavailable, allowing request: {}", e.getMessage());
            return true;
        }
        long used = hits == null ? 0 : hits;
        response.setHeader("X-RateLimit-Limit", String.valueOf(limit.perMinute()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, limit.perMinute() - used)));
        if (used > limit.perMinute()) {
            response.setHeader("Retry-After", String.valueOf(60 - (System.currentTimeMillis() / 1000) % 60));
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Too many requests, slow down");
        }
        return true;
    }
}
