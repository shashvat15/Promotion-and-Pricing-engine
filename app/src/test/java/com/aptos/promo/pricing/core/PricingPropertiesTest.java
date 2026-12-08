package com.aptos.promo.pricing.core;

import com.aptos.promo.pricing.compile.CompiledRuleSet;
import com.aptos.promo.pricing.model.Cart;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.CustomerContext;
import com.aptos.promo.pricing.model.Rule;
import com.aptos.promo.pricing.model.Scope;
import com.aptos.promo.pricing.solve.BranchAndBoundSolver;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

import java.time.Instant;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.bundle;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.fixed;
import static com.aptos.promo.pricing.TestRules.inGroup;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.orderAmount;
import static com.aptos.promo.pricing.TestRules.orderPercent;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.skus;
import static com.aptos.promo.pricing.TestRules.slot;
import static com.aptos.promo.pricing.TestRules.withPriority;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Money invariants through the whole engine on random carts (up to 8 lines, 40 units)
 * with every rule type, including stacked order-level rules.
 */
class PricingPropertiesTest {

    private static final PricingEngine ENGINE = new PricingEngine(BranchAndBoundSolver.DEFAULT_NODE_BUDGET);
    private static final Instant QUOTE_TIME = Instant.parse("2026-12-08T10:00:00Z");

    record Case(Cart cart, List<Rule> rules) {
        PricingOutcome price() {
            return ENGINE.price(new CompiledRuleSet(7, rules), cart,
                    new CustomerContext(YearMonth.of(2026, 12), 0, new TreeSet<>()), QUOTE_TIME, new TreeSet<>());
        }
    }

    @Property(tries = 1000)
    void lineDiscountsAlwaysSumExactlyToTheTotalDiscount(@ForAll("cases") Case c) {
        PricingResult r = c.price().result();

        long lineDiscounts = r.lines().stream()
                .mapToLong(l -> l.itemDiscountMinor() + l.orderDiscountShareMinor()).sum();
        assertThat(lineDiscounts).isEqualTo(r.discountMinor());
        assertThat(r.totalMinor()).isEqualTo(r.grossMinor() - r.discountMinor());
        assertThat(r.lines()).allSatisfy(l -> assertThat(l.netMinor()).isNotNegative());
    }

    @Property(tries = 300)
    void pricingTheSameCartTwiceGivesTheSameBytes(@ForAll("cases") Case c) {
        assertThat(c.price().canonicalJson()).isEqualTo(c.price().canonicalJson());
    }

    @Provide
    Arbitrary<Case> cases() {
        Arbitrary<List<CartLine>> lines = Arbitraries.integers().between(1, 8).flatMap(n ->
                Combinators.combine(
                        Arbitraries.longs().between(1, 400).map(p -> p * 25).list().ofSize(n),
                        Arbitraries.integers().between(1, 5).list().ofSize(n),
                        Arbitraries.integers().between(0, 2).list().ofSize(n)
                ).as((prices, qtys, cats) -> {
                    List<CartLine> ls = new ArrayList<>();
                    for (int i = 0; i < n; i++) {
                        ls.add(line("s" + i, "c" + cats.get(i), prices.get(i), qtys.get(i)));
                    }
                    return ls;
                }));
        return Combinators.combine(lines, rule().list().ofMinSize(0).ofMaxSize(8).uniqueElements(Rule::id))
                .as((ls, rules) -> new Case(new Cart("cust", "branch", "INR", ls), rules));
    }

    private Arbitrary<Rule> rule() {
        Arbitrary<Scope> scope = Arbitraries.oneOf(
                Arbitraries.integers().between(0, 7).map(i -> skus("s" + i)),
                Arbitraries.integers().between(0, 2).map(i -> categories("c" + i)));
        Arbitrary<Rule> bare = Arbitraries.oneOf(
                Combinators.combine(Arbitraries.integers().between(1, 10_000), scope).as((bp, s) -> percent("t", bp, s)),
                Combinators.combine(Arbitraries.longs().between(1, 5_000), scope).as((a, s) -> fixed("t", a, s)),
                Combinators.combine(scope, Arbitraries.integers().between(1, 3), scope, Arbitraries.integers().between(1, 2))
                        .as((b, bc, g, gc) -> buyXGetY("t", b, bc, g, gc)),
                Combinators.combine(scope, scope, Arbitraries.longs().between(0, 5_000))
                        .as((s1, s2, p) -> bundle("t", p, slot(s1, 1), slot(s2, 1))),
                Combinators.combine(Arbitraries.longs().between(0, 20_000), Arbitraries.integers().between(1, 10_000))
                        .as((min, bp) -> orderPercent("t", min, bp)),
                Combinators.combine(Arbitraries.longs().between(0, 20_000), Arbitraries.longs().between(1, 30_000))
                        .as((min, amt) -> orderAmount("t", min, amt)));
        return Combinators.combine(bare, Arbitraries.strings().withCharRange('A', 'Z').ofLength(3),
                        Arbitraries.of("", "G1", "G2"), Arbitraries.integers().between(0, 5))
                .as((r, id, group, priority) -> {
                    // Groups must not mix levels (D20): give order rules their own group names.
                    String g = group.isEmpty() ? null : (r.level() == com.aptos.promo.pricing.model.Level.ORDER ? "O" + group : group);
                    Rule named = new Rule(id, null, priority, g, r.level(), r.scope(), r.conditions(), r.benefit(), null);
                    return withPriority(g == null ? named : inGroup(named, g), priority);
                });
    }
}
