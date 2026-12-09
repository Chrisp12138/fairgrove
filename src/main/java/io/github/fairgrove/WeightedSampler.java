/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 加权随机不放回抽样器(A-ExpJ)
 */
package io.github.fairgrove;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * 加权随机不放回抽样(Weighted Random Sampling Without Replacement)。
 *
 * <p>实现 Efraimidis–Spirakis 的 A-ExpJ 算法:为每个元素生成
 * {@code key = random^(1/weight)} 的随机键,取键最大的 k 个元素。
 * 数学上等价于“按权重为区间长度、抽中即移除”的轮盘赌不放回抽样,
 * 但只需一次遍历,期望复杂度 O(n),远优于逐次重算区间的 O(n·k)。
 *
 * <p>本类无状态、线程安全:单参重载使用 {@link java.util.concurrent.ThreadLocalRandom},
 * 传入自定义 {@link Random} 的重载线程安全性由调用方保证。
 *
 * <p>用法示例:
 * <pre>{@code
 * List<Item> items = ...;
 * Set<Item> picked = WeightedSampler.sampleWithoutReplacement(items, Item::getWeight, 5);
 * }</pre>
 */
public final class WeightedSampler {

    private WeightedSampler() {
    }

    /**
     * 执行加权随机不放回抽样。
     *
     * @param items    候选元素列表
     * @param weightFn 权重提取函数,返回小于等于 0 的元素不参与抽样
     * @param k        需要抽取的数量
     * @param <T>      元素类型
     * @return 抽中的元素列表,大小不超过可参与抽样的元素数,也受 k 限制
     */
    public static <T> List<T> sampleWithoutReplacement(List<T> items, WeightFn<T> weightFn, int k) {
        return sampleWithoutReplacement(items, weightFn, k, java.util.concurrent.ThreadLocalRandom.current());
    }

    /**
     * 执行加权随机不放回抽样,使用指定的随机源。
     *
     * @param items    候选元素列表
     * @param weightFn 权重提取函数,返回小于等于 0 的元素不参与抽样
     * @param k        需要抽取的数量
     * @param random   随机源
     * @param <T>      元素类型
     * @return 抽中的元素列表
     */
    public static <T> List<T> sampleWithoutReplacement(List<T> items, WeightFn<T> weightFn, int k, Random random) {
        if (items == null || items.isEmpty() || k <= 0) {
            return Collections.emptyList();
        }
        List<Scored<T>> pool = new ArrayList<>(items.size());
        for (T item : items) {
            double weight = weightFn.weight(item);
            if (weight > 0) {
                pool.add(new Scored<>(item, weight));
            }
        }
        if (pool.isEmpty()) {
            return Collections.emptyList();
        }
        int n = pool.size();
        if (k >= n) {
            List<T> result = new ArrayList<>(n);
            for (Scored<T> scored : pool) {
                result.add(scored.item);
            }
            return result;
        }
        // A-Res 变体:为每个元素生成指数键 key = -ln(U) / weight,取键最小的 k 个。
        // 与论文的 key = U^(1/weight) 取最大在数学上等价(单调变换),且避免 Math.pow。
        // 用大顶堆维护当前最小的 k 个键(堆顶为其中最大的,即淘汰阈值),遍历一遍即可。
        java.util.PriorityQueue<Scored<T>> heap = new java.util.PriorityQueue<>(n,
                (a, b) -> Double.compare(b.score, a.score));
        double threshold = Double.POSITIVE_INFINITY;
        for (int i = 0; i < n; i++) {
            Scored<T> candidate = pool.get(i);
            double uniform = random.nextDouble();
            if (uniform == 0.0) {
                uniform = Double.MIN_VALUE;
            }
            double key = -Math.log(uniform) / candidate.score;
            if (heap.size() < k) {
                heap.add(new Scored<>(candidate.item, key));
                if (heap.size() == k) {
                    threshold = heap.peek().score;
                }
            } else if (key < threshold) {
                heap.poll();
                heap.add(new Scored<>(candidate.item, key));
                threshold = heap.peek().score;
            }
        }
        List<T> result = new ArrayList<>(heap.size());
        for (Scored<T> scored : heap) {
            result.add(scored.item);
        }
        return result;
    }

    /**
     * 带分值的元素包装。
     *
     * @param <T> 元素类型
     */
    static final class Scored<T> {
        final T item;
        final double score;

        Scored(T item, double score) {
            this.item = item;
            this.score = score;
        }
    }
}
