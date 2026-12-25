import java.util.Arrays;

/** Tracks consecutive stable windows for one benchmark case. All times are in nanoseconds. */
final class BenchmarkWarmup {
    static final int MAX_ROUNDS = 90;
    private static final int MIN_ROUNDS = 30;
    private static final int WINDOW = 5;

    private final long[] samples = new long[WINDOW];
    private int rounds;
    private int size;
    private int stableWindows;
    private double previousMedian = Double.NaN;

    void record(long nanos, boolean withoutGc) {
        if (withoutGc) {
            samples[size++] = nanos;
        }
        if (++rounds % WINDOW != 0) {
            return;
        }
        if (size == 0) {
            // No evidence of stability in this window. Start a fresh comparison.
            previousMedian = Double.NaN;
            stableWindows = 0;
            return;
        }
        Arrays.sort(samples, 0, size);
        double median = (samples[(size - 1) / 2] + (double) samples[size / 2]) / 2;
        size = 0;
        if (!Double.isNaN(previousMedian)) {
            double tolerance = Math.max(previousMedian * 0.10, 20_000);
            stableWindows = Math.abs(median - previousMedian) <= tolerance ? stableWindows + 1 : 0;
        }
        previousMedian = median;
    }

    boolean stable() {
        return rounds >= MIN_ROUNDS && rounds % WINDOW == 0 && stableWindows >= 2;
    }
}
