package com.aptos.promo.registry;

import com.aptos.promo.persistence.RuleSetRepository;
import com.aptos.promo.persistence.StoredRuleSet;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RuleRegistryTest {

    private static final StoredRuleSet PUBLISHED_7 = new StoredRuleSet(7, "PUBLISHED", "{\"rules\": []}");

    @Test
    void fiftyConcurrentRequestsForAMissingVersionCompileItOnce() throws Exception {
        RuleSetRepository repository = mock(RuleSetRepository.class);
        AtomicInteger loads = new AtomicInteger();
        when(repository.find(7L)).thenAnswer(inv -> {
            loads.incrementAndGet();
            Thread.sleep(200);   // a slow load keeps the window wide open for duplicates
            return Optional.of(PUBLISHED_7);
        });
        SimpleMeterRegistry meters = new SimpleMeterRegistry();
        RuleRegistry registry = new RuleRegistry(repository, meters);

        ExecutorService pool = Executors.newFixedThreadPool(50);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<CompiledRuleSet>> results = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return registry.version(7).orElseThrow();
            }));
        }
        start.countDown();
        CompiledRuleSet first = results.get(0).get();
        for (Future<CompiledRuleSet> r : results) {
            assertThat(r.get()).isSameAs(first);
        }
        pool.shutdown();

        assertThat(loads).hasValue(1);
        assertThat(meters.counter("pricing.ruleset.compilations").count()).isEqualTo(1.0);
    }

    @Test
    void aVersionThatIsNotPublishedIsEmptyAndNotCached() {
        RuleSetRepository repository = mock(RuleSetRepository.class);
        when(repository.find(8L)).thenReturn(Optional.of(new StoredRuleSet(8, "DRAFT", "{\"rules\": []}")));
        RuleRegistry registry = new RuleRegistry(repository, new SimpleMeterRegistry());

        assertThat(registry.version(8)).isEmpty();
        // Once published it must be found: the earlier miss was not remembered.
        when(repository.find(8L)).thenReturn(Optional.of(new StoredRuleSet(8, "PUBLISHED", "{\"rules\": []}")));
        assertThat(registry.version(8)).isPresent();
    }

    @Test
    void aFailedLoadIsRetriedByTheNextCaller() {
        RuleSetRepository repository = mock(RuleSetRepository.class);
        when(repository.find(7L))
                .thenThrow(new IllegalStateException("database blip"))
                .thenReturn(Optional.of(PUBLISHED_7));
        RuleRegistry registry = new RuleRegistry(repository, new SimpleMeterRegistry());

        assertThatThrownBy(() -> registry.version(7)).hasMessageContaining("database blip");
        assertThat(registry.version(7)).isPresent();
    }
}
