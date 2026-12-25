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

        // GC affects a majority of samples. The remaining pair has a median of 1.1 ms.
        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= 30; i++) {
            if (i <= 25) {
                warmup.record(1_000_000, true);
            } else if (i <= 28) {
                warmup.record(9_000_000, false);
            } else {
                warmup.record(i == 29 ? 900_000 : 1_300_000, true);
            }
        }
        check(warmup.stable(), "ignore GC and include the 10% boundary", 30);

        warmup = new BenchmarkWarmup();
        for (int i = 1; i <= BenchmarkWarmup.MAX_ROUNDS; i++) {
            warmup.record(100_000, i % 15 > 5);
            check(!warmup.stable(), "empty windows interrupt stability", i);
        }
    }

    private static void check(boolean condition, String rule, int round) {
        if (!condition) {
            throw new AssertionError(rule + " at round " + round);
        }
    }
}
