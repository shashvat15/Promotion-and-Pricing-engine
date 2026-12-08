package com.aptos.promo.registry;

import com.aptos.promo.persistence.ActivePointer;
import com.aptos.promo.persistence.RuleSetRepository;
import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.jdbc.JdbcConnectionDetails;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Pre-compiles newly published versions so requests rarely pay for a compile.
 *
 * <p>Correctness no longer depends on this class: the database decides the version for every
 * request (D43), and a request that finds its version missing compiles it (single-flight). This
 * watcher only makes that miss rare. It reacts to {@code LISTEN rules_published} (fast path) and
 * a 2-second poll (lost notifications, restarts). At start-up it compiles both versions the pointer
 * can resolve to before the replica reports ready.
 */
@Component
public class VersionWatcher implements ApplicationRunner, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(VersionWatcher.class);
    private static final long POLL_SECONDS = 2;

    private final RuleSetRepository repository;
    private final RuleRegistry registry;
    private final JdbcConnectionDetails db;
    private final ScheduledExecutorService poller = Executors.newSingleThreadScheduledExecutor(
            r -> daemon(r, "rule-version-poller"));
    private volatile boolean running = true;
    private volatile long lastSeenVersion = -1;

    public VersionWatcher(RuleSetRepository repository, RuleRegistry registry, JdbcConnectionDetails db) {
        this.repository = repository;
        this.registry = registry;
        this.db = db;
    }

    @Override
    public void run(ApplicationArguments args) {
        precompile();
        registry.markReady();
        poller.scheduleWithFixedDelay(this::precompileQuietly, POLL_SECONDS, POLL_SECONDS, TimeUnit.SECONDS);
        daemon(this::listen, "rule-version-listener").start();
    }

    void precompile() {
        ActivePointer pointer = repository.readPointer();
        if (pointer.versionId() == lastSeenVersion) {
            return;
        }
        // Both: during the 2 s before effective_at, requests still resolve to the previous version.
        registry.version(pointer.previousVersionId());
        registry.version(pointer.versionId());
        lastSeenVersion = pointer.versionId();
        log.info("rule set version {} compiled (takes effect at {})", pointer.versionId(), pointer.effectiveAt());
    }

    private void precompileQuietly() {
        try {
            precompile();
        } catch (RuntimeException e) {
            // Requests still work: they compile on a miss. The next poll retries.
            log.warn("rule set pre-compile failed: {}", e.getMessage());
        }
    }

    /** Dedicated connection outside the pool: it sits in LISTEN for the life of the replica. */
    private void listen() {
        while (running) {
            try (Connection c = DriverManager.getConnection(db.getJdbcUrl(), db.getUsername(), db.getPassword());
                 Statement s = c.createStatement()) {
                s.execute("LISTEN rules_published");
                PGConnection pg = c.unwrap(PGConnection.class);
                while (running) {
                    PGNotification[] notes = pg.getNotifications(1000);
                    if (notes != null && notes.length > 0) {
                        poller.execute(this::precompileQuietly);
                    }
                }
            } catch (SQLException e) {
                log.warn("LISTEN connection lost ({}); polling covers it until it reconnects", e.getMessage());
                pause();
            }
        }
    }

    private void pause() {
        try {
            TimeUnit.SECONDS.sleep(POLL_SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            running = false;
        }
    }

    @Override
    public void destroy() {
        running = false;
        poller.shutdownNow();
    }

    private static Thread daemon(Runnable r, String name) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }
}
