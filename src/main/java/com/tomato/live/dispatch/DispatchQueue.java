package com.tomato.live.dispatch;

import com.tomato.live.order.OrderChanged;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Durable queue in Postgres. A job is claimed by locking its row for the length of the worker's
 * transaction; SKIP LOCKED lets workers on any number of instances pass each other. If a worker
 * dies, the lock vanishes with its connection and the job is simply claimed again.
 */
@Component
public class DispatchQueue {
    public record Job(UUID orderId, int attempts) {}

    private final JdbcClient db;
    private final Semaphore wake = new Semaphore(0);

    public DispatchQueue(JdbcClient db) { this.db = db; }

    /** Must run inside a transaction. */
    Optional<Job> claim() {
        return db.sql("""
                select order_id, attempts from dispatch_jobs where run_at <= clock_timestamp()
                order by run_at limit 1 for update skip locked""").query(Job.class).optional();
    }

    void done(UUID orderId) { db.sql("delete from dispatch_jobs where order_id = ?").param(orderId).update(); }

    void retryIn(UUID orderId, Duration delay) {
        db.sql("update dispatch_jobs set run_at = clock_timestamp() + ? * interval '1 millisecond', attempts = attempts + 1 where order_id = ?")
                .params(delay.toMillis(), orderId).update();
    }

    /** Come back when the open offer runs out. */
    void waitForOffer(UUID orderId, UUID offerId) {
        db.sql("update dispatch_jobs set run_at = (select expires_at from offers where id = ?) where order_id = ?").params(offerId, orderId).update();
    }

    void runNow(UUID orderId) {
        db.sql("update dispatch_jobs set run_at = clock_timestamp() where order_id = ?").param(orderId).update();
        wake.release();
    }

    /** Local shortcut so a new READY order does not wait for the next poll. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onOrderChanged(OrderChanged change) {
        if (change.type().equals("READY")) wake.release();
    }

    void awaitWork(Duration atMost) throws InterruptedException { wake.tryAcquire(atMost.toMillis(), TimeUnit.MILLISECONDS); }
}
