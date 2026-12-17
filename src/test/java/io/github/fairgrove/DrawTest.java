package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static io.github.fairgrove.DrawResult.Reason;
import static org.junit.jupiter.api.Assertions.*;

class DrawTest {

    @Test
    void globalAppointmentsCannotEscapeScopeOrWakeOutsideEntries() {
        Forest<String> forest = Forest.<String>builder()
                .initialWeights(Map.of("hot", 5.0, "cold", -10.0, "in", 1.0))
                .appoint(Set.of("hot", "cold")).build();
        Map<String, Double> before = forest.weights();
        assertEquals(Set.of("in"), forest.drawFrom(1, Set.of("in")));
        assertEquals(before, forest.weights());
        assertTrue(forest.drawFrom(1, Set.of()).isEmpty());
        assertEquals(Set.of("in"), forest.draw(DrawRequest.<String>of(1)
                .candidates(List.of("in")).strict().build()).selected());
    }

    @Test
    void appointmentsUseOneOrderedBudgetIncludingColdEntries() {
        Forest<String> forest = Forest.<String>builder()
                .initialWeights(Map.of("cold", -3.0, "warm", 2.0, "late", -9.0, "out", 50.0))
                .rules(ForestRules.growFell(1, -1)).build();
        DrawResult<String> result = forest.draw(DrawRequest.<String>of(1)
                .candidates(List.of("cold", "warm", "late"))
                .appoint(List.of("cold", "warm", "late")).diagnostics().build());
        assertEquals(Set.of("cold"), result.selected());
        assertTrue(result.isComplete());
        assertEquals(Reason.APPOINTMENT_LIMIT, result.reasons().get("late"));
        assertEquals(Map.of("cold", 1.0, "warm", 3.0, "late", -9.0, "out", 50.0), forest.weights());
        assertEquals(Set.of("late"), forest.draw(1, Set.of("late"), null));
    }

    @Test
    void strictFailuresLeaveStateAndRandomSequenceUntouched() {
        Forest<String> forest = Forest.<String>builder().balanced().exclude(Set.of("skip"))
                .random(new Random(23)).build();
        forest.registerAll(List.of("a", "b", "skip"));
        ForestSnapshot<String> before = forest.snapshot();
        List<DrawRequest<String>> invalid = List.of(
                DrawRequest.<String>of(3).strict().build(),
                DrawRequest.<String>of(1).appoint(List.of("a", "b")).strict().build(),
                DrawRequest.<String>of(1).candidates(List.of("a")).appoint(List.of("b")).strict().build(),
                DrawRequest.<String>of(1).appoint(List.of("skip")).strict().build(),
                DrawRequest.<String>of(1).appoint(List.of("a")).exclude(List.of("a")).strict().build(),
                DrawRequest.<String>of(1).candidates(List.of("missing")).strict().build(),
                DrawRequest.<String>of(1).exclude(List.of("missing")).strict().build(),
                DrawRequest.<String>of(1).appoint(List.of("missing")).strict().build());
        for (DrawRequest<String> request : invalid) {
            assertThrows(IllegalArgumentException.class, () -> forest.draw(request));
            assertEquals(before.entries(), forest.snapshot().entries());
            assertEquals(before.version(), forest.snapshot().version());
        }
        Forest<String> reference = Forest.<String>builder().balanced().random(new Random(23)).build();
        reference.registerAll(List.of("a", "b"));
        assertEquals(reference.draw(1), forest.draw(1));
    }

