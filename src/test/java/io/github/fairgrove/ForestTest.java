package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForestTest {

    @Test
    void drawnItemsAreFelledAndOthersGrow() {
        Forest<String> forest = Forest.<String>builder()
                .rules(new ForestRules<String>() {
                    @Override
                    public double grow(String key, double oldWeight, double newWeight) {
                        return oldWeight + 1;
                    }

                    @Override
                    public double fell(String key, double oldWeight, double newWeight) {
                        return oldWeight - 3;
                    }
                })
                .build();
        forest.register("a");
        forest.register("b");
        Set<String> drawn = forest.draw(1);
        assertEquals(1, drawn.size());
        String hit = drawn.iterator().next();
        String miss = hit.equals("a") ? "b" : "a";
        assertEquals(-2.0, forest.weights().get(hit), 1e-9);
        assertEquals(2.0, forest.weights().get(miss), 1e-9);
    }

    @Test
    void cooledDownItemsAreNotDrawn() {
        Forest<String> forest = Forest.<String>builder()
                .rules(new ForestRules<String>() {
                    @Override
                    public double fell(String key, double oldWeight, double newWeight) {
                        return oldWeight - 5;
                    }
                })
                .build();
        forest.register("a");
        forest.register("b");
        // 反复抽取直到 a 被抽中(权重 1,被砍 5 后为 -4,进入冷却)
        boolean hitA = false;
        for (int i = 0; i < 100 && !hitA; i++) {
            hitA = forest.draw(1).contains("a");
        }
        assertTrue(hitA, "a should eventually be drawn while weight is positive");
        assertTrue(forest.weights().get("a") <= 0, "a should be cooled down after being felled");
        for (int i = 0; i < 50; i++) {
            assertFalse(forest.draw(1).contains("a"), "cooled item should not be drawn");
        }
    }

    @Test
    void fairnessOverRounds() {
        // 6 个条目,每轮抽 2 个,砍 2 长 1:被抽次数应趋于均匀
        Forest<String> forest = Forest.<String>builder()
                .rules(new ForestRules<String>() {
                    @Override
                    public double grow(String key, double oldWeight, double newWeight) {
                        return oldWeight + 1;
                    }

                    @Override
                    public double fell(String key, double oldWeight, double newWeight) {
                        return oldWeight - 2;
                    }
                })
                .random(new Random(123))
                .build();
        List<String> items = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            String key = "item" + i;
            items.add(key);
            forest.register(key);
        }
        Map<String, Integer> counts = new HashMap<>();
        for (String key : items) {
            counts.put(key, 0);
        }
        for (int round = 0; round < 600; round++) {
            for (String key : forest.draw(2)) {
                counts.merge(key, 1, Integer::sum);
            }
        }
        int max = 0;
        int min = Integer.MAX_VALUE;
        for (int count : counts.values()) {
            max = Math.max(max, count);
            min = Math.min(min, count);
        }
        // 期望每个条目约 200 次,最大最小差不应超过均值的 40%
        assertTrue(max - min < 0.4 * (2.0 * 600 / 6),
                "fairness broken: counts=" + counts);
    }

    @Test
    void appointAndExcludeAreRespected() {
        Set<String> appoint = new HashSet<>();
        appoint.add("must");
        Set<String> exclude = new HashSet<>();
        exclude.add("never");
        Forest<String> forest = Forest.<String>builder()
                .appoint(appoint)
                .exclude(exclude)
                .build();
        forest.register("must");
        forest.register("never");
        forest.register("other");
        Set<String> drawn = forest.draw(2);
        assertTrue(drawn.contains("must"));
        assertFalse(drawn.contains("never"));
        assertEquals(2, drawn.size());
    }

    @Test
    void statePersistsThroughStore() {
        InMemoryForestStore<String> store = new InMemoryForestStore<>();
        Forest<String> forest = Forest.<String>builder().store(store).build();
        forest.register("a");
        forest.register("b");
        forest.draw(1);
        // 重新构建应从 store 恢复状态
        Forest<String> rebuilt = Forest.<String>builder().store(store).build();
        assertEquals(forest.weights(), rebuilt.weights());
    }

    @Test
    void appointLargerThanKIsTruncated() {
        Set<String> appoint = new HashSet<>();
        appoint.add("a");
        appoint.add("b");
        appoint.add("c");
        Forest<String> forest = Forest.<String>builder().appoint(appoint).build();
        forest.register("a");
        forest.register("b");
        forest.register("c");
        Set<String> drawn = forest.draw(2);
        assertEquals(2, drawn.size());
    }

    @Test
    void deadAppointItemIsRevivedAtMaxWeight() {
        Set<String> appoint = new HashSet<>();
        appoint.add("must");
        Forest<String> forest = Forest.<String>builder()
                .appoint(appoint)
                .rules(new ForestRules<String>() {
                    @Override
                    public double fell(String key, double oldWeight, double suggestedWeight) {
                        return oldWeight - 10;
                    }
                })
                .build();
        forest.register("must");
        forest.register("other");
        // 第一次抽中 must(唯一正权重,必中),权重 1 - 10 = -9,进入冷却
        assertTrue(forest.draw(1).contains("must"));
        assertEquals(-9.0, forest.weights().get("must"), 1e-9);
        // 冷却中不被抽样,但必中名单会唤醒它:恢复到最大权重(other 的当前值)再砍
        Set<String> drawn = forest.draw(1);
        assertTrue(drawn.contains("must"), "dead appoint item should be revived and drawn");
        // 被抽中后再次进入冷却(恢复了 max 权重又被砍 10)
        assertTrue(forest.weights().get("must") <= 0, "revived item should be felled again after being drawn");
    }

    @Test
    void concurrentDrawsStayConsistent() throws Exception {
        ForestApi<String> forest = SynchronizedForest.of(Forest.<String>builder()
                .rules(new ForestRules<String>() {
                    @Override
                    public double grow(String key, double oldWeight, double suggested) {
                        return oldWeight + 1;
                    }

                    @Override
                    public double fell(String key, double oldWeight, double suggested) {
                        return oldWeight * 0.5;
                    }
                })
                .build());
        int poolSize = 8;
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < poolSize; i++) {
            String key = "item" + i;
            keys.add(key);
            forest.register(key);
        }
        int threads = 8;
        int drawsPerThread = 200;
        java.util.concurrent.ExecutorService executor = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.atomic.AtomicInteger totalDrawn = new java.util.concurrent.atomic.AtomicInteger();
        try {
            for (int t = 0; t < threads; t++) {
                executor.submit(() -> {
                    for (int i = 0; i < drawsPerThread; i++) {
                        Set<String> drawn = forest.draw(2);
                        assertTrue(drawn.size() <= 2, "draw should never exceed k");
                        totalDrawn.addAndGet(drawn.size());
                    }
                });
            }
        } finally {
            executor.shutdown();
            assertTrue(executor.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS),
                    "executor should finish");
        }
        int expected = threads * drawsPerThread * 2;
        assertEquals(expected, totalDrawn.get(), "total drawn count should be conserved under concurrency");
        Map<String, Double> weights = forest.weights();
        assertEquals(poolSize, weights.size(), "no entries should be lost under concurrency");
    }

    @Test
    void rotatingShortcutWorks() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("a", "b", "c", "d"));
        Set<String> first = forest.draw(2);
        assertEquals(2, first.size());
        for (String hit : first) {
            assertEquals(-1.0, forest.weights().get(hit), 1e-9,
                    "drawn item should be cooled (1 - poolSize)");
        }
    }

    @Test
    void lambdaRulesWork() {
        Forest<String> forest = Forest.<String>builder()
                .rules(ForestRules.of(
                        (key, weight) -> weight + 1,
                        (key, weight) -> weight - 3))
                .build();
        forest.register("a");
        forest.register("b");
        Set<String> drawn = forest.draw(1);
        assertEquals(1, drawn.size());
        String hit = drawn.iterator().next();
        assertEquals(-2.0, forest.weights().get(hit), 1e-9);
    }

    @Test
    void perDrawAppointAndExcludeWork() {
        Forest<String> forest = Forest.rotating(3);
        forest.registerAll(List.of("a", "b", "c"));
        // 本轮必中 a、必不中 b,抽 2 个
        Set<String> drawn = forest.draw(2, Set.of("a"), Set.of("b"));
        assertTrue(drawn.contains("a"), "per-draw appoint should be drawn");
        assertFalse(drawn.contains("b"), "per-draw exclude should not be drawn");
        assertEquals(2, drawn.size());
    }

    @Test
    void synchronizedForestSupportsPerDrawConstraints() {
        ForestApi<String> forest = SynchronizedForest.rotating(3);
        forest.registerAll(List.of("a", "b", "c"));
        Set<String> drawn = forest.draw(1, Set.of("b"), null);
        assertTrue(drawn.contains("b"));
    }

    @Test
    void contextAwareRuleSeesPlannedDrawCount() {
        ForestRules.ContextAware<String> rule = RotationRules.proportionalToDrawCount(1);
        Forest<String> forest = Forest.<String>builder().rules(rule).build();
        forest.registerAll(List.of("a", "b", "c", "d", "e", "f"));
        // 抽 3 个: fellValue = ceil(4/3) - 1 = 1 → 被抽中权重 1+1-1=1(不冷却)
        Set<String> drawn3 = forest.draw(3);
        assertEquals(3, drawn3.size());
        for (String hit : drawn3) {
            assertEquals(1.0, forest.weights().get(hit), 1e-9, "drawn weight with fell=1");
        }
        // 抽 1 个: fellValue = ceil(6/1) - 1 = 5 → 被抽中权重 2+1-5=-2(冷却)
        Set<String> drawn1 = forest.draw(1);
        assertEquals(1, drawn1.size());
        String hit1 = drawn1.iterator().next();
        assertTrue(forest.weights().get(hit1) <= 0, "single draw should fell hard enough to cool down");
    }

    @Test
    void drawExcludingOnlySkipsExcluded() {
        Forest<String> forest = Forest.rotating(3);
        forest.registerAll(List.of("a", "b", "c"));
        Set<String> drawn = forest.drawExcluding(2, Set.of("c"));
        assertEquals(2, drawn.size());
        assertFalse(drawn.contains("c"));
    }

    @Test
    void drawFromLimitsScopeAndFreezesOutside() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("in1", "in2", "out"));
        // 只在 {in1, in2} 内抽 2 个,out 本轮冻结
        Set<String> drawn = forest.drawFrom(2, Set.of("in1", "in2"), null);
        assertEquals(2, drawn.size());
        assertTrue(drawn.contains("in1"));
        assertTrue(drawn.contains("in2"));
        assertEquals(1.0, forest.weights().get("out"), 1e-9, "outside entry should stay frozen");
    }

    @Test
    void drawFromRespectsExcludeInsideScope() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("a", "b", "c"));
        Set<String> drawn = forest.drawFrom(1, Set.of("a", "b", "c"), Set.of("a", "b"));
        assertTrue(drawn.contains("c"));
        assertEquals(1, drawn.size());
    }

    @Test
    void nonPositiveDrawCountReturnsEmpty() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("a", "b"));
        assertTrue(forest.draw(0).isEmpty());
        assertTrue(forest.draw(-1).isEmpty());
        assertTrue(forest.drawFrom(0, Set.of("a", "b"), null).isEmpty());
    }

    @Test
    void invalidParametersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Forest.rotating(0));
        assertThrows(IllegalArgumentException.class, () -> Forest.rotating(-2));
        assertThrows(IllegalArgumentException.class, () -> SynchronizedForest.rotating(0));
        Forest<String> forest = Forest.rotating(2);
        assertThrows(IllegalArgumentException.class, () -> forest.register(null));
        assertThrows(IllegalArgumentException.class, () -> forest.registerAll(null));
        assertThrows(IllegalArgumentException.class, () -> forest.registerAll(Arrays.asList("a", null)));
    }

    @Test
    void weightsSnapshotIsDetachedFromInternalState() {
        Forest<String> forest = Forest.rotating(2);
        forest.registerAll(List.of("a", "b"));
        Map<String, Double> snapshot = forest.weights();
        forest.register("c");
        assertEquals(2, snapshot.size());
        assertTrue(forest.weights().containsKey("c"));
    }

    @Test
    void initialWeightsBuildForestWithGivenState() {
        Forest<String> forest = Forest.<String>builder()
                .initialWeights(Map.of("a", 5.0, "b", 2.0))
                .build();
        Map<String, Double> weights = forest.weights();
        assertEquals(2, weights.size());
        assertEquals(5.0, weights.get("a"), 1e-9);
        assertEquals(2.0, weights.get("b"), 1e-9);
        assertThrows(IllegalArgumentException.class, () -> Forest.<String>builder()
                .initialWeights(Collections.singletonMap(null, 1.0))
                .build());
    }

    @Test
    void initialWeightsCanBeRebuiltFromSnapshot() {
        Forest<String> source = Forest.rotating(2);
        source.registerAll(List.of("a", "b", "c"));
        Set<String> first = source.draw(1);
        String hit = first.iterator().next();
        // 基于快照构建副本森林:初始状态与源森林一致
        Forest<String> copy = Forest.<String>builder()
                .initialWeights(source.weights())
                .rules(ForestRules.rotate(2))
                .build();
        assertEquals(source.weights(), copy.weights());
        // 副本中砍伐源森林抽中条目,验证初始权重生效
        Set<String> copyDrawn = copy.draw(1);
        assertEquals(1, copyDrawn.size());
        if (copyDrawn.contains(hit)) {
            assertTrue(copy.weights().get(hit) <= 0);
        }
    }

    @Test
    void incrementalStoreOnlyPersistsChangedEntries() {
        RecordingForestStore<String> store = new RecordingForestStore<>();
        Forest<String> forest = Forest.<String>builder().store(store).build();
        forest.register("a");
        forest.register("b");
        // register 写入 2 条初始条目
        assertEquals(2, store.saved.size());
        store.saved.clear();
        Set<String> drawn = forest.draw(1);
        String hit = drawn.iterator().next();
        // draw 只保存变化的条目(抽中者砍伐、未抽中者成长,均变化)
        assertTrue(store.saved.size() <= 2, "draw should persist at most changed entries");
        assertTrue(store.saved.stream().allMatch(e -> !e.getKey().equals(hit) || e.getWeight() != 1.0));
        // 重建后与内存一致
        Forest<String> rebuilt = Forest.<String>builder().store(store).build();
        assertEquals(forest.weights(), rebuilt.weights());
    }

    @Test
    void removeSyncsWithStore() {
        RecordingForestStore<String> store = new RecordingForestStore<>();
        Forest<String> forest = Forest.<String>builder().store(store).build();
        forest.register("a");
        forest.register("b");
        assertTrue(forest.remove("a"));
        assertEquals(List.of("a"), store.removed);
        assertFalse(forest.weights().containsKey("a"));
    }

    /** 记录 save/remove 调用的测试存储。 */
    private static final class RecordingForestStore<K> implements ForestStore<K> {
        final Map<K, ForestStore.ForestEntry<K>> data = new LinkedHashMap<>();
        final List<ForestStore.ForestEntry<K>> saved = new ArrayList<>();
        final List<K> removed = new ArrayList<>();

        @Override
        public List<ForestStore.ForestEntry<K>> loadAll() {
            return new ArrayList<>(data.values());
        }

        @Override
        public void saveAll(List<ForestStore.ForestEntry<K>> entries) {
            for (ForestStore.ForestEntry<K> entry : entries) {
                data.put(entry.getKey(), entry);
            }
        }

        @Override
        public void save(List<ForestStore.ForestEntry<K>> entries) {
            saved.addAll(entries);
            saveAll(entries);
        }

        @Override
        public void remove(K key) {
            removed.add(key);
            data.remove(key);
        }
    }
}
