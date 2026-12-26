/** Deterministic checks for the stopping rule, independent of machine speed. */
public class BenchmarkWarmupTest {
    public static void main(String[] args) {
        var warmup = new BenchmarkWarmup();
        for (int i = 1; i <= 30; i++) {
            warmup.record(100_000, true);
            check(warmup.stable() == (i == 30), "minimum rounds", i);
        }

        // A change in window 5 resets the streak. Two stable comparisons are then required.
        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= 35; i++) {
            warmup.record(i <= 20 ? 100_000 : 120_001, true);
            check(warmup.stable() == (i == 35), "reset after a change", i);
        }

        // Four usable samples have a median of 1.1 ms. Neither middle value is in tolerance.
        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= 25; i++) {
            warmup.record(1_000_000, true);
        }
        warmup.record(9_000_000, false);
        for (long nanos : new long[]{1_350_000, 500_000, 2_000_000, 850_000}) {
            warmup.record(nanos, true);
        }
        check(warmup.stable(), "ignore GC and include the 10% boundary", 30);

        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= BenchmarkWarmup.MAX_ADAPTIVE_ROUNDS; i++) {
            warmup.record(100_000, i % 5 < 2);
            check(!warmup.stable(), "two usable samples are insufficient", i);
        }

        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= 40; i++) {
            // An empty fifth window forces three fresh medians before stopping.
            warmup.record(100_000, (i <= 20 || i > 25) && i % 5 < 3);
            check(warmup.stable() == (i == 40), "recover after an empty window", i);
        }

        warmup = new BenchmarkWarmup();
        for (int i = 0; i < 30; i++) {
            warmup.record(Math.round(1_000_000 * Math.pow(1.09, i / 5)), true);
            check(!warmup.stable(), "gradual drift", i + 1);
        }

        long[] samples = {1, 2, 4, 8, 16, 32};
        double[] expected = {1, 2.5, 6, 14, 32};
        for (int i = 0; i < expected.length; i++) {
            if (BenchmarkWarmup.percentile(samples, samples.length, i / 4.0) != expected[i]) {
                throw new AssertionError("Incorrect percentile " + i * 25);
            }
        }
    }

    private static void check(boolean condition, String rule, int round) {
        if (!condition) {
            throw new AssertionError(rule + " at round " + round);
        }
    }
}
