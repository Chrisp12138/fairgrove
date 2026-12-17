package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class AlgorithmSimulationTest {
    static final int SEEDS = 30;
    private static final int WINDOW = 10;
    private static final List<Integer> WEIGHTS = List.of(1, 3, 6);

    enum Scenario {
        FIXED(100, 1000), JOIN(4, 40), RETURN(20, 160), CHURN(100, 500),
        VARIABLE(100, 500), WEIGHTED(3, 10000), STAGES(20, 200), SHORTAGE(10, 300), CLOSE(100, 500);

        final int size;
        final int rounds;

        Scenario(int size, int rounds) {
            this.size = size;
            this.rounds = rounds;
        }

        List<Integer> pool(List<Integer> members, int round, Random schedule) {
            switch (this) {
                case JOIN:
                    return round <= 30 ? members.subList(0, 3) : members;
                case RETURN:
                    return round > 40 && round <= 140 ? members.subList(5, 20) : members;
                case CHURN:
                    List<Integer> shuffled = new ArrayList<>(members);
                    Collections.shuffle(shuffled, schedule);
                    return shuffled.subList(0, 30 + schedule.nextInt(51));
                default:
                    return members;
            }
        }

        int count(Random schedule) {
            switch (this) {
                case JOIN: return 1;
                case RETURN: return 2;
                case VARIABLE: return 1 + schedule.nextInt(10);
                case SHORTAGE: return 4;
                default: return 10;
            }
        }
    }

    private enum Algorithm {
        Random, Adaptive, Balanced, Opportunity, Cooldown, Rotating, Context, Weighted;

        Forest<Integer> build(int seed) {
            Forest.Builder<Integer> builder = Forest.<Integer>builder().random(new Random(seed));
            switch (this) {
                case Random:
                    return builder.uniform().build();
                case Adaptive:
                    return builder.adaptive().build();
                case Balanced:
                    return builder.balanced().build();
                case Opportunity:
                    return builder.opportunityBalanced().build();
                case Cooldown:
                    return builder.cooldown(2).build();
                case Rotating:
                    return builder.rules(ForestRules.rotate(9)).build();
                case Context:
                    return builder.rules(RotationRules.proportionalToDrawCount(1)).build();
                default:
                    throw new IllegalStateException("Weighted uses the stateless sampler");
            }
        }
    }

    @Test
    void simulate() {
        List<String> rows = new ArrayList<>();
        List<String> details = new ArrayList<>();
        for (Scenario scenario : Scenario.values()) {
            for (Algorithm algorithm : algorithms(scenario)) {
                List<Metrics> runs = new ArrayList<>();
                for (int seed = 1; seed <= SEEDS; seed++) {
                    runs.add(run(scenario, algorithm, seed));
                }
                rows.add(summary(scenario, algorithm, runs));
                if (scenario == Scenario.WEIGHTED) {
                    for (int key = 0; key < WEIGHTS.size(); key++) {
                        int member = key;
                        details.add(String.format(Locale.ROOT, "Weight %d: %.3f%%", WEIGHTS.get(key),
                                mean(runs, run -> 100.0 * run.counts[member] / run.completed)));
                    }
                } else if (scenario == Scenario.JOIN) {
                    details.add(String.format(Locale.ROOT, "JOIN %s: %.3f", algorithm, mean(runs, run -> run.counts[3])));
                }
            }
        }
        System.out.println("| Scenario | Algorithm | Actual/Target | Filled% | Coverage% | First | Range | SD | Repeat% | Streak | MAE | MaxAE |");
        System.out.println("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        rows.forEach(System.out::println);
        details.forEach(System.out::println);
    }

    private List<Algorithm> algorithms(Scenario scenario) {
        switch (scenario) {
            case CLOSE:
                return List.of();
            case FIXED:
                return List.of(Algorithm.Random, Algorithm.Adaptive, Algorithm.Balanced,
                        Algorithm.Opportunity, Algorithm.Cooldown, Algorithm.Rotating, Algorithm.Context);
            case WEIGHTED:
                return List.of(Algorithm.Weighted);
            case SHORTAGE:
                return List.of(Algorithm.Cooldown);
            default:
                return List.of(Algorithm.Random, Algorithm.Adaptive, Algorithm.Balanced, Algorithm.Opportunity);
        }
    }

    private Metrics run(Scenario scenario, Algorithm algorithm, int seed) {
        List<Integer> members = IntStream.range(0, scenario.size).boxed().collect(Collectors.toList());
        Metrics metrics = new Metrics(scenario.size);
        if (scenario == Scenario.WEIGHTED) {
            Random random = new Random(seed);
            for (int round = 1; round <= scenario.rounds; round++) {
                List<Integer> picked = WeightedSampler.sampleWithoutReplacement(members, WEIGHTS::get, 1, random);
                metrics.weighted(picked.get(0));
                metrics.record(round, members, 1, picked);
            }
            for (int key : members) {
                assertEquals(WEIGHTS.get(key) / 10.0, metrics.counts[key] / (double) scenario.rounds, 0.03);
            }
            return metrics;
        }

        Forest<Integer> forest = algorithm.build(seed);
        forest.registerAll(scenario == Scenario.JOIN ? members.subList(0, 3) : members);
        Random schedule = new Random(10000L + seed);
        for (int round = 1; round <= scenario.rounds; round++) {
            if (scenario == Scenario.STAGES) {
                stagedDraw(forest, members, metrics, round, false);
                continue;
            }
            List<Integer> pool = scenario.pool(members, round, schedule);
            int count = scenario.count(schedule);
            Set<Integer> picks = forest.drawFromCurrent(count, pool);
            assertTrue(picks.size() <= count);
            if (algorithm == Algorithm.Opportunity || algorithm == Algorithm.Balanced) {
                assertEquals(count, picks.size());
            }
            metrics.stage(pool, picks);
            metrics.record(round, pool, count, picks);
        }
        if (algorithm == Algorithm.Opportunity) {
            var entries = forest.snapshot().entries();
            double sum = 0;
            for (int key : members) {
                double actual = entries.get(key).getOpportunityBalance();
                assertTrue(Double.isFinite(actual));
                assertEquals(metrics.deviation(key), actual, 1e-8);
                sum += actual;
            }
            assertEquals(0, sum, 1e-8);
        }
        if (scenario == Scenario.FIXED && (algorithm == Algorithm.Balanced || algorithm == Algorithm.Opportunity)) {
            assertEquals(10, metrics.firstCoverage);
            assertEquals(0, metrics.range());
        }
        if (scenario == Scenario.JOIN && algorithm == Algorithm.Balanced) {
            assertEquals(10, metrics.counts[3]);
        }
        if (scenario == Scenario.JOIN && algorithm == Algorithm.Opportunity) {
            assertTrue(metrics.counts[3] == 2 || metrics.counts[3] == 3);
        }
        if (scenario == Scenario.SHORTAGE) {
            assertEquals(1000, metrics.completed);
            assertEquals(0, metrics.repeated);
        }
        return metrics;
    }

    static DrawResult<Integer> stagedDraw(Forest<Integer> forest, List<Integer> members, Metrics metrics,
                                          int round, boolean diagnostics) {
        try (DrawSession<Integer> session = forest.session(members)) {
            if (diagnostics) {
                session.diagnostics();
            }
            session.select(List.of(0));
            for (int start : List.of(0, 5)) {
                List<Integer> group = new ArrayList<>(members.subList(start, start + 10));
                group.removeAll(session.selected());
                metrics.stage(group, session.drawFrom(2, members.subList(start, start + 10)));
            }
            List<Integer> remaining = new ArrayList<>(members);
            remaining.removeAll(session.selected());
            metrics.stage(remaining, session.fillTo(6));
            DrawResult<Integer> result = session.commit();
            assertEquals(Set.of(0), result.appointed());
            assertEquals(6, result.selectedCount());
            metrics.record(round, members, 6, result.selected());
            return result;
        }
    }

    private String summary(Scenario scenario, Algorithm algorithm, List<Metrics> runs) {
        double target = mean(runs, run -> run.requested);
        double actual = mean(runs, run -> run.completed);
        double filled = mean(runs, run -> 100.0 * run.completed / run.requested);
        if (scenario != Scenario.SHORTAGE) {
            assertEquals(100.0, filled, 1e-9);
        }
        double first = mean(runs, run -> run.firstCoverage);
        long complete = runs.stream().filter(run -> run.firstCoverage > 0).count();
        String firstCoverage = complete < runs.size()
                ? complete + "/" + runs.size() + " runs" : String.format(Locale.ROOT, "%.2f", first);
        return String.format(Locale.ROOT,
                "| %s | %s | %.1f/%.1f | %.2f | %.2f | %s | %.2f | %.2f | %.2f | %.2f | %.3f | %.3f |",
                scenario, algorithm, actual, target, filled,
                mean(runs, run -> 100 * run.coverage * WINDOW / scenario.rounds), firstCoverage,
                mean(runs, Metrics::range), mean(runs, Metrics::standardDeviation),
                mean(runs, run -> 100.0 * run.repeated / run.repeatDenominator),
                mean(runs, run -> run.longestStreak), mean(runs, Metrics::meanDeviation),
                mean(runs, Metrics::maxDeviation));
    }

    private double mean(List<Metrics> runs, java.util.function.ToDoubleFunction<Metrics> metric) {
        return runs.stream().mapToDouble(metric).average().orElseThrow();
    }

    static final class Metrics {
        final int[] counts;
        final int[] streak;
        final int[] randomCounts;
        final double[] expected;
        final Set<Integer> available = new LinkedHashSet<>();
        final Set<Integer> covered = new LinkedHashSet<>();
        int firstCoverage;
        int requested;
        int completed;
        double coverage;
        int repeated;
        int repeatDenominator;
        int longestStreak;

        Metrics(int size) {
            counts = new int[size];
            streak = new int[size];
            randomCounts = new int[size];
            expected = new double[size];
        }

        void stage(List<Integer> pool, Set<Integer> picks) {
            if (picks.isEmpty()) {
                return;
            }
            double share = (double) picks.size() / pool.size();
            for (int key : pool) {
                expected[key] += share;
            }
            for (int key : picks) {
                randomCounts[key]++;
            }
        }

        void weighted(int picked) {
            randomCounts[picked]++;
            for (int key = 0; key < expected.length; key++) {
                expected[key] += WEIGHTS.get(key) / 10.0;
            }
        }

        void record(int round, List<Integer> pool, int count, Collection<Integer> selected) {
            assertTrue(selected.size() <= count);
            requested += count;
            completed += selected.size();
            if (round > 1) {
                repeatDenominator += selected.size();
            }
            for (int key = 0; key < counts.length; key++) {
                if (selected.contains(key)) {
                    if (streak[key] > 0) {
                        repeated++;
                    }
                    counts[key]++;
                    longestStreak = Math.max(longestStreak, ++streak[key]);
                } else {
                    streak[key] = 0;
                }
            }
            if (firstCoverage == 0 && Arrays.stream(counts).min().getAsInt() > 0) {
                firstCoverage = round;
            }
            available.addAll(pool);
            covered.addAll(selected);
            if (round % WINDOW == 0) {
                assertTrue(available.containsAll(covered));
                coverage += (double) covered.size() / available.size();
                available.clear();
                covered.clear();
            }
        }

        double deviation(int key) {
            return expected[key] - randomCounts[key];
        }

        int range() {
            var stats = Arrays.stream(counts).summaryStatistics();
            return stats.getMax() - stats.getMin();
        }

        double standardDeviation() {
            double mean = completed / (double) counts.length;
            return Math.sqrt(Arrays.stream(counts).mapToDouble(value -> (value - mean) * (value - mean))
                    .average().orElseThrow());
        }

        double meanDeviation() {
            return IntStream.range(0, counts.length).mapToDouble(key -> Math.abs(deviation(key)))
                    .average().orElseThrow();
        }

        double maxDeviation() {
            return IntStream.range(0, counts.length).mapToDouble(key -> Math.abs(deviation(key)))
                    .max().orElseThrow();
        }
    }
}
