/**
 * @Author: chenpan
 * @Date: 2026/12/17 11:09
 * @Description: 单轮候选筛选、抽样和状态计算
 */
package io.github.fairgrove;

import io.github.fairgrove.DrawResult.Reason;
import io.github.fairgrove.Forest.Mode;
import io.github.fairgrove.ForestStore.ForestEntry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/** 将单轮选取、阶段差额与持久化分离。新增成员只在当前抽取或会话内可见。 */
final class DrawEngine<K> {
    private final Map<K, ForestEntry<K>> entries;
    private final Map<K, ForestEntry<K>> additions;
    private final Random random;
    final Mode mode;
    final ForestRules<K> rules;
    final int cooldown;
    final double tolerance;
    final Set<K> appoint;
    final Set<K> exclude;

    DrawEngine(Map<K, ForestEntry<K>> entries, Mode mode, ForestRules<K> rules, int cooldown,
               double tolerance, Set<K> appoint, Set<K> exclude, Random random) {
        this(entries, mode, rules, cooldown, tolerance, appoint, exclude, random, Collections.emptyMap());
    }

    private DrawEngine(Map<K, ForestEntry<K>> entries, Mode mode, ForestRules<K> rules, int cooldown,
                       double tolerance, Set<K> appoint, Set<K> exclude, Random random, Map<K, ForestEntry<K>> additions) {
        this.entries = entries;
        this.additions = additions;
        this.mode = mode;
        this.rules = rules;
        this.cooldown = cooldown;
        this.tolerance = tolerance;
        this.appoint = appoint;
        this.exclude = exclude;
        this.random = random;
    }

    DrawEngine<K> withCurrent(Set<K> current) {
        Map<K, ForestEntry<K>> pending = new LinkedHashMap<>();
        for (K key : current) {
            if (!entries.containsKey(key)) {
                pending.put(key, new ForestEntry<>(key, 1.0));
            }
        }
        return pending.isEmpty() ? this
                : new DrawEngine<>(entries, mode, rules, cooldown, tolerance, appoint, exclude, random, pending);
    }

    private ForestEntry<K> entry(K key) {
        ForestEntry<K> registered = entries.get(key);
        return registered == null ? additions.get(key) : registered;
    }

    DrawResult<K> select(DrawRequest<K> request, Set<K> previous, Map<K, Double> balances,
                         Object owner, long version) {
        return select(request, previous, balances, owner, version, request.diagnostics ? 1 : 0);
    }

    DrawResult<K> select(DrawRequest<K> request, Set<K> previous, Map<K, Double> balances,
                         Object owner, long version, int stageIndex) {
        if (request.strict) {
            validate(request);
        }
        Set<K> required = new LinkedHashSet<>();
        addAppointments(appoint, request, previous, required);
        addAppointments(request.appoint, request, previous, required);
        int remaining = request.count - required.size();
        OpportunitySampler<K> opportunity = null;
        List<K> picks;
        if (mode == Mode.OPPORTUNITY_BALANCED) {
            opportunity = new OpportunitySampler<>(scope(request),
                    key -> randomWeight(key, request, previous, required) > 0,
                    key -> balance(key, balances), tolerance);
            picks = opportunity.sample(remaining, random, stageIndex > 0);
        } else {
            picks = WeightedSampler.sample(scope(request),
                    key -> randomWeight(key, request, previous, required),
                    key -> mode == Mode.BALANCED ? entry(key).getSelectionCount() : 0, remaining, random);
        }
        if (request.strict && picks.size() < remaining) {
            throw new IllegalArgumentException("Insufficient eligible entries for " + request.count);
        }
        Set<K> sampled = new LinkedHashSet<>(picks);
        Map<K, Reason> reasons = Collections.emptyMap();
        if (request.diagnostics) {
            reasons = new LinkedHashMap<>();
            for (K key : entries.keySet()) {
                reasons.put(key, reason(key, request, required, sampled));
            }
            for (K key : additions.keySet()) {
                reasons.put(key, reason(key, request, required, sampled));
            }
        }
        List<OpportunityStage<K>> stages = opportunity != null && stageIndex > 0
                ? List.of(opportunity.diagnose(stageIndex, key -> entry(key) != null, required, sampled))
                : Collections.emptyList();
        return new DrawResult<>(request.count, required, sampled, reasons, owner, version,
                owner == null ? null : request, opportunity == null ? 0 : opportunity.share(picks.size()), stages);
    }

