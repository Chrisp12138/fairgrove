package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OpportunityBenchmark {
    private static final int SLOTS = 100;
    private static final int RUNS = 5;

    @Test
    void measureDrawAndIncrementalWrites() {
        for (int warmup = 0; warmup < 20; warmup++) {
            measure(10_000, 0, false);
            measure(10_000, 0, true);
            measure(10_000, 0.05, false);
            measure(10_000, 0.05, true);
        }
        System.out.println("| Candidates | Tolerance | Diagnostics | Median ms | Changed |");
        System.out.println("|---:|---:|---|---:|---:|");
        for (int size : List.of(10_000, 100_000, 1_000_000)) {
            for (double tolerance : List.of(0.0, 0.05)) {
                for (boolean diagnostics : List.of(false, true)) {
                    measure(size, tolerance, diagnostics);
                    long[] samples = new long[RUNS];
                    for (int run = 0; run < RUNS; run++) {
                        samples[run] = measure(size, tolerance, diagnostics);
                    }
                    Arrays.sort(samples);
                    System.out.printf(Locale.ROOT, "| %d | %.2f | %s | %.3f | %d |%n",
                            size, tolerance, diagnostics, samples[RUNS / 2] / 1e6, size);
                }
            }
        }
    }

    private long measure(int size, double tolerance, boolean diagnostics) {
        var store = new OpportunityFixture(size, key -> ((key * 7919L % size) + 0.5) / size - 0.5);
        var forest = Forest.<Integer>builder().opportunityBalanced(tolerance)
                .store(store).random(new Random(42)).build();
        var builder = DrawRequest.<Integer>of(SLOTS);
        var request = (diagnostics ? builder.diagnostics() : builder).build();
        long start = System.nanoTime();
        var result = forest.draw(request);
        long elapsed = System.nanoTime() - start;
        assertEquals(SLOTS, result.selectedCount());
        assertEquals(size, store.changed);
        assertEquals(diagnostics ? size : 0, result.reasons().size());
        if (diagnostics) {
            assertEquals(size, result.opportunityStages().get(0).details().size());
        }
        return elapsed;
    }
}
