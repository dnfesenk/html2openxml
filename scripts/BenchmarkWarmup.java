import java.util.Arrays;

/** Tracks consecutive stable windows for one benchmark case. All times are in nanoseconds. */
final class BenchmarkWarmup {
    static final int MAX_ADAPTIVE_ROUNDS = 90;
    private static final int MIN_ROUNDS = 30;
    private static final int WINDOW = 5;

    private final long[] samples = new long[WINDOW];
    private int rounds;
    private int size;
    private int stableWindows;
    private double previousMedian = Double.NaN;
    private double referenceMedian = Double.NaN;

    void record(long nanos, boolean usable) {
        if (usable) {
            samples[size++] = nanos;
        }
        if (++rounds % WINDOW != 0) {
            return;
        }
        if (size < 3) {
            // A minority of the window cannot establish stability.
            previousMedian = Double.NaN;
            stableWindows = 0;
            size = 0;
            return;
        }
        Arrays.sort(samples, 0, size);
        double median = percentile(samples, size, 0.5);
        size = 0;
        // Also compare with the start of the streak to catch gradual drift.
        if (closeTo(median, previousMedian) && closeTo(median, referenceMedian)) {
            stableWindows++;
        } else {
            referenceMedian = median;
            stableWindows = 0;
        }
        previousMedian = median;
    }

    private static boolean closeTo(double median, double reference) {
        return Math.abs(median - reference) <= Math.max(reference * 0.10, 20_000);
    }

    // Interpolate within the populated part of a sorted buffer.
    static double percentile(long[] sorted, int length, double fraction) {
        double index = fraction * (length - 1);
        long lower = sorted[(int) index];
        long upper = sorted[(int) Math.ceil(index)];
        return lower + (upper - lower) * (index - (int) index);
    }

    boolean stable() {
        return rounds >= MIN_ROUNDS && rounds % WINDOW == 0 && stableWindows >= 2;
    }
}
