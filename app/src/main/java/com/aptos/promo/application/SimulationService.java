package com.aptos.promo.application;

import com.aptos.promo.persistence.QuoteRepository;
import com.aptos.promo.persistence.QuoteRepository.ConfirmedOrder;
import com.aptos.promo.persistence.RuleSetRepository;
import com.aptos.promo.persistence.StoredQuote;
import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.compile.RuleCompiler;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;

/**
 * POST /simulations: "what would last week's orders have cost under this draft?" (Level 3, D62).
 *
 * <p>Each confirmed order is re-priced on its own stored basis (cart, customer context, time, node
 * budget) with only the rule set swapped. So the answer is "the same orders, at the same moments,
 * under different rules". Strictly read-only: nothing is stored, claimed or activated, and the draft
 * never enters the registry.
 */
@Service
public class SimulationService {

    static final int MAX_ORDERS = 5_000;
    static final int LARGEST_CHANGES = 20;
    static final Duration DEFAULT_WINDOW = Duration.ofDays(7);

    private final RuleSetRepository ruleSets;
    private final QuoteRepository quotes;
    private final QuotePricer pricer;

    public SimulationService(RuleSetRepository ruleSets, QuoteRepository quotes, QuotePricer pricer) {
        this.ruleSets = ruleSets;
        this.quotes = quotes;
        this.pricer = pricer;
    }

    /** @param from inclusive; null = 7 days before {@code to}. @param to exclusive; null = database now() */
    public Simulation simulate(long version, Instant from, Instant to) {
        // Drafts are allowed: that is the point. Compiled for this request only, never cached or activated.
        CompiledRuleSet draft = ruleSets.find(version)
                .map(stored -> RuleCompiler.compile(stored.versionId(), stored.content()))
                .orElseThrow(() -> new NotFoundException("rule-set version " + version + " not found"));
        Instant end = to != null ? to : quotes.now();
        Instant start = from != null ? from : end.minus(DEFAULT_WINDOW);
        if (!start.isBefore(end)) {
            throw new InvalidSimulationException("from must be before to");
        }

        List<ConfirmedOrder> orders = quotes.confirmedOrders(start, end, MAX_ORDERS + 1);
        boolean truncated = orders.size() > MAX_ORDERS;
        if (truncated) {
            orders = orders.subList(0, MAX_ORDERS);
        }

        long actualTotal = 0;
        long simulatedTotal = 0;
        int cheaper = 0;
        int dearer = 0;
        List<Simulation.OrderChange> changes = new ArrayList<>();
        for (ConfirmedOrder order : orders) {
            StoredQuote q = order.pricedQuote();
            QuotePricer.Basis basis = new QuotePricer.Basis(draft, q.cart(), q.context().toContext(), q.quotedAt(),
                    q.nodeBudget(), q.context().excluded());
            long simulated = pricer.price(basis, new TreeSet<>()).result().totalMinor();
            long difference = simulated - q.totalMinor();
            actualTotal += q.totalMinor();
            simulatedTotal += simulated;
            if (difference < 0) {
                cheaper++;
            } else if (difference > 0) {
                dearer++;
            }
            changes.add(new Simulation.OrderChange(order.redemptionId(), q.totalMinor(), simulated, difference));
        }
        changes.sort(Comparator.comparingLong((Simulation.OrderChange c) -> Math.abs(c.differenceMinor())).reversed()
                .thenComparing(c -> c.redemptionId().toString()));

        return new Simulation(version, start, end, orders.size(), truncated, actualTotal, simulatedTotal,
                simulatedTotal - actualTotal, cheaper, dearer, orders.size() - cheaper - dearer,
                List.copyOf(changes.subList(0, Math.min(LARGEST_CHANGES, changes.size()))));
    }
}
