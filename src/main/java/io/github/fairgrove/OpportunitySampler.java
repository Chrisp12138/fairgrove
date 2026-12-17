/**
 * @Author: chenpan
 * @Date: 2026/12/17 18:18
 * @Description: 机会差额临界区抽样与阶段核算
 */
package io.github.fairgrove;

import io.github.fairgrove.OpportunityDetail.Category;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/** 一次阶段抽样。排名越小，公平差额越大。 */
final class OpportunitySampler<K> {
    private static final double SCALE = 1_000_000_000.0;

    private final Set<K> scope;
    private final Predicate<K> eligible;
    private final ToDoubleFunction<K> balance;
    private final double tolerance;
    private int candidates;
    private int priority;
    private int competition;
    private long cutoff;
    private long best;
    private long worst;

    OpportunitySampler(Set<K> scope, Predicate<K> eligible, ToDoubleFunction<K> balance, double tolerance) {
        this.scope = scope;
        this.eligible = eligible;
        this.balance = balance;
        this.tolerance = tolerance;
    }

    private long rank(K key) {
        return quantize(balance.applyAsDouble(key));
    }

    private static long quantize(double value) {
        return Math.round(-value * SCALE);
    }

    List<K> sample(int count, Random random, boolean diagnostics) {
        if (count == 0) {
            return Collections.emptyList();
        }
        if (tolerance == 0) {
            List<K> picks = WeightedSampler.sample(scope, key -> eligible.test(key) ? 1 : 0, key -> {
                candidates++;
                return rank(key);
            }, count, random);
            if (diagnostics && candidates > count) {
                cutoff = picks.stream().mapToLong(this::rank).max().orElseThrow();
                best = worst = cutoff;
                for (K key : scope) {
                    if (eligible.test(key)) {
                        long value = rank(key);
                        if (value < cutoff) {
                            priority++;
                        } else if (value == cutoff) {
                            competition++;
                        }
                    }
                }
            }
            return picks;
        }
        return sampleBand(count, random);
    }

    private List<K> sampleBand(int count, Random random) {
        PriorityQueue<Long> top = new PriorityQueue<>(Collections.reverseOrder());
        List<K> picks = new ArrayList<>();
        for (K key : scope) {
            if (!eligible.test(key)) {
                continue;
            }
            candidates++;
            long value = rank(key);
            if (top.size() < count) {
                top.add(value);
                picks.add(key);
            } else if (value < top.element()) {
                top.remove();
                top.add(value);
            }
        }
        if (candidates <= count) {
            return picks;
        }
        setBand(top.element());
        for (long value : top) {
            if (value < best) {
                priority++;
            }
        }
        int slots = count - priority;
        picks.clear();
        List<K> reservoir = new ArrayList<>(slots);
        for (K key : scope) {
            if (!eligible.test(key)) {
                continue;
            }
            long value = rank(key);
            if (value < best) {
                picks.add(key);
            } else if (value <= worst) {
                competition++;
                if (competition <= slots) {
                    reservoir.add(key);
                } else {
                    int position = random.nextInt(competition);
                    if (position < slots) {
                        reservoir.set(position, key);
                    }
                }
            }
        }
        picks.addAll(reservoir);
        return picks;
    }

    private void setBand(long threshold) {
        cutoff = threshold;
        double scaled = tolerance * SCALE;
        if (scaled >= 0x1p63) {
            best = Math.round(threshold - scaled);
            worst = Math.round(threshold + scaled);
        } else {
            long radius = Math.round(scaled);
            best = threshold < Long.MIN_VALUE + radius ? Long.MIN_VALUE : threshold - radius;
            worst = threshold > Long.MAX_VALUE - radius ? Long.MAX_VALUE : threshold + radius;
        }
    }

    double share(int sampled) {
        return candidates == 0 ? 0 : (double) sampled / candidates;
    }

    static double settle(double before, double share, boolean selected) {
        return share == 0 || share == 1 ? before : before + (selected ? share - 1 : share);
    }

    OpportunityStage<K> diagnose(int index, Predicate<K> known, Set<K> required, Set<K> sampled) {
        int count = sampled.size();
        double share = share(count);
        OptionalDouble threshold = count > 0 && count < candidates
                ? OptionalDouble.of(cutoff == 0 ? 0 : -(double) cutoff / SCALE) : OptionalDouble.empty();
        Map<K, OpportunityDetail> details = new LinkedHashMap<>();
        double mean = 0;
        double max = 0;
        int seen = 0;
        for (K key : scope) {
            if (!known.test(key)) {
                continue;
            }
            double before = balance.applyAsDouble(key);
            if (!eligible.test(key)) {
                boolean appointed = required.contains(key);
                details.put(key, new OpportunityDetail(before, 0, appointed ? 1 : 0, appointed,
                        Category.NOT_PARTICIPATING));
                continue;
            }
            Category category;
            double probability;
            long value = quantize(before);
            if (count == 0) {
                category = Category.NO_SLOTS;
                probability = 0;
            } else if (count == candidates) {
                category = Category.ALL_SELECTED;
                probability = 1;
            } else if (value < best) {
                category = Category.PRIORITY;
                probability = 1;
            } else if (value > worst) {
                category = Category.LOW_PRIORITY;
                probability = 0;
            } else {
                category = Category.COMPETITION;
                probability = (double) (count - priority) / competition;
            }
            OpportunityDetail detail = new OpportunityDetail(before, share, probability, sampled.contains(key), category);
            details.put(key, detail);
            double deviation = Math.abs(detail.balanceAfter());
            mean += (deviation - mean) / ++seen;
            max = Math.max(max, deviation);
        }
        return new OpportunityStage<>(index, seen, count, threshold, tolerance, priority, competition,
                mean, max, details);
    }
}
