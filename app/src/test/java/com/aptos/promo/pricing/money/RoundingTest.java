package com.aptos.promo.pricing.money;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RoundingTest {

    @Test
    void percentOfUsesBasisPoints() {
        assertThat(Rounding.percentOf(2000, 4000)).isEqualTo(800);   // 40% of 20.00
        assertThat(Rounding.percentOf(2000, 10_000)).isEqualTo(2000); // 100%
    }

    @Test
    void halfRoundsUp() {
        assertThat(Rounding.percentOf(5, 1000)).isEqualTo(1);   // 0.5 -> 1
        assertThat(Rounding.percentOf(15, 1000)).isEqualTo(2);  // 1.5 -> 2
        assertThat(Rounding.percentOf(14, 1000)).isEqualTo(1);  // 1.4 -> 1
        assertThat(Rounding.percentOf(1999, 1500)).isEqualTo(300); // 299.85 -> 300
    }

    @Test
    void roundHalfUpDividesExactly() {
        assertThat(Rounding.roundHalfUp(7, 2)).isEqualTo(4);
        assertThat(Rounding.roundHalfUp(6, 4)).isEqualTo(2);
        assertThat(Rounding.roundHalfUp(5, 4)).isEqualTo(1);
    }
}
