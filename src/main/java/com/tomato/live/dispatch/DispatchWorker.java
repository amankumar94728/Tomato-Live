package com.tomato.live.dispatch;

import com.tomato.live.common.TomatoProperties;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/** Background threads that drain the queue. HTTP requests never dispatch anything themselves. */
@Component
public class DispatchWorker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(DispatchWorker.class);

    private final Dispatcher dispatcher;
    private final DispatchQueue queue;
    private final TomatoProperties.Dispatch config;
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean running;

    public DispatchWorker(Dispatcher dispatcher, DispatchQueue queue, TomatoProperties props) {
        this.dispatcher = dispatcher;
        this.queue = queue;
        this.config = props.dispatch();
    }

    @Override
    public void start() {
        running = true;
        for (int i = 0; i < config.workers(); i++) {
            Thread thread = new Thread(this::loop, "dispatch-" + i);
            threads.add(thread);
            thread.start();
        }
    }

    private void loop() {
        while (running) {
            try {
                if (!dispatcher.processNext()) queue.awaitWork(config.pollInterval());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) { // database or Redis briefly unavailable
                log.warn("Dispatch worker error: {}", e.getMessage());
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }

    @Override
    public void stop() {
        running = false;
        for (Thread thread : threads) {
            try {
                thread.join(5000); // let the current job commit
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            thread.interrupt();
        }
        threads.clear();
    }

    @Override
    public boolean isRunning() { return running; }
}
