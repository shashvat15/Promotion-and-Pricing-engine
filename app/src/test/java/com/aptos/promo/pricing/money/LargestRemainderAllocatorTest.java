package com.aptos.promo.pricing.money;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.LongRange;
import net.jqwik.api.constraints.Size;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LargestRemainderAllocatorTest {

    @Test
    void thousandOverThreeEqualLinesGivesTheExtraUnitToTheLastLine() {
        long[] shares = LargestRemainderAllocator.allocate(1000, new long[]{1000, 1000, 1000});

        assertThat(shares).containsExactly(333, 333, 334);
    }

    @Test
    void returningTheLineThatCarried334RefundsSixHundredSixtySix() {
        long[] lineNet = {1000, 1000, 1000};
        long[] shares = LargestRemainderAllocator.allocate(1000, lineNet);

        long refund = lineNet[2] - shares[2];

        assertThat(refund).isEqualTo(666);
    }

    @Test
    void largestRemainderWinsBeforeTheTieRule() {
        // 100 over weights 1,2: exact shares 33.33 and 66.67 -> second line has the larger remainder
        assertThat(LargestRemainderAllocator.allocate(100, new long[]{1, 2})).containsExactly(33, 67);
        // 100 over weights 2,1: the first line has the larger remainder even though it is earlier
        assertThat(LargestRemainderAllocator.allocate(100, new long[]{2, 1})).containsExactly(67, 33);
    }

    @Test
    void zeroWeightLinesGetNothing() {
        assertThat(LargestRemainderAllocator.allocate(10, new long[]{0, 5, 0, 5})).containsExactly(0, 5, 0, 5);
    }

    @Test
    void zeroAmountOverZeroWeightsIsAllZeros() {
        assertThat(LargestRemainderAllocator.allocate(0, new long[]{0, 0})).containsExactly(0, 0);
    }

    @Test
    void positiveAmountWithNoWeightCannotBeSpread() {
        assertThatThrownBy(() -> LargestRemainderAllocator.allocate(5, new long[]{0, 0}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void negativeInputsAreRejected() {
        assertThatThrownBy(() -> LargestRemainderAllocator.allocate(-1, new long[]{1}))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LargestRemainderAllocator.allocate(1, new long[]{1, -1}))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Property
    void sharesAlwaysSumExactlyToTheAmount(
            @ForAll @LongRange(min = 0, max = 10_000_000) long amount,
            @ForAll @Size(min = 1, max = 40) List<@LongRange(min = 1, max = 5_000_000) Long> weights) {
        long[] w = weights.stream().mapToLong(Long::longValue).toArray();

        long[] shares = LargestRemainderAllocator.allocate(amount, w);

        assertThat(Arrays.stream(shares).sum()).isEqualTo(amount);
    }

    @Property
    void eachShareIsWithinOneUnitOfItsExactProportion(
            @ForAll @LongRange(min = 0, max = 10_000_000) long amount,
            @ForAll @Size(min = 1, max = 40) List<@LongRange(min = 1, max = 5_000_000) Long> weights) {
        long[] w = weights.stream().mapToLong(Long::longValue).toArray();
        long total = Arrays.stream(w).sum();

        long[] shares = LargestRemainderAllocator.allocate(amount, w);

        for (int i = 0; i < w.length; i++) {
            long floor = Math.multiplyExact(amount, w[i]) / total;
            assertThat(shares[i]).isBetween(floor, floor + 1);
        }
    }
}
