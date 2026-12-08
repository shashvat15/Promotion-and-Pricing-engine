package com.aptos.promo.application;

import com.aptos.promo.persistence.CustomerContextRepository;
import com.aptos.promo.persistence.CustomerContextRepository.QuoteInputs;
import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.core.PricingOutcome;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.registry.RuleRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.skus;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The node budget is part of a quote's basis (D57): changing the configured budget must not break replay. */
class QuotePricerBudgetTest {

    private static final CompiledRuleSet WORKED_EXAMPLE = new CompiledRuleSet(12, List.of(
            buyXGetY("X", skus("shirt"), 2, skus("cap"), 1),
            percent("Y", 4000, categories("shirts"))));
    private static final Cart CART = new Cart("cust-1", "branch-4", "INR",
            List.of(line("shirt", "shirts", 2000, 2), line("cap", "hats", 1000, 1)));

    private final CustomerContextRepository inputs = mock(CustomerContextRepository.class);
    private final RuleRegistry registry = mock(RuleRegistry.class);
    private final QuoteRepository quotes = mock(QuoteRepository.class);

    private QuotePricer pricerWithBudget(long budget) {
        return new QuotePricer(inputs, registry, quotes, new PricingMetrics(new SimpleMeterRegistry()), budget);
    }

    @Test
    void aQuoteReplaysWithItsOwnBudgetAfterTheConfiguredBudgetChanges() {
        when(registry.version(anyLong())).thenReturn(Optional.of(WORKED_EXAMPLE));
        when(inputs.read(anyString())).thenReturn(new QuoteInputs(Instant.parse("2026-12-08T10:00:00Z"), 12,
                new CustomerContext(YearMonth.of(2026, 12), 0, new TreeSet<>())));

        // Quoted while the budget was 0: the search stops at once and greedy's 4000 is the answer.
        QuotePricer before = pricerWithBudget(0);
        QuotePricer.Basis basis = before.fresh(CART);
        PricingOutcome quoted = before.price(basis, new TreeSet<>());
        before.store(basis, new TreeSet<>(), quoted);
        ArgumentCaptor<StoredQuote> stored = ArgumentCaptor.forClass(StoredQuote.class);
        verify(quotes).insert(stored.capture());
        assertThat(quoted.result().totalMinor()).isEqualTo(4000);
        assertThat(quoted.result().trace().searchTruncated()).isTrue();
        assertThat(stored.getValue().nodeBudget()).isZero();

        // The configured budget is raised. A fresh quote now finds the optimum...
        QuotePricer after = pricerWithBudget(250_000);
        assertThat(after.price(after.fresh(CART), new TreeSet<>()).result().totalMinor()).isEqualTo(3400);

        // ...but replaying the old quote uses the budget it was priced with, so it still matches.
        PricingOutcome replayed = after.price(after.of(stored.getValue()), new TreeSet<>());
        assertThat(replayed.result().totalMinor()).isEqualTo(4000);
        assertThat(replayed.resultSha256()).isEqualTo(stored.getValue().resultSha256());
    }
}
