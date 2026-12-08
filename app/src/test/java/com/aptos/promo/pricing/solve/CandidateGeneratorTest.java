package com.aptos.promo.pricing.solve;

import com.aptos.promo.pricing.model.Application;
import com.aptos.promo.pricing.model.CartLine;
import com.aptos.promo.pricing.model.UnitPool;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static com.aptos.promo.pricing.TestRules.buyXGetY;
import static com.aptos.promo.pricing.TestRules.bundle;
import static com.aptos.promo.pricing.TestRules.categories;
import static com.aptos.promo.pricing.TestRules.fixed;
import static com.aptos.promo.pricing.TestRules.line;
import static com.aptos.promo.pricing.TestRules.percent;
import static com.aptos.promo.pricing.TestRules.pool;
import static com.aptos.promo.pricing.TestRules.skus;
import static com.aptos.promo.pricing.TestRules.slot;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

class CandidateGeneratorTest {

    @Test
    void percentOffGivesOneHalfUpRoundedPerUnitSavingPerMatchingSku() {
        UnitPool pool = pool(line("cap", "hats", 1000, 1), line("tee", "shirts", 1999, 3));

        Candidates c = CandidateGenerator.generate(percent("P", 1500, categories("shirts")), pool);

        // 15% of 1999 = 299.85 -> 300. The cap is out of scope.
        assertThat(c.applications()).extracting(Application::consumed, Application::savingMinor)
                .containsExactly(tuple(List.of(0, 1), 300L));
        assertThat(c.capped()).isFalse();
    }

    @Test
    void fixedOffIsCappedAtTheUnitPrice() {
        UnitPool pool = pool(line("cap", "hats", 1000, 1), line("tee", "shirts", 2000, 1));

        Candidates c = CandidateGenerator.generate(fixed("F", 1500, skus("cap", "tee")), pool);

        assertThat(c.applications()).extracting(Application::consumed, Application::savingMinor)
                .containsExactly(tuple(List.of(1, 0), 1000L), tuple(List.of(0, 1), 1500L));
    }

    @Test
    void buyTwoGetOneInTheSameScopeMakesTheCheapestUnitFree() {
        UnitPool pool = pool(line("shirt-a", "shirts", 3000, 2), line("shirt-b", "shirts", 2000, 2));

        Candidates c = CandidateGenerator.generate(
                buyXGetY("B2G1", categories("shirts"), 2, categories("shirts"), 1), pool);

        // Every 3-unit mix of A and B; the free unit is always the cheapest in the mix.
        assertThat(c.applications()).extracting(Application::consumed, Application::savingMinor)
                .containsExactly(tuple(List.of(2, 1), 2000L), tuple(List.of(1, 2), 2000L));
    }

    @Test
    void buyXGetYOffersEveryWayToFillTheBuySideNotJustTheMostExpensive() {
        // D1: the optimum may need the offer on the cheaper shirts so a percentage rule can take the dear ones.
        UnitPool pool = pool(line("cap", "hats", 1000, 1),
                line("shirt-a", "shirts", 3000, 2), line("shirt-b", "shirts", 2000, 2));

        Candidates c = CandidateGenerator.generate(
                buyXGetY("X", categories("shirts"), 2, skus("cap"), 1), pool);

        assertThat(c.applications()).extracting(Application::consumed, Application::savingMinor)
                .containsExactly(
                        tuple(List.of(1, 2, 0), 1000L),
                        tuple(List.of(1, 1, 1), 1000L),
                        tuple(List.of(1, 0, 2), 1000L));
    }

    @Test
    void bundleSavesMemberPricesMinusBundlePriceAndIsDroppedWhenNotCheaper() {
        UnitPool pool = pool(line("cap", "hats", 1000, 1), line("shirt", "shirts", 2000, 1));

        Candidates cheaper = CandidateGenerator.generate(
                bundle("BUN", 2500, slot(skus("shirt"), 1), slot(skus("cap"), 1)), pool);
        Candidates dearer = CandidateGenerator.generate(
                bundle("BUN", 3500, slot(skus("shirt"), 1), slot(skus("cap"), 1)), pool);

        assertThat(cheaper.applications()).extracting(Application::consumed, Application::savingMinor)
                .containsExactly(tuple(List.of(1, 1), 500L));
        assertThat(dearer.applications()).isEmpty();
        assertThat(dearer.fillable()).as("the units are there; the bundle just is not cheaper").isTrue();
    }

    @Test
    void anOfferThatCannotBeFilledHasNoCandidates() {
        UnitPool pool = pool(line("cap", "hats", 1000, 1), line("shirt", "shirts", 2000, 1));

        Candidates c = CandidateGenerator.generate(buyXGetY("X", skus("shirt"), 2, skus("cap"), 1), pool);

        assertThat(c.applications()).isEmpty();
        assertThat(c.fillable()).isFalse();
    }

    @Test
    void enumerationStopsAtTheCapAndSaysSo() {
        // 30 SKUs in one category and a 3-unit bundle: 4,960 distinct mixes, more than the cap.
        List<CartLine> lines = new ArrayList<>();
        IntStream.range(0, 30).forEach(i -> lines.add(line("sku-%02d".formatted(i), "food", 1000 + i, 3)));
        UnitPool pool = pool(lines.toArray(CartLine[]::new));

        Candidates c = CandidateGenerator.generate(bundle("MEAL", 1, slot(categories("food"), 3)), pool);

        assertThat(c.capped()).isTrue();
        assertThat(c.applications()).hasSize(CandidateGenerator.MAX_CANDIDATES_PER_RULE);
    }
}
