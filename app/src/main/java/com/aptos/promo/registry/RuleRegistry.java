package com.aptos.promo.registry;

import com.aptos.promo.persistence.RuleSetRepository;
import com.aptos.promo.persistence.StoredRuleSet;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.compile.RuleCompiler;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Compiled rule sets in memory, so pricing never waits on the database for rules.
 *
 * <p>The registry does not decide which version is in force: the database does, per request (D43).
 * The registry only answers "give me compiled version N". Versions sit in an LRU of 32.
 *
 * <p>Compiles are single-flight per version. The first caller installs a future and compiles
 * outside the lock; every concurrent caller for the same version waits on that same future. So a
 * replica that missed a publish compiles once, not once per request.
 */
@Component
public class RuleRegistry {

    static final int CACHED_VERSIONS = 32;

    private final RuleSetRepository repository;
    private final Counter compilations;
    // Access-ordered LinkedHashMap = LRU; synchronizedMap makes computeIfAbsent atomic.
    // Outside pricing.*, so a hash map is fine here.
    private final Map<Long, CompletableFuture<CompiledRuleSet>> versions = Collections.synchronizedMap(
            new LinkedHashMap<>(CACHED_VERSIONS, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Long, CompletableFuture<CompiledRuleSet>> eldest) {
                    return size() > CACHED_VERSIONS;
                }
            });
    private volatile boolean ready;

    public RuleRegistry(RuleSetRepository repository, MeterRegistry meters) {
        this.repository = repository;
        this.compilations = Counter.builder("pricing.ruleset.compilations")
                .description("Rule-set versions compiled on this replica").register(meters);
    }

    /** A published version, compiled at most once however many requests ask at the same time; empty if not published. */
    public Optional<CompiledRuleSet> version(long versionId) {
        CompletableFuture<CompiledRuleSet> mine = new CompletableFuture<>();
        CompletableFuture<CompiledRuleSet> shared = versions.computeIfAbsent(versionId, id -> mine);
        if (shared == mine) {
            compileInto(mine, versionId);   // only the caller that installed the future compiles
        }
        try {
            return Optional.ofNullable(shared.join());
        } catch (CompletionException e) {
            throw e.getCause() instanceof RuntimeException r ? r : e;
        }
    }

    private void compileInto(CompletableFuture<CompiledRuleSet> future, long versionId) {
        try {
            CompiledRuleSet compiled = repository.find(versionId)
                    .filter(StoredRuleSet::isPublished)
                    .map(stored -> {
                        compilations.increment();
                        return RuleCompiler.compile(stored.versionId(), stored.content());
                    })
                    .orElse(null);
            if (compiled == null) {
                versions.remove(versionId, future);   // not published (yet): do not cache the miss
            }
            future.complete(compiled);
        } catch (RuntimeException e) {
            versions.remove(versionId, future);       // let the next caller retry
            future.completeExceptionally(e);
        }
    }

    /** Called once the versions in force at start-up are compiled; readiness waits for it. */
    void markReady() {
        ready = true;
    }

    public boolean isReady() {
        return ready;
    }
}
