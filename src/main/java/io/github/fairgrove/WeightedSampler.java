/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 加权随机不放回抽样器(A-ExpJ)
 */
package io.github.fairgrove;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.ToLongFunction;

/** 无状态 A-Res 加权不放回抽样。每个输入位置只读取一次权重，额外空间为 O(k)。 */
public final class WeightedSampler {

    private WeightedSampler() {
    }

    /** 按正权重抽取最多 k 个位置，输入元素本身可以相等。 */
    public static <T> List<T> sampleWithoutReplacement(List<T> items, WeightFn<T> weightFn, int k) {
        return sampleWithoutReplacement(items, weightFn, k, ThreadLocalRandom.current());
    }

    /** 用指定随机源抽样。全选时保持输入顺序，不消耗随机数。 */
    public static <T> List<T> sampleWithoutReplacement(List<T> items, WeightFn<T> weightFn, int k, Random random) {
        return sample(items, weightFn, item -> 0L, k, random);
    }

    static <T> List<T> sample(Iterable<T> items, WeightFn<T> weightFn, ToLongFunction<T> priority,
                              int count, Random random) {
        if (items == null || count <= 0) {
            return Collections.emptyList();
        }
        List<Scored<T>> first = new ArrayList<>();
        PriorityQueue<Scored<T>> heap = null;
        for (T item : items) {
            double weight = weightFn.weight(item);
            if (weight <= 0) {
                continue;
            }
            if (!Double.isFinite(weight)) {
                throw new IllegalArgumentException("Weight must be finite");
            }
            long rank = priority.applyAsLong(item);
            if (heap == null && first.size() < count) {
                first.add(new Scored<>(item, rank, weight));
                continue;
            }
            if (heap == null) {
                for (Scored<T> entry : first) {
                    entry.score = score(random, entry.score);
                }
                heap = new PriorityQueue<>(first);
                first.clear();
            }
            Scored<T> worst = heap.element();
            if (rank > worst.rank) {
                continue;
            }
            double score = score(random, weight);
            if (rank < worst.rank || score < worst.score) {
                heap.remove();
                heap.add(new Scored<>(item, rank, score));
            }
        }
        List<T> result = new ArrayList<>(heap == null ? first.size() : heap.size());
        for (Scored<T> entry : heap == null ? first : heap) {
            result.add(entry.item);
        }
        return result;
    }

    private static double score(Random random, double weight) {
        double uniform = Math.max(Double.MIN_VALUE, random.nextDouble());
        return Math.log(-Math.log(uniform)) - Math.log(weight);
    }

    private static final class Scored<T> implements Comparable<Scored<T>> {
        private final T item;
        private final long rank;
        private double score;

        private Scored(T item, long rank, double score) {
            this.item = item;
            this.rank = rank;
            this.score = score;
        }

        @Override
        public int compareTo(Scored<T> other) {
            int byRank = Long.compare(other.rank, rank);
            return byRank != 0 ? byRank : Double.compare(other.score, score);
        }
    }
}
