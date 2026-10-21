package com.incidentradar.common.metrics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Random;
import org.junit.jupiter.api.Test;

class LatencyHistogramTest {

    private static long[] histogramOf(int[] durations) {
        var counts = new long[LatencyHistogram.SIZE];
        for (int d : durations) {
            int i = 0;
            while (i < LatencyHistogram.BOUNDS.length && d > LatencyHistogram.BOUNDS[i]) {
                i++;
            }
            counts[i]++;
        }
        return counts;
    }

    @Test
    void thePercentileIsInterpolatedInsideItsBucket() {
        // 100 requests: 90 in (25, 50], 10 in (100, 150]. The 95th is the 5th of the 10 slow ones.
        var counts = new long[LatencyHistogram.SIZE];
        counts[3] = 90;
        counts[6] = 10;
        assertThat(LatencyHistogram.percentile(counts, 0.95)).isCloseTo(125.0, within(0.001));
    }

    @Test
    void itStaysWithinOneBucketOfTheExactPercentile() {
        var random = new Random(7);
        int[] durations = new int[100_000];
        for (int i = 0; i < durations.length; i++) {
            durations[i] = (int) Math.max(1, 40 + 15 * random.nextGaussian() + (random.nextDouble() < 0.03 ? 400 : 0));
        }
        int[] sorted = durations.clone();
        java.util.Arrays.sort(sorted);
        double exact = sorted[(int) Math.ceil(0.95 * sorted.length) - 1];
        // The exact p95 (~66 ms) is in the (50, 75] bucket: the estimate is in the same bucket.
        assertThat(exact).isBetween(50.0, 75.0);
        assertThat(LatencyHistogram.percentile(histogramOf(durations), 0.95)).isBetween(50.0, 75.0);
    }

    @Test
    void emptyAndOpenEndedHistograms() {
        assertThat(LatencyHistogram.percentile(new long[LatencyHistogram.SIZE], 0.95))
                .isNull();
        var slow = new long[LatencyHistogram.SIZE];
        slow[LatencyHistogram.SIZE - 1] = 5; // all above 10 s
        assertThat(LatencyHistogram.percentile(slow, 0.95)).isEqualTo(10_000.0);
    }

    @Test
    void histogramsAddUpBucketByBucket() {
        var total = new long[LatencyHistogram.SIZE];
        LatencyHistogram.add(total, new Integer[] {1, 2, 3});
        LatencyHistogram.add(total, null);
        LatencyHistogram.add(total, new Integer[] {1, 1});
        assertThat(total[0]).isEqualTo(2);
        assertThat(total[1]).isEqualTo(3);
        assertThat(total[2]).isEqualTo(3);
    }

    @Test
    void theSqlCoversEveryDurationOnce() {
        String sql = LatencyHistogram.sqlArray("m.duration_ms");
        assertThat(sql)
                .startsWith("ARRAY[count(*) FILTER (WHERE m.duration_ms <= 5)")
                .contains("m.duration_ms > 5 AND m.duration_ms <= 10")
                .endsWith("count(*) FILTER (WHERE m.duration_ms > 10000)]::INTEGER[]");
    }
}
