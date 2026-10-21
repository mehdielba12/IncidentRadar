package com.incidentradar.common.metrics;

import java.util.StringJoiner;

/**
 * Fixed latency buckets, like a Prometheus histogram: the worker stores, for each service and minute, how
 * many requests fell in each bucket ({@code request_minutes.latency_buckets}). Summing the histograms of
 * many minutes gives the distribution of the whole period, from which a percentile is interpolated: exact
 * to within the width of the bucket it falls in, instead of sorting millions of raw durations.
 */
public final class LatencyHistogram {

    /** Upper bounds in ms of every bucket but the last, which has no upper bound. */
    public static final int[] BOUNDS = {
        5, 10, 25, 50, 75, 100, 150, 200, 300, 500, 750, 1000, 1500, 2000, 3000, 5000, 10000
    };

    public static final int SIZE = BOUNDS.length + 1;

    private LatencyHistogram() {}

    /**
     * SQL building the histogram of the grouped rows as an {@code INTEGER[]}, from a duration column in ms.
     * The bounds are constants of this class, never input.
     */
    public static String sqlArray(String durationColumn) {
        var buckets = new StringJoiner(", ", "ARRAY[", "]::INTEGER[]");
        for (int i = 0; i < SIZE; i++) {
            String condition = i == 0
                    ? durationColumn + " <= " + BOUNDS[0]
                    : i == BOUNDS.length
                            ? durationColumn + " > " + BOUNDS[i - 1]
                            : durationColumn + " > " + BOUNDS[i - 1] + " AND " + durationColumn + " <= " + BOUNDS[i];
            buckets.add("count(*) FILTER (WHERE " + condition + ")");
        }
        return buckets.toString();
    }

    /** Adds {@code other} into {@code total}, bucket by bucket; a null or short array counts as zeros. */
    public static void add(long[] total, Integer[] other) {
        if (other == null) {
            return;
        }
        for (int i = 0; i < Math.min(total.length, other.length); i++) {
            total[i] += other[i] == null ? 0 : other[i];
        }
    }

    /**
     * The {@code quantile} (0.95 for p95) of a histogram, interpolated linearly inside its bucket; null when
     * the histogram is empty. In the open last bucket, the value reported is its lower bound.
     */
    public static Double percentile(long[] counts, double quantile) {
        long total = 0;
        for (long c : counts) {
            total += c;
        }
        if (total == 0) {
            return null;
        }
        double rank = quantile * total;
        long seen = 0;
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] > 0 && seen + counts[i] >= rank) {
                if (i == BOUNDS.length) {
                    return (double) BOUNDS[i - 1];
                }
                double lower = i == 0 ? 0 : BOUNDS[i - 1];
                double upper = BOUNDS[i];
                return lower + (upper - lower) * (rank - seen) / counts[i];
            }
            seen += counts[i];
        }
        return (double) BOUNDS[BOUNDS.length - 1];
    }
}
