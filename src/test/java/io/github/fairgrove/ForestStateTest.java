package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

class ForestStateTest {

    @Test
    void previewsDoNotWriteAndOnlyOneCanCommit() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        Forest<String> forest = Forest.<String>builder().store(store).balanced().build();
        forest.registerAll(List.of("a", "b", "c"));
        ForestSnapshot<String> start = forest.snapshot();
        DrawResult<String> first = forest.preview(DrawRequest.<String>of(1).build());
        DrawResult<String> replacement = forest.preview(DrawRequest.<String>of(1)
                .exclude(first.selected()).build());
        assertNotEquals(first.selected(), replacement.selected());
        assertEquals(start.entries(), forest.snapshot().entries());
        assertEquals(start.version(), store.loadState().version());
        assertThrows(IllegalArgumentException.class, () -> Forest.restore(start).commit(first));
        assertEquals(replacement.selected(), forest.commit(replacement).selected());
        assertEquals(1, store.loadState().round());
        assertThrows(ConcurrentModificationException.class, () -> forest.commit(replacement));
        assertThrows(ConcurrentModificationException.class, () -> forest.commit(first));
        DrawResult<String> direct = forest.draw(DrawRequest.<String>of(1).build());
        assertThrows(IllegalArgumentException.class, () -> forest.commit(direct));
        DrawResult<String> stale = forest.preview(DrawRequest.<String>of(1).build());
        forest.register("d");
        assertThrows(ConcurrentModificationException.class, () -> forest.commit(stale));
    }

    @Test
    void snapshotPreservesModeRulesConstraintsCountsAndCooldowns() {
        Forest<String> forest = Forest.<String>builder().cooldown(2)
                .appoint(Set.of("a")).exclude(Set.of("d")).build();
        forest.registerAll(List.of("a", "b", "c", "d"));
        forest.draw(2, Set.of("b"), null);
        ForestSnapshot<String> snapshot = forest.snapshot();
        Forest<String> copy = Forest.restore(snapshot);
        assertEquals(Forest.Mode.COOLDOWN, snapshot.mode());
        assertEquals(2, snapshot.cooldownRounds());
        assertEquals(snapshot.round(), copy.snapshot().round());
        assertEquals(snapshot.version(), copy.snapshot().version());
        assertEquals(Set.of("a", "c"), copy.draw(4));
        assertEquals(2, snapshot.entries().get("b").getRemainingCooldown());
        assertEquals(1, copy.snapshot().entries().get("b").getRemainingCooldown());
        assertEquals(snapshot.entries(), forest.snapshot().entries());
        assertThrows(UnsupportedOperationException.class, () -> snapshot.entries().clear());
        Forest<String> balanced = Forest.balanced(List.of("a", "b"));
        balanced.draw(1, Set.of("a"), null);
        assertEquals(Set.of("b"), Forest.restore(balanced.snapshot()).draw(1));
        Forest<String> weighted = Forest.<String>builder().rules(ForestRules.growFell(1, -2)).build();
        weighted.register("a");
        Forest<String> rebound = Forest.restore(weighted.snapshot(), ForestRules.growFell(1, -3));
        rebound.draw(1);
        assertEquals(-2, rebound.weights().get("a"));
    }

    @Test
    void sessionDeduplicatesOverlapsAndUpdatesOnlyOnce() {
        Forest<String> forest = Forest.<String>builder().rules(ForestRules.growFell(1, -1)).build();
        forest.registerAll(List.of("a", "b", "c", "d", "e"));
        long version = forest.snapshot().version();
        try (DrawSession<String> session = forest.session()) {
            assertEquals(Set.of("a"), session.select(List.of("a", "a")));
            assertEquals(Set.of("b"), session.drawFrom(1, Set.of("a", "b")));
            assertEquals(Set.of("c"), session.drawFrom(1, Set.of("b", "c")));
            assertTrue(session.select(List.of("b")).isEmpty());
            assertEquals(3, session.selected().size());
            assertThrows(IllegalArgumentException.class, () -> session.fillTo(2));
            assertThrows(IllegalArgumentException.class, () -> session.select(List.of("unknown")));
            assertEquals(1, session.fillTo(4).size());
            assertEquals(0, forest.snapshot().round());
            DrawResult<String> result = session.commit();
            assertEquals(Set.of("a"), result.appointed());
            assertEquals(3, result.sampled().size());
            assertEquals(4, result.requestedCount());
            assertEquals(version + 1, forest.snapshot().version());
            assertEquals(1, forest.snapshot().round());
            forest.weights().forEach((key, weight) ->
                    assertEquals(result.selected().contains(key) ? 0.0 : 2.0, weight));
            assertThrows(IllegalStateException.class, session::commit);
        }
    }

    @Test
    void sessionsFreezeOutsideTheUnionAndCanBeAbandoned() {
        ForestApi<String> forest = SynchronizedForest.of(Forest.adaptive(List.of("a", "b", "c")));
        try (DrawSession<String> abandoned = forest.session()) {
            abandoned.drawFrom(1, Set.of("a", "b"));
        }
        assertEquals(0, forest.snapshot().round());
        try (DrawSession<String> session = forest.session()) {
            session.drawFrom(2, Set.of("a"));
            session.drawFrom(1, Set.of("a", "b"));
            assertEquals(1, session.commit().shortfall());
        }
        assertEquals(Map.of("a", 0.5, "b", 0.5, "c", 1.0), forest.weights());
        try (DrawSession<String> stale = forest.session()) {
            stale.select(List.of("a"));
            forest.draw(1);
            assertThrows(ConcurrentModificationException.class, stale::commit);
            assertThrows(ConcurrentModificationException.class, () -> stale.fillTo(2));
        }
    }

    @Test
    void versionedStorePersistsFullEntryStateAndRejectsStaleWrites() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        Forest<String> first = Forest.<String>builder().store(store).balanced()
                .initialWeights(Map.of("a", 4.0, "b", 1.0)).build();
        Forest<String> second = Forest.<String>builder().store(store).balanced().build();
        first.draw(1, Set.of("a"), null);
        ForestSnapshot<String> before = second.snapshot();
        assertThrows(ConcurrentModificationException.class, () -> second.draw(1));
        assertThrows(ConcurrentModificationException.class, () -> second.remove("b"));
        assertThrows(ConcurrentModificationException.class, () -> second.register("c"));
        assertEquals(before.version(), second.snapshot().version());
        assertEquals(before.entries(), second.snapshot().entries());
        Forest<String> restored = Forest.<String>builder().store(store).balanced()
                .initialWeights(Map.of("a", 100.0)).build();
        assertEquals(first.snapshot().entries(), restored.snapshot().entries());
        assertEquals(first.snapshot().round(), restored.snapshot().round());
        assertEquals(Set.of("b"), restored.draw(1));
        restored.remove("a");
        assertEquals(Map.of("b", 1.0), Forest.<String>builder().store(store).build().weights());
    }

    @Test
    void failedSavesInvalidRulesAndPartialRegistrationCannotLeak() {
        ForestStore<String> failing = new ForestStore<>() {
            @Override
            public List<ForestEntry<String>> loadAll() {
                return List.of(new ForestEntry<>("a", 1.0), new ForestEntry<>("b", 1.0));
            }

            @Override
            public void saveAll(List<ForestEntry<String>> changes) {
                throw new IllegalStateException("Offline");
            }
        };
        Forest<String> forest = Forest.<String>builder().store(failing).adaptive().build();
        assertThrows(IllegalStateException.class, () -> forest.draw(1));
        assertThrows(IllegalStateException.class, () -> forest.register("c"));
        assertThrows(IllegalArgumentException.class, () -> forest.registerAll(Arrays.asList("new", null)));
        assertEquals(Map.of("a", 1.0, "b", 1.0), forest.weights());
        assertEquals(0, forest.snapshot().round());
        Forest<String> invalid = Forest.<String>builder()
                .rules(ForestRules.of((key, value) -> Double.NaN, (key, value) -> 0.0)).build();
        invalid.registerAll(List.of("a", "b"));
        assertThrows(IllegalArgumentException.class, () -> invalid.draw(1, Set.of("a"), null));
        assertEquals(Map.of("a", 1.0, "b", 1.0), invalid.weights());
    }

    @Test
    void concurrentPreviewsCannotBothCommit() throws Exception {
        ForestApi<String> forest = SynchronizedForest.of(Forest.balanced(List.of("a", "b", "c")));
        DrawRequest<String> request = DrawRequest.<String>of(1).build();
        DrawResult<String> first = forest.preview(request);
        DrawResult<String> second = forest.preview(request);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> left = () -> tryCommit(forest, first);
            Callable<Boolean> right = () -> tryCommit(forest, second);
            var results = pool.invokeAll(List.of(left, right));
            assertNotEquals(results.get(0).get(), results.get(1).get());
            assertEquals(1, forest.snapshot().round());
        } finally {
            pool.shutdownNow();
        }
    }

    private boolean tryCommit(ForestApi<String> forest, DrawResult<String> preview) {
        try {
            forest.commit(preview);
            return true;
        } catch (ConcurrentModificationException stale) {
            return false;
        }
    }
}