    @Test
    void resultExplainsShortfallsAndInputsAreDetached() {
        List<String> eligible = new ArrayList<>(List.of("a", "b", "c", "d"));
        DrawRequest<String> request = DrawRequest.<String>of(4).candidates(eligible)
                .appoint(List.of("a", "b")).exclude(List.of("b")).diagnostics().build();
        eligible.clear();
        Forest<String> forest = Forest.<String>builder().initialWeights(
                Map.of("a", 1.0, "b", 1.0, "c", 0.0, "d", 1.0, "e", 1.0)).build();
        DrawResult<String> result = forest.draw(request);
        assertEquals(4, result.requestedCount());
        assertEquals(2, result.selectedCount());
        assertEquals(2, result.shortfall());
        assertFalse(result.isComplete());
        assertEquals(Set.of("a"), result.appointed());
        assertEquals(Set.of("d"), result.sampled());
        assertEquals(Map.of("a", Reason.APPOINTED, "b", Reason.EXCLUDED, "c", Reason.NON_POSITIVE_WEIGHT,
                "d", Reason.SAMPLED, "e", Reason.OUT_OF_SCOPE), result.reasons());
        assertThrows(UnsupportedOperationException.class, () -> result.selected().clear());
        assertThrows(UnsupportedOperationException.class, () -> result.reasons().clear());
        assertTrue(forest.preview(DrawRequest.<String>of(1).build()).reasons().isEmpty());
    }

    @Test
    void rotationRecoversWithoutChangingCustomFreezeSemantics() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("a", "b", "c", "d"));
        for (int round = 0; round < 600; round++) {
            assertEquals(2, forest.draw(2).size(), "round " + round);
        }
        Forest<String> dynamic = Forest.<String>builder()
                .rules(RotationRules.proportionalToDrawCount(1)).build();
        dynamic.registerAll(List.of("a", "b", "c", "d", "e", "f"));
        dynamic.draw(1, Set.of("a"), null);
        assertEquals(-3.0, dynamic.weights().get("a"));
        for (int round = 0; round < 3; round++) {
            assertTrue(dynamic.drawFrom(1, Set.of("a")).isEmpty());
        }
        assertEquals(Set.of("a"), dynamic.drawFrom(1, Set.of("a")));
    }

    @Test
    void balancedIsFairWithVariableBatchSizes() {
        List<Integer> keys = List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11);
        Forest<Integer> forest = Forest.balanced(keys);
        Random sizes = new Random(91);
        Map<Integer, Integer> counts = new HashMap<>();
        keys.forEach(key -> counts.put(key, 0));
        for (int round = 0; round < 1000; round++) {
            int count = 1 + sizes.nextInt(keys.size());
            Set<Integer> selected = forest.draw(count);
            assertEquals(count, selected.size());
            selected.forEach(key -> counts.merge(key, 1, Integer::sum));
            assertTrue(Collections.max(counts.values()) - Collections.min(counts.values()) <= 1);
        }
        counts.forEach((key, count) ->
                assertEquals(count.longValue(), forest.snapshot().entries().get(key).getSelectionCount()));
    }

    @Test
    void cooldownCountsOnlyParticipatingRoundsAndAppointmentsRestartIt() {
        Forest<String> forest = Forest.cooldown(List.of("a", "b"), 2);
        Set<String> onlyA = Set.of("a");
        assertEquals(onlyA, forest.drawFrom(1, onlyA));
        forest.drawExcluding(1, onlyA);
        forest.drawFrom(1, Set.of("b"));
        assertEquals(2, forest.snapshot().entries().get("a").getRemainingCooldown());
        DrawRequest<String> request = DrawRequest.<String>of(1).candidates(onlyA).diagnostics().build();
        assertEquals(Reason.COOLDOWN, forest.draw(request).reasons().get("a"));
        assertEquals(onlyA, forest.draw(1, onlyA, null));
        assertTrue(forest.draw(request).selected().isEmpty());
        assertTrue(forest.draw(request).selected().isEmpty());
        assertEquals(onlyA, forest.draw(request).selected());
        assertThrows(IllegalArgumentException.class, () -> Forest.cooldown(onlyA, -1));
    }

    @Test
    void uniformAndAdaptiveHaveDifferentWeightPolicies() {
        Forest<String> uniform = Forest.random(List.of("a", "b"));
        Forest<String> adaptive = Forest.adaptive(List.of("a", "b"));
        uniform.draw(1, Set.of("a"), null);
        adaptive.draw(1, Set.of("a"), null);
        assertEquals(Map.of("a", 1.0, "b", 1.0), uniform.weights());
        assertEquals(Map.of("a", 0.5, "b", 2.0), adaptive.weights());
        assertEquals(1, uniform.snapshot().round());
    }
}
