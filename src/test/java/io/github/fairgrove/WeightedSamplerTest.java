package io.github.fairgrove;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WeightedSamplerTest {

    @Test
    void oneWeightLookupPerPositionAndNoRandomnessWhenEveryoneFits() {
        List<Integer> items = List.of(1, 2, 3, 4, 5);
        AtomicInteger lookups = new AtomicInteger();
        Random random = new Random(42);
        List<Integer> selected = WeightedSampler.sampleWithoutReplacement(items, item -> {
            lookups.incrementAndGet();
            return item % 2;
        }, Integer.MAX_VALUE, random);
        assertEquals(List.of(1, 3, 5), selected);
        assertEquals(items.size(), lookups.get());
        assertEquals(new Random(42).nextLong(), random.nextLong());
    }

    @Test
    void streamingSelectionMatchesSortedExponentialKeys() {
        List<Integer> items = new ArrayList<>();
        for (int index = 1; index <= 1000; index++) {
            items.add(index);
        }
        Random reference = new Random(99);
        Map<Integer, Double> scores = new HashMap<>();
        items.forEach(item -> scores.put(item, -Math.log(reference.nextDouble()) / item));
        AtomicInteger lookups = new AtomicInteger();
        List<Integer> actual = WeightedSampler.sampleWithoutReplacement(items, item -> {
            lookups.incrementAndGet();
            return item;
        }, 20, new Random(99));
        items.sort(java.util.Comparator.comparingDouble(scores::get));
        assertEquals(items.size(), lookups.get());
        assertEquals(new java.util.HashSet<>(items.subList(0, 20)), new java.util.HashSet<>(actual));
    }

    @Test
    void emptyInputReturnsEmpty() {
        assertTrue(WeightedSampler.sampleWithoutReplacement(new ArrayList<String>(), WeightFn.uniform(), 5).isEmpty());
    }

    @Test
    void kLargerThanPoolReturnsAllEligible() {
        List<String> items = new ArrayList<>();
        items.add("a");
        items.add("b");
        items.add("c");
        List<String> picked = WeightedSampler.sampleWithoutReplacement(items, WeightFn.uniform(), 10);
        assertEquals(3, picked.size());
        assertTrue(picked.containsAll(items));
    }

    @Test
    void nonPositiveWeightIsExcluded() {
        List<String> items = new ArrayList<>();
        items.add("hot");
        items.add("cold");
        List<String> picked = WeightedSampler.sampleWithoutReplacement(
                items, item -> "hot".equals(item) ? 5.0 : -1.0, 1);
        assertEquals(1, picked.size());
        assertEquals("hot", picked.get(0));
    }

    @Test
    void samplingFrequencyFollowsWeights() {
        // 权重 1:3 与 3:1 的两个元素,抽 1 个,长期频率应约等于 1:3
        List<String> items = new ArrayList<>();
        items.add("low");
        items.add("high");
        WeightFn<String> weightFn = item -> "low".equals(item) ? 1.0 : 3.0;
        int trials = 20000;
        int highCount = 0;
        Random random = new Random(42);
        for (int i = 0; i < trials; i++) {
            List<String> picked = WeightedSampler.sampleWithoutReplacement(items, weightFn, 1, random);
            if (picked.contains("high")) {
                highCount++;
            }
        }
        double observed = highCount / (double) trials;
        double expected = 0.75;
        // 允许 2% 绝对偏差,20000 次抽样下标准差约 0.3%
        assertTrue(Math.abs(observed - expected) < 0.02,
                "observed high frequency " + observed + " deviates from " + expected);
    }

    @Test
    void highWeightElementIsNotSystematicallyExcluded() {
        // 高权重元素在单次抽取中应占明显多数(验证 A-Res 键方向修复:
        // 旧实现取键最大的 k 个,会把高权重元素系统性排除)
        List<String> items = new ArrayList<>();
        items.add("low");
        items.add("high");
        WeightFn<String> weightFn = item -> "low".equals(item) ? 1.0 : 9.0;
        int trials = 20000;
        int highCount = 0;
        Random random = new Random(99);
        for (int i = 0; i < trials; i++) {
            List<String> picked = WeightedSampler.sampleWithoutReplacement(items, weightFn, 1, random);
            if (picked.contains("high")) {
                highCount++;
            }
        }
        double observed = highCount / (double) trials;
        // 权重 9:1,高权重应抽中约 90%
        assertTrue(observed > 0.85,
                "high weight element drawn only " + observed + " of the time");
    }

    @Test
    void withoutReplacementNeverDuplicates() {
        List<Integer> items = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            items.add(i);
        }
        Random random = new Random(7);
        for (int t = 0; t < 500; t++) {
            List<Integer> picked = WeightedSampler.sampleWithoutReplacement(items, WeightFn.uniform(), 10, random);
            assertEquals(10, picked.size());
            assertEquals(10, new java.util.HashSet<>(picked).size(), "duplicate drawn");
        }
    }
}