    private double randomWeight(K key, DrawRequest<K> request, Set<K> previous, Set<K> required) {
        if (previous.contains(key) || required.contains(key) || !participates(key, request)) {
            return 0;
        }
        ForestEntry<K> state = entry(key);
        if (mode == Mode.COOLDOWN && state.getRemainingCooldown() > 0) {
            return 0;
        }
        double weight = currentWeight(state);
        return weighted() || weight <= 0 ? weight : 1;
    }

    private double balance(K key, Map<K, Double> balances) {
        Double pending = balances.get(key);
        return pending == null ? entry(key).getOpportunityBalance() : pending;
    }

    void accrue(DrawRequest<K> request, Set<K> previous, DrawResult<K> result, Map<K, Double> balances) {
        if (result.fairShare == 0 || result.fairShare == 1) {
            return;
        }
        if (!result.opportunityStages().isEmpty()) {
            result.opportunityStages().get(0).details().forEach((key, detail) -> {
                if (detail.fairShare() > 0) {
                    balances.put(key, detail.balanceAfter());
                }
            });
            return;
        }
        for (K key : scope(request)) {
            if (randomWeight(key, request, previous, result.appointed()) > 0) {
                balances.put(key, OpportunitySampler.settle(balance(key, balances),
                        result.fairShare, result.sampled().contains(key)));
            }
        }
    }

    private Set<K> scope(DrawRequest<K> request) {
        return request.candidates == null ? entries.keySet() : request.candidates;
    }

    private boolean participates(K key, DrawRequest<K> request) {
        return entry(key) != null && !exclude.contains(key) && !request.exclude.contains(key);
    }

    private void validate(DrawRequest<K> request) {
        if ((request.candidates != null && request.candidates.stream().anyMatch(key -> entry(key) == null))
                || request.exclude.stream().anyMatch(key -> entry(key) == null)) {
            throw new IllegalArgumentException("Unknown key in candidates or exclusions");
        }
        for (K key : request.appoint) {
            if (!scope(request).contains(key) || !participates(key, request)) {
                throw new IllegalArgumentException("Ineligible appointment: " + key);
            }
        }
    }

    private void addAppointments(Set<K> keys, DrawRequest<K> request, Set<K> previous, Set<K> required) {
        for (K key : keys) {
            if (!scope(request).contains(key) || !participates(key, request)
                    || previous.contains(key) || required.contains(key)) {
                continue;
            }
            if (required.size() == request.count) {
                if (request.strict) {
                    throw new IllegalArgumentException("More appointments than requested slots");
                }
                return;
            }
            required.add(key);
        }
    }

    private Reason reason(K key, DrawRequest<K> request, Set<K> required, Set<K> sampled) {
        if (!scope(request).contains(key)) {
            return Reason.OUT_OF_SCOPE;
        }
        if (!participates(key, request)) {
            return Reason.EXCLUDED;
        }
        if (required.contains(key)) {
            return Reason.APPOINTED;
        }
        if (sampled.contains(key)) {
            return Reason.SAMPLED;
        }
        if (appoint.contains(key) || request.appoint.contains(key)) {
            return Reason.APPOINTMENT_LIMIT;
        }
        ForestEntry<K> entry = entry(key);
        if (mode == Mode.COOLDOWN && entry.getRemainingCooldown() > 0) {
            return Reason.COOLDOWN;
        }
        return currentWeight(entry) <= 0 ? Reason.NON_POSITIVE_WEIGHT : Reason.NOT_SELECTED;
    }

    private boolean weighted() {
        return mode == Mode.WEIGHTED || mode == Mode.ADAPTIVE;
    }

