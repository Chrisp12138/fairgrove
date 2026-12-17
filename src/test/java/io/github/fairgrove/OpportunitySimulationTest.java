package io.github.fairgrove;

import io.github.fairgrove.AlgorithmSimulationTest.Metrics;
import io.github.fairgrove.AlgorithmSimulationTest.Scenario;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static io.github.fairgrove.AlgorithmSimulationTest.SEEDS;
import static org.junit.jupiter.api.Assertions.*;

class OpportunitySimulationTest {
    private static final List<Double> TOLERANCES = List.of(0.0, 0.025, 0.05, 0.10, 0.20, 0.30);

    @Test
    void compareToleranceBands() {
        System.out.println("| Scenario | Tolerance | Filled% | Fixed% | Certain% | Competing | Partial% | Bits | MAE | MaxAE | J | Loss | Repeat% | Streak |");
        System.out.println("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");
        for (Scenario scenario : List.of(Scenario.FIXED, Scenario.JOIN, Scenario.RETURN,
                Scenario.CHURN, Scenario.VARIABLE, Scenario.STAGES, Scenario.CLOSE)) {
            Summary strict = null;
            for (double tolerance : TOLERANCES) {
                Summary summary = new Summary();
                for (int seed = 1; seed <= SEEDS; seed++) {
                    run(scenario, seed, tolerance, summary);
                }
                System.out.println(summary.row(scenario, tolerance));
                assertEquals(summary.requested, summary.completed);
                if (tolerance == 0) {
                    strict = summary;
                    assertEquals(0, summary.loss / summary.stages, 1e-9);
                } else if (scenario == Scenario.CHURN && tolerance == 0.05) {
                    assertNotNull(strict);
                    assertTrue(summary.fixed <= 0.15 * summary.rounds);
                    assertTrue(summary.meanDeviation <= 1.05 * strict.meanDeviation);
                    assertTrue(summary.maxDeviation <= 1.10 * strict.maxDeviation);
                }
            }
        }
    }

    private void run(Scenario scenario, int seed, double tolerance, Summary summary) {
        List<Integer> members = IntStream.range(0, scenario.size).boxed().collect(Collectors.toList());
        Metrics metrics = new Metrics(scenario.size);
        var builder = Forest.<Integer>builder().opportunityBalanced(tolerance).random(new Random(seed));
        if (scenario == Scenario.CLOSE) {
            for (int key : members) {
                metrics.expected[key] = (key - 49.5) * 0.0001;
            }
            builder.store(new OpportunityFixture(scenario.size, key -> metrics.expected[key]));
        }
        Forest<Integer> forest = builder.build();
        forest.registerAll(scenario == Scenario.JOIN ? members.subList(0, 3) : members);
        Random schedule = new Random(10000L + seed);
        for (int round = 1; round <= scenario.rounds; round++) {
            DrawResult<Integer> result;
            if (scenario == Scenario.STAGES) {
                result = AlgorithmSimulationTest.stagedDraw(forest, members, metrics, round, true);
            } else {
                List<Integer> pool = scenario.pool(members, round, schedule);
                int count = scenario.count(schedule);
                result = forest.draw(DrawRequest.<Integer>of(count).currentCandidates(pool).diagnostics().build());
                metrics.stage(pool, result.sampled());
                metrics.record(round, pool, count, result.selected());
            }
            summary.record(result);
        }
        var entries = forest.snapshot().entries();
        for (int key : members) {
            assertEquals(metrics.deviation(key), entries.get(key).getOpportunityBalance(), 1e-8);
        }
        summary.requested += metrics.requested;
        summary.completed += metrics.completed;
        summary.meanDeviation += metrics.meanDeviation();
        summary.maxDeviation += metrics.maxDeviation();
        summary.repeat += (double) metrics.repeated / metrics.repeatDenominator;
        summary.streak += metrics.longestStreak;
    }

    private static final class Summary {
        int rounds;
        int fixed;
        int stages;
        int sampled;
        int certain;
        int eligible;
        int partial;
        int requested;
        int completed;
        double entropy;
        double cost;
        double loss;
        double meanDeviation;
        double maxDeviation;
        double repeat;
        int streak;

        void record(DrawResult<Integer> result) {
            rounds++;
            int determined = 0;
            for (var stage : result.opportunityStages()) {
                if (stage.sampledCount() == 0) {
                    continue;
                }
                stages++;
                sampled += stage.sampledCount();
                eligible += stage.eligibleCount();
                certain += stage.determinedCount();
                determined += stage.determinedCount();
                int slots = stage.competitionSlots();
                int band = stage.competitionCount();
                for (int index = 1; index <= Math.min(slots, band - slots); index++) {
                    entropy += Math.log((band - index + 1.0) / index) / Math.log(2);
                }
                recordCost(stage);
            }
            if (determined == result.sampled().size()) {
                fixed++;
            }
        }

        void recordCost(OpportunityStage<Integer> stage) {
            double[] before = new double[stage.eligibleCount()];
            int position = 0;
            double actual = 0;
            double totalChange = 0;
            double probability = 0;
            for (var detail : stage.details().values()) {
                if (detail.fairShare() == 0) {
                    continue;
                }
                if (detail.probability() > 0 && detail.probability() < 1) {
                    partial++;
                }
                probability += detail.probability();
                before[position++] = detail.balanceBefore();
                actual += detail.balanceAfter() * detail.balanceAfter();
                totalChange += detail.balanceAfter() - detail.balanceBefore();
            }
            assertEquals(0, totalChange, 1e-9);
            assertEquals(stage.sampledCount(), probability, 1e-9);
            assertEquals(before.length, position);
            Arrays.sort(before);
            double optimum = 0;
            for (int index = 0; index < before.length; index++) {
                double after = before[index] + stage.fairShare() - (index >= before.length - stage.sampledCount() ? 1 : 0);
                optimum += after * after;
            }
            assertTrue(actual >= optimum - 1e-9);
            cost += actual;
            loss += Math.max(0, actual - optimum);
        }

        String row(Scenario scenario, double tolerance) {
            return String.format(Locale.ROOT,
                    "| %s | %.3f | %.2f | %.2f | %.2f | %.2f | %.2f | %.3f | %.5f | %.5f | %.5f | %.5f | %.2f | %.2f |",
                    scenario, tolerance, 100.0 * completed / requested, 100.0 * fixed / rounds,
                    100.0 * certain / sampled, (double) partial / rounds, 100.0 * partial / eligible,
                    entropy / rounds, meanDeviation / SEEDS, maxDeviation / SEEDS,
                    cost / stages, loss / stages, 100 * repeat / SEEDS, (double) streak / SEEDS);
        }
    }
}
