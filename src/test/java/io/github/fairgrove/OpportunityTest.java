package io.github.fairgrove;

import io.github.fairgrove.OpportunityDetail.Category;
import org.junit.jupiter.api.Test;

import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class OpportunityTest {
    private static final double DELTA = 1e-10;

    private Forest<Integer> seeded(double tolerance, double... balances) {
        var store = new OpportunityFixture(balances.length, index -> balances[index]);
        return Forest.<Integer>builder().store(store).random(new Random(42)).opportunityBalanced(tolerance).build();
    }

    private OpportunityStage<Integer> stage(Forest<Integer> forest, int count) {
        return forest.draw(DrawRequest.<Integer>of(count).diagnostics().build()).opportunityStages().get(0);
    }

    @Test
    void zeroToleranceMatchesTheReleasedSeedTrace() {
        List<String> ids = List.of("A", "B", "C", "D");
        for (boolean explicit : List.of(false, true)) {
            var builder = Forest.<String>builder().random(new Random(42));
            var forest = (explicit ? builder.opportunityBalanced(0) : builder.opportunityBalanced()).build();
            StringBuilder trace = new StringBuilder();
            for (int turn = 1; turn <= 40; turn++) {
                Set<String> chosen = forest.drawFromCurrent(1, turn <= 30 ? ids.subList(0, 3) : ids);
                if (turn > 30) {
                    trace.append(chosen.iterator().next());
                }
            }
            assertEquals("CABDADBCBC", trace.toString());
        }
    }

    @Test
    void validatesToleranceAndClearsItOnModeChanges() {
        for (double invalid : List.of(-0.1, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> Forest.opportunityBalanced(List.of(1), invalid));
        }
        assertEquals(0.05, Forest.opportunityBalanced(List.of(1), 0.05).snapshot().opportunityTolerance());
        var builder = Forest.<Integer>builder();
        assertEquals(0, builder.opportunityBalanced(0.5).cooldown(3).build().snapshot().opportunityTolerance());
        assertEquals(0, builder.opportunityBalanced(0.5).opportunityBalanced().build().snapshot().opportunityTolerance());
        assertEquals(0, builder.cooldown(3).opportunityBalanced(0.5).build().snapshot().cooldownRounds());
    }

    @Test
    void quantizedBandIncludesBothEdgesAndOnlyTheEdges() {
        var stage = stage(seeded(0.05, 0.6500000006, 0.6500000004, 0.60, 0.5499999996, 0.5499999994), 3);
        assertEquals(1, stage.stageIndex());
        assertEquals(5, stage.eligibleCount());
        assertEquals(3, stage.sampledCount());
        assertEquals(0.6, stage.fairShare());
        assertEquals(0.6, stage.threshold().orElseThrow());
        assertEquals(0.05, stage.tolerance());
        assertEquals(1, stage.priorityCount());
        assertEquals(3, stage.competitionCount());
        assertEquals(2, stage.competitionSlots());
        assertEquals(1, stage.determinedCount());
        assertEquals(Category.PRIORITY, stage.details().get(0).category());
        assertEquals(1, stage.details().get(0).probability());
        assertEquals(Category.LOW_PRIORITY, stage.details().get(4).category());
        assertEquals(0, stage.details().get(4).probability());
        for (int key : List.of(1, 2, 3)) {
            assertEquals(Category.COMPETITION, stage.details().get(key).category());
            assertEquals(2.0 / 3, stage.details().get(key).probability());
        }
        assertEquals(2, stage(seeded(0, 0, 0.0000000005, 0.0000000006), 2).competitionCount());
        var exact = stage(seeded(0, 0.5, 0.3, 0.3, 0.1), 3);
        assertEquals(3, exact.determinedCount());
        assertEquals(2, exact.competitionCount());
        assertEquals(1, exact.details().get(1).probability());
    }

    @Test
    void saturatedBoundariesDoNotWrap() {
        assertEquals(2, stage(seeded(0.05, 9.22337203685e9, 9.22337203684e9, 0), 1).competitionCount());
        assertEquals(2, stage(seeded(0.05, 0, -9.22337203684e9, -9.22337203685e9), 2).competitionCount());
        assertEquals(3, stage(seeded(Double.MAX_VALUE, 9.2e9, 0, -9.2e9), 1).competitionCount());
    }

    @Test
    void reservoirIsUniformOverSubsetsAndPreviewDoesNotCommit() {
        var forest = seeded(0.05, 0.8, 0.61, 0.60, 0.59, 0.57, 0.1);
        var request = DrawRequest.<Integer>of(3).build();
        int[] subsets = new int[16];
        for (int round = 0; round < 30000; round++) {
            var result = forest.preview(request);
            assertTrue(result.selected().contains(0));
            assertFalse(result.selected().contains(5));
            int mask = 0;
            for (int key : result.selected()) {
                if (key > 0) {
                    mask |= 1 << (key - 1);
                }
            }
            subsets[mask]++;
        }
        for (int mask = 0; mask < subsets.length; mask++) {
            if (Integer.bitCount(mask) == 2) {
                assertEquals(5000, subsets[mask], 250);
            }
        }
        assertEquals(0, forest.snapshot().round());
    }

    @Test
    void noThresholdForEmptyZeroOrFullSelections() {
        for (double tolerance : List.of(0.0, 0.05)) {
            var forest = seeded(tolerance, 0.7, -0.7);
            var before = forest.snapshot();
            var zero = stage(forest, 0);
            assertEquals(2, zero.eligibleCount());
            assertEquals(0, zero.fairShare());
            assertEquals(Category.NO_SLOTS, zero.details().get(0).category());
            assertEquals(before.version(), forest.snapshot().version());
            var full = stage(forest, Integer.MAX_VALUE);
            assertEquals(2, full.determinedCount());
            assertEquals(1, full.fairShare());
            assertEquals(Category.ALL_SELECTED, full.details().get(1).category());
            assertEquals(before.entries(), forest.snapshot().entries());
            var empty = stage(seeded(tolerance), 1);
            assertEquals(0, empty.eligibleCount());
            assertEquals(0, empty.fairShare());
            assertEquals(0, empty.meanAbsoluteDeviation());
            assertEquals(0, empty.maxAbsoluteDeviation());
            for (var stage : List.of(empty, zero, full)) {
                assertTrue(stage.threshold().isEmpty());
                assertEquals(0, stage.priorityCount());
                assertEquals(0, stage.competitionCount());
                assertEquals(0, stage.competitionSlots());
            }
        }
    }

    @Test
    void scopeAndAppointmentsAreNotRandomOpportunities() {
        Forest<String> forest = Forest.<String>builder().opportunityBalanced(0.05)
                .initialWeights(Map.of("out", 1.0, "zero", 0.0)).appoint(Set.of("global")).build();
        var result = forest.draw(DrawRequest.<String>of(3).currentCandidates(
                List.of("global", "required", "excluded", "zero", "left", "right"))
                .appoint(List.of("required")).exclude(List.of("excluded")).diagnostics().strict().build());
        var stage = result.opportunityStages().get(0);
        assertEquals(2, stage.eligibleCount());
        assertEquals(1, stage.sampledCount());
        assertEquals(0, stage.determinedCount());
        assertEquals(0.5, stage.meanAbsoluteDeviation());
        assertEquals(0.5, stage.maxAbsoluteDeviation());
        assertEquals(6, stage.details().size());
        assertFalse(stage.details().containsKey("out"));
        assertEquals(DrawResult.Reason.OUT_OF_SCOPE, result.reasons().get("out"));
        assertEquals(DrawResult.Reason.NON_POSITIVE_WEIGHT, result.reasons().get("zero"));
        assertEquals(DrawResult.Reason.EXCLUDED, result.reasons().get("excluded"));
        for (String key : List.of("required", "global", "excluded", "zero")) {
            var detail = stage.details().get(key);
            assertEquals(Category.NOT_PARTICIPATING, detail.category());
            assertEquals(0, detail.fairShare());
            assertEquals(0, detail.balanceAfter());
            assertEquals(result.appointed().contains(key), detail.selected());
            assertEquals(detail.selected() ? 1 : 0, detail.probability());
        }
        assertThrows(UnsupportedOperationException.class, () -> result.opportunityStages().clear());
        assertThrows(UnsupportedOperationException.class, () -> stage.details().clear());
        assertTrue(forest.draw(DrawRequest.<String>of(1).build()).opportunityStages().isEmpty());
        var other = Forest.balanced(List.of(1));
        assertTrue(other.draw(DrawRequest.<Integer>of(1).diagnostics().build()).opportunityStages().isEmpty());
        try (var session = other.session().diagnostics()) {
            session.fillTo(1);
            assertTrue(session.commit().opportunityStages().isEmpty());
        }
    }

    @Test
    void stagesSeeProvisionalBalancesAndCommitOnce() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        var forest = SynchronizedForest.of(Forest.<String>builder().store(store).opportunityBalanced(0.05).build());
        var members = List.of("A", "B", "C", "D");
        try (var session = forest.session(members)) {
            assertThrows(IllegalArgumentException.class, () -> session.select(List.of("out")));
            session.diagnostics().select(List.of("D"));
            assertThrows(IllegalStateException.class, session::diagnostics);
            session.select(List.of("D"));
            String first = session.drawFrom(1, List.of("A", "B", "out")).iterator().next();
            String missed = first.equals("A") ? "B" : "A";
            assertEquals(Set.of(missed), session.drawFrom(1, members));
            session.fillTo(4);
            assertEquals(0, store.loadState().version());
            var result = session.commit();
            var stages = result.opportunityStages();
            assertEquals(5, stages.size());
            assertEquals(4, result.selectedCount());
            assertTrue(result.reasons().isEmpty());
            assertEquals(1, stages.get(0).details().get("D").probability());
            assertEquals(0, stages.get(1).details().get("D").probability());
            assertEquals(0, stages.get(1).sampledCount());
            assertEquals(2, stages.get(2).details().size());
            var overlap = stages.get(3);
            assertEquals(4, overlap.stageIndex());
            assertEquals(2, overlap.eligibleCount());
            assertEquals(0.5, overlap.details().get(missed).balanceBefore());
            assertEquals(0, overlap.details().get(missed).balanceAfter());
            assertEquals(-0.5, overlap.details().get(first).balanceAfter());
            assertEquals(0, overlap.details().get(first).probability());
            assertEquals(1, overlap.determinedCount());
            assertEquals(0.25, overlap.meanAbsoluteDeviation());
            assertEquals(0.5, overlap.maxAbsoluteDeviation());
            assertEquals(0.5, stages.get(4).details().get("C").balanceAfter());
            var snapshot = forest.snapshot();
            stages.get(4).details().forEach((key, detail) ->
                    assertEquals(detail.balanceAfter(), snapshot.entries().get(key).getOpportunityBalance()));
        }
        assertEquals(1, store.loadState().version());
        assertEquals(1, store.loadState().round());
    }

    @Test
    void previewDiagnosticsAndCommitConsumeNoAdditionalRandomness() {
        for (double tolerance : List.of(0.0, 0.05)) {
            var plain = seeded(tolerance);
            var diagnosed = seeded(tolerance);
            for (int round = 0; round < 150; round++) {
                List<Integer> pool = round % 3 == 0 ? List.of(2, 3, 4) : List.of(1, 2, 3, 4, 5);
                var expected = plain.drawFromCurrent(2, pool);
                var before = diagnosed.snapshot();
                var preview = diagnosed.preview(DrawRequest.<Integer>of(2).currentCandidates(pool).diagnostics().build());
                assertEquals(before.entries(), diagnosed.snapshot().entries());
                assertEquals(before.version(), diagnosed.snapshot().version());
                assertEquals(List.copyOf(expected), List.copyOf(preview.selected()));
                assertSame(preview, diagnosed.commit(preview));
                var actual = diagnosed.snapshot();
                assertEquals(plain.snapshot().entries(), actual.entries());
                preview.opportunityStages().get(0).details().forEach((key, detail) ->
                        assertEquals(detail.balanceAfter(), actual.entries().get(key).getOpportunityBalance()));
            }
            var restored = Forest.restore(diagnosed.snapshot());
            assertEquals(tolerance, restored.snapshot().opportunityTolerance());
            assertEquals(diagnosed.snapshot().entries(), restored.snapshot().entries());
            assertEquals(tolerance, stage(restored, 1).tolerance());
        }
    }

    @Test
    void sessionDiagnosticsDoNotChangeDrawOrderOrBalances() {
        var pool = List.of(0, 1, 2, 3, 4, 5, 6, 7);
        for (double tolerance : List.of(0.0, 0.05, 0.3)) {
            var plain = seeded(tolerance);
            var diagnosed = seeded(tolerance);
            for (int round = 0; round < 100; round++) {
                try (var left = plain.session(pool); var right = diagnosed.session(pool).diagnostics()) {
                    assertEquals(left.select(List.of(0)), right.select(List.of(0)));
                    assertEquals(left.drawFrom(1, pool.subList(0, 4)), right.drawFrom(1, pool.subList(0, 4)));
                    assertEquals(left.drawFrom(2, pool.subList(2, 7)), right.drawFrom(2, pool.subList(2, 7)));
                    assertEquals(left.fillTo(5), right.fillTo(5));
                    var expected = left.commit();
                    var actual = right.commit();
                    assertTrue(expected.opportunityStages().isEmpty());
                    assertEquals(4, actual.opportunityStages().size());
                    assertEquals(List.copyOf(expected.selected()), List.copyOf(actual.selected()));
                    assertEquals(plain.snapshot().entries(), diagnosed.snapshot().entries());
                }
            }
        }
    }

    @Test
    void failedAbandonedAndConflictingDrawsAreAtomic() throws Exception {
        InMemoryForestStore<Integer> store = new InMemoryForestStore<>();
        var builder = Forest.<Integer>builder().opportunityBalanced(0.05).store(store);
        var left = builder.build();
        var right = builder.build();
        assertThrows(IllegalArgumentException.class, () -> left.draw(DrawRequest.<Integer>of(2)
                .currentCandidates(List.of(1)).strict().diagnostics().build()));
        try (var session = left.session(List.of(1, 2)).diagnostics()) {
            session.fillTo(1);
        }
        assertEquals(0, left.snapshot().version());
        assertTrue(store.loadAll().isEmpty());
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> first = () -> commitSession(left, 1);
            Callable<Boolean> second = () -> commitSession(right, 2);
            var outcomes = executor.invokeAll(List.of(first, second));
            boolean won = outcomes.get(0).get();
            assertNotEquals(won, outcomes.get(1).get());
            assertTrue((won ? right : left).snapshot().entries().isEmpty());
            assertEquals((won ? left : right).snapshot().entries(), builder.build().snapshot().entries());
            assertEquals(1, store.loadState().version());
            assertEquals(2, store.loadAll().size());
        } finally {
            executor.shutdownNow();
        }
    }

    private boolean commitSession(Forest<Integer> forest, int key) {
        try (var session = forest.session(List.of(0, key)).diagnostics()) {
            session.fillTo(1);
            session.commit();
            return true;
        } catch (ConcurrentModificationException conflict) {
            return false;
        }
    }

    @Test
    void exhaustiveSmallPoolsRespectOptimalityConservationAndLossBound() {
        for (int pattern = 0; pattern < 81; pattern++) {
            double[] balances = new double[4];
            int code = pattern;
            for (int index = 0; index < balances.length; index++) {
                balances[index] = (code % 3 - 1) * 0.05;
                code /= 3;
            }
            for (int count = 1; count < balances.length; count++) {
                double optimum = Double.POSITIVE_INFINITY;
                int best = 0;
                for (int mask = 0; mask < 16; mask++) {
                    if (Integer.bitCount(mask) == count) {
                        double cost = cost(balances, mask, count);
                        if (cost < optimum) {
                            optimum = cost;
                            best = mask;
                        }
                    }
                }
                for (double tolerance : List.of(0.0, 0.05, 0.10)) {
                    var stage = stage(seeded(tolerance, balances), count);
                    int chosen = 0;
                    int mandatory = 0;
                    int allowed = 0;
                    double change = 0;
                    double probability = 0;
                    for (int index = 0; index < balances.length; index++) {
                        var detail = stage.details().get(index);
                        change += detail.balanceAfter() - balances[index];
                        probability += detail.probability();
                        if (detail.selected()) {
                            chosen |= 1 << index;
                        }
                        if (detail.probability() == 1) {
                            mandatory |= 1 << index;
                        }
                        if (detail.probability() > 0) {
                            allowed |= 1 << index;
                        }
                    }
                    assertEquals(0, change, DELTA);
                    assertEquals(count, probability, DELTA);
                    assertEquals(mandatory, chosen & mandatory);
                    assertEquals(chosen, chosen & allowed);
                    assertEquals(count, Integer.bitCount(chosen));
                    for (int mask = 0; mask < 16; mask++) {
                        if (Integer.bitCount(mask) == count && (mask & mandatory) == mandatory && (mask & allowed) == mask) {
                            double loss = cost(balances, mask, count) - optimum;
                            int replacements = Integer.bitCount(mask & ~best);
                            assertTrue(loss <= 4 * replacements * tolerance + DELTA);
                            if (tolerance == 0) {
                                assertEquals(0, loss, DELTA);
                            }
                        }
                    }
                }
            }
        }
    }

    private double cost(double[] balances, int mask, int count) {
        double sum = 0;
        for (int index = 0; index < balances.length; index++) {
            double after = balances[index] + (double) count / balances.length - ((mask >> index) & 1);
            sum += after * after;
        }
        return sum;
    }
}