    private double currentWeight(ForestEntry<K> entry) {
        double weight = entry.getWeight();
        if (weight <= 0 && weighted()) {
            weight = rules.recover(entry.getKey(), weight);
            if (!Double.isFinite(weight)) {
                throw new IllegalArgumentException("Recovery produced a non-finite weight");
            }
        }
        return weight;
    }

    private ForestRules.DrawContext<K> context(DrawRequest<K> request, Set<K> selected) {
        if (!weighted() || (!(rules instanceof ForestRules.ContextAware)
                && selected.stream().noneMatch(key -> entry(key).getWeight() <= 0))) {
            return null;
        }
        int poolSize = 0;
        double maxWeight = 0;
        for (K key : scope(request)) {
            if (participates(key, request)) {
                poolSize++;
                maxWeight = Math.max(maxWeight, currentWeight(entry(key)));
            }
        }
        return new ForestRules.DrawContext<>(request.count, maxWeight, poolSize);
    }

    List<ForestEntry<K>> includeAdditions(List<ForestEntry<K>> changes) {
        if (additions.isEmpty()) {
            return changes;
        }
        Map<K, ForestEntry<K>> merged = new LinkedHashMap<>(additions);
        changes.forEach(entry -> merged.put(entry.getKey(), entry));
        return new ArrayList<>(merged.values());
    }

    Optional<List<ForestEntry<K>>> changes(DrawRequest<K> request, DrawResult<K> result, Map<K, Double> balances) {
        Set<K> selected = result.selected();
        ForestRules.DrawContext<K> context = context(request, selected);
        List<ForestEntry<K>> changes = new ArrayList<>();
        boolean participating = false;
        boolean hitsOnly = !selected.isEmpty() && (mode == Mode.BALANCED || mode == Mode.RANDOM);
        for (K key : hitsOnly ? selected : scope(request)) {
            if (!participates(key, request)) {
                continue;
            }
            participating = true;
            if (mode == Mode.RANDOM) {
                break;
            }
            ForestEntry<K> entry = entry(key);
            boolean hit = selected.contains(key);
            double weight = entry.getWeight();
            long count = entry.getSelectionCount();
            int remaining = entry.getRemainingCooldown();
            double balance = entry.getOpportunityBalance();
            if (mode == Mode.OPPORTUNITY_BALANCED) {
                if (!balances.isEmpty()) {
                    balance = balance(key, balances);
                } else if (weight > 0 && !result.appointed().contains(key)) {
                    balance = OpportunitySampler.settle(balance, result.fairShare, hit);
                }
            } else if (mode == Mode.BALANCED && hit) {
                count = Math.incrementExact(count);
            } else if (mode == Mode.COOLDOWN) {
                remaining = hit ? cooldown : Math.max(0, remaining - 1);
            } else if (weighted()) {
                weight = nextWeight(entry, hit, context);
            }
            if (Double.compare(weight, entry.getWeight()) != 0 || count != entry.getSelectionCount()
                    || remaining != entry.getRemainingCooldown() || balance != entry.getOpportunityBalance()) {
                changes.add(new ForestEntry<>(key, weight, count, remaining, balance));
            }
        }
        return participating ? Optional.of(changes) : Optional.empty();
    }

    private double nextWeight(ForestEntry<K> entry, boolean hit, ForestRules.DrawContext<K> context) {
        K key = entry.getKey();
        double weight = currentWeight(entry);
        if (!hit && entry.getWeight() <= 0) {
            return weight;
        }
        if (hit && weight <= 0) {
            weight = context.getPoolMaxWeight() > 0 ? context.getPoolMaxWeight() : 1;
        }
        if (rules instanceof ForestRules.ContextAware) {
            return ((ForestRules.ContextAware<K>) rules).resolve(key, weight, hit, context);
        }
        double next = rules.resolve(key, weight, hit);
        return mode == Mode.ADAPTIVE ? Math.max(Double.MIN_VALUE, next) : next;
    }
}
