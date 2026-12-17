package io.github.fairgrove;

import io.github.fairgrove.ForestStore.ForestEntry;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class DynamicForestTest {
    private static final double EPSILON = 1e-9;

    @Test
    void fixedPoolIsBalancedAndOnlyActualOpportunitiesAccrue() {
        List<String> members = List.of("a", "b", "c", "d", "e", "f", "g");
        Forest<String> forest = Forest.<String>builder().opportunityBalanced().random(new Random(7)).build();
        forest.registerAll(members);
        int[] counts = new int[members.size()];
        int total = 0;
        for (int round = 0; round < 3000; round++) {
            int size = 1 + round % 6;
            Set<String> result = forest.draw(size);
            total += size;
            assertEquals(size, result.size());
            result.forEach(key -> counts[members.indexOf(key)]++);
            assertTrue(Arrays.stream(counts).max().getAsInt() - Arrays.stream(counts).min().getAsInt() <= 1);
        }
        for (int index = 0; index < counts.length; index++) {
            assertEquals((double) total / counts.length - counts[index], balance(forest, members.get(index)), EPSILON);
        }
    }

    @Test
    void arrivalsDoNotHaveToCatchUpAndAbsenceDoesNotEarnCredit() {
        Forest<String> forest = Forest.opportunityBalanced(List.of("a", "b", "c"));
        for (int round = 0; round < 30; round++) {
            forest.draw(1);
        }
        assertTrue(forest.drawFrom(1, Set.of("d")).isEmpty());
        List<String> all = List.of("a", "b", "c", "d");
        Set<String> covered = new LinkedHashSet<>();
        for (int round = 0; round < 4; round++) {
            covered.addAll(forest.drawFromCurrent(1, all));
        }
        assertEquals(Set.copyOf(all), covered);
        ForestEntry<String> before = forest.snapshot().entries().get("d");
        for (int round = 0; round < 100; round++) {
            forest.drawFromCurrent(1, List.of("a", "b", "c"));
        }
        assertEquals(before, forest.snapshot().entries().get("d"));
        assertEquals(Set.of("d"), forest.drawFromCurrent(1, List.of("d")));
        assertEquals(before, forest.snapshot().entries().get("d"));
    }

    @Test
    void onlyRandomSlotsAreAccountedFor() {
        Forest<String> forest = Forest.<String>builder().opportunityBalanced().appoint(Set.of("global"))
                .initialWeights(Map.of("zero", 0.0)).build();
        DrawRequest<String> request = DrawRequest.<String>of(3)
                .currentCandidates(List.of("global", "manual", "excluded", "left", "right", "zero"))
                .appoint(List.of("manual")).exclude(List.of("excluded")).strict().diagnostics().build();
        DrawResult<String> result = forest.draw(request);
        assertEquals(Set.of("global", "manual"), result.appointed());
        assertEquals(1, result.sampled().size());
        assertEquals(DrawResult.Reason.EXCLUDED, result.reasons().get("excluded"));
        assertEquals(6, result.reasons().size());
        for (String key : List.of("global", "manual", "excluded", "zero")) {
            assertEquals(0, balance(forest, key));
        }
        for (String key : List.of("left", "right")) {
            assertEquals(result.sampled().contains(key) ? -0.5 : 0.5, balance(forest, key));
        }
        Map<String, ForestEntry<String>> before = forest.snapshot().entries();
        DrawResult<String> shortage = forest.draw(DrawRequest.<String>of(9).build());
        assertEquals(5, shortage.selectedCount());
        assertEquals(before, forest.snapshot().entries());
    }

    @Test
    void scopeArgumentsAreExclusiveAndRejectionDoesNotRegisterEntries() {
        Forest<String> forest = Forest.opportunityBalanced(List.of("old"));
        assertThrows(IllegalArgumentException.class, () ->
                DrawRequest.<String>of(1).candidates(List.of()).currentCandidates(List.of()));
        assertThrows(IllegalArgumentException.class, () ->
                DrawRequest.<String>of(1).currentCandidates(List.of()).candidates(List.of()));
        ForestSnapshot<String> before = forest.snapshot();
        assertThrows(IllegalArgumentException.class, () -> forest.draw(DrawRequest.<String>of(2)
                .currentCandidates(List.of("new")).strict().build()));
        assertThrows(IllegalArgumentException.class, () -> forest.draw(DrawRequest.<String>of(1)
                .currentCandidates(List.of("new")).appoint(List.of("old")).strict().build()));
        assertTrue(forest.drawFromCurrent(0, List.of("new")).isEmpty());
        assertEquals(before.entries(), forest.snapshot().entries());
        assertEquals(before.version(), forest.snapshot().version());
    }

    @Test
    void previewAndRestorationPreserveExactlyTheCommittedBalances() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        Forest<String> forest = Forest.<String>builder().store(store).opportunityBalanced().build();
        forest.register("old");
        DrawRequest<String> request = DrawRequest.<String>of(1)
                .currentCandidates(List.of("new", "old")).build();
        DrawResult<String> preview = forest.preview(request);
        assertEquals(Set.of("old"), forest.weights().keySet());
        assertEquals(1, store.loadState().version());
        forest.commit(preview);
        assertEquals(2, store.loadState().version());
        assertEquals(1, store.loadState().round());
        ForestSnapshot<String> snapshot = forest.snapshot();
        assertEquals(-0.5, balance(forest, preview.selected().iterator().next()));
        Forest<String> restored = Forest.restore(snapshot);
        Forest<String> reopened = Forest.<String>builder().opportunityBalanced().store(store).build();
        assertEquals(snapshot.entries(), reopened.snapshot().entries());
        assertEquals(snapshot.entries(), restored.snapshot().entries());
        assertEquals(Forest.Mode.OPPORTUNITY_BALANCED, restored.snapshot().mode());
        assertTrue(Collections.disjoint(preview.selected(), restored.draw(1)));
        reopened.draw(1);
        assertEquals(restored.snapshot().entries(), reopened.snapshot().entries());
        assertThrows(ConcurrentModificationException.class, () -> forest.commit(preview));
    }

    @Test
    void stageBalancesAffectNextSelectionAndCommitOnlyOnce() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        ForestApi<String> forest = SynchronizedForest.of(Forest.<String>builder()
                .store(store).opportunityBalanced().build());
        forest.register("outside");
        try (DrawSession<String> session = forest.session(List.of("a", "b", "c", "required"))) {
            assertThrows(IllegalArgumentException.class, () -> session.select(List.of("outside")));
            session.select(List.of("required"));
            Set<String> first = session.drawFrom(1, List.of("a", "b", "outside"));
            String missed = first.contains("a") ? "b" : "a";
            assertEquals(Set.of(missed), session.drawFrom(1, List.of("a", "b", "c", "required")));
            assertEquals(Set.of("outside"), forest.weights().keySet());
            assertEquals(1, store.loadState().version());
            assertEquals(Set.of("c"), session.fillTo(6));
            DrawResult<String> result = session.commit();
            assertEquals(2, result.shortfall());
            assertEquals(Set.of("a", "b", "c", "required"), result.selected());
            assertEquals(-0.5, balance(forest, first.iterator().next()));
            assertEquals(0, balance(forest, missed));
            assertEquals(0.5, balance(forest, "c"));
            assertEquals(0, balance(forest, "required"));
            assertEquals(0, balance(forest, "outside"));
        }
        assertEquals(2, store.loadState().version());
        assertEquals(1, store.loadState().round());
    }

    @Test
    void abandonedAndStaleSessionsLeaveNoPendingMembers() {
        Forest<String> forest = Forest.opportunityBalanced(List.of("a"));
        try (DrawSession<String> session = forest.session(List.of("a", "b"))) {
            session.fillTo(1);
        }
        try (DrawSession<String> session = forest.session(List.of("a", "c"))) {
            session.fillTo(1);
            forest.register("other");
            assertThrows(ConcurrentModificationException.class, session::commit);
        }
        assertEquals(Set.of("a", "other"), forest.weights().keySet());
        assertEquals(0, balance(forest, "a"));
    }

    @Test
    void previousModesFreezeAbsenteesAndUseOneUpdatePerSession() {
        Forest<String> adaptive = Forest.adaptive(List.of("old", "away"));
        try (DrawSession<String> session = adaptive.session(List.of("old", "new", "unused"))) {
            session.select(Set.of("new"));
            session.drawFrom(1, List.of("old", "new", "away"));
            session.commit();
        }
        assertEquals(Map.of("old", 0.5, "new", 0.5, "unused", 1.0, "away", 1.0), adaptive.weights());
        Forest<String> cooldown = Forest.cooldown(List.of("a"), 2);
        cooldown.draw(1);
        cooldown.drawFromCurrent(1, List.of("b"));
        assertEquals(2, cooldown.snapshot().entries().get("a").getRemainingCooldown());
        assertTrue(cooldown.drawFromCurrent(1, List.of("a")).isEmpty());
        assertEquals(1, cooldown.snapshot().entries().get("a").getRemainingCooldown());
    }

    @Test
    void synchronizationRemovesHistoryButDoesNotAdvanceRounds() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        ForestApi<String> forest = SynchronizedForest.of(Forest.<String>builder()
                .store(store).opportunityBalanced().build());
        forest.drawFromCurrent(1, List.of("a", "b"));
        double retained = balance(forest, "a");
        forest.sync(List.of("b", "a", "a"));
        assertEquals(1, store.loadState().version());
        forest.sync(List.of("a", "c"));
        assertEquals(2, store.loadState().version());
        assertEquals(1, store.loadState().round());
        assertEquals(Set.of("a", "c"), forest.weights().keySet());
        assertEquals(retained, balance(forest, "a"));
        forest.register("b");
        assertEquals(0, balance(forest, "b"));
        forest.sync(List.of());
        assertTrue(store.loadAll().isEmpty());
        assertTrue(forest.weights().isEmpty());
    }

    @Test
    void unsupportedRemovalIsRejectedBeforeSavingNewMembers() {
        List<ForestEntry<String>> writes = new ArrayList<>();
        ForestStore<String> legacy = new ForestStore<>() {
            public List<ForestEntry<String>> loadAll() {
                return List.of(new ForestEntry<>("a", 1));
            }

            public void saveAll(List<ForestEntry<String>> entries) {
                writes.addAll(entries);
            }
        };
        Forest<String> forest = Forest.<String>builder().store(legacy).build();
        assertThrows(UnsupportedOperationException.class, () -> forest.sync(List.of("b")));
        assertTrue(writes.isEmpty());
        assertEquals(Set.of("a"), forest.weights().keySet());
        forest.sync(List.of("a", "b"));
        assertEquals(1, writes.size());
    }

    @Test
    void concurrentStoresCommitOneRosterAndItsDrawTogether() throws Exception {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        Forest<String> first = Forest.<String>builder().opportunityBalanced().store(store).build();
        Forest<String> second = Forest.<String>builder().opportunityBalanced().store(store).build();
        var executor = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> left = () -> tryDraw(first, "left");
            Callable<Boolean> right = () -> tryDraw(second, "right");
            var results = executor.invokeAll(List.of(left, right));
            boolean won = results.get(0).get();
            assertNotEquals(won, results.get(1).get());
            Forest<String> loser = won ? second : first;
            assertTrue(loser.weights().isEmpty());
            assertThrows(ConcurrentModificationException.class, () -> loser.sync(List.of("new")));
            assertEquals(2, store.loadAll().size());
            assertEquals(1, store.loadState().version());
            assertEquals(1, store.loadState().round());
        } finally {
            executor.shutdownNow();
        }
    }

    private boolean tryDraw(Forest<String> forest, String member) {
        try {
            forest.drawFromCurrent(1, List.of("shared", member));
            return true;
        } catch (ConcurrentModificationException stale) {
            return false;
        }
    }

    @Test
    void balanceMustBeFiniteAndLegacyEntriesDefaultToZero() {
        assertEquals(0, new ForestEntry<>("a", 1, 3, 4).getOpportunityBalance());
        assertEquals(new ForestEntry<>("a", 1), new ForestEntry<>("a", 1, 0, 0, 0));
        assertNotEquals(new ForestEntry<>("a", 1), new ForestEntry<>("a", 1, 0, 0, 0.2));
        for (double invalid : List.of(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> new ForestEntry<>("x", 1, 0, 0, invalid));
            assertThrows(IllegalArgumentException.class, () -> new ForestEntry<>("x", invalid));
        }
    }

    private double balance(ForestApi<String> forest, String key) {
        return forest.snapshot().entries().get(key).getOpportunityBalance();
    }
}
