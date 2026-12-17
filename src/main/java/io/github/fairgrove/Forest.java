/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 公平轮转森林状态机
 */
package io.github.fairgrove;

import io.github.fairgrove.ForestStore.ForestEntry;

import java.util.ArrayList;
import java.util.Collections;
import java.util.ConcurrentModificationException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

/** 有状态的不放回抽取。多线程共享时通过 {@link SynchronizedForest} 访问。 */
public class Forest<K> implements ForestApi<K> {

    /** 内置抽取模式，WEIGHTED 使用可定制的权重规则。 */
    public enum Mode {
        RANDOM, WEIGHTED, ADAPTIVE, BALANCED, COOLDOWN, OPPORTUNITY_BALANCED
    }

    private final Map<K, ForestEntry<K>> entries = new LinkedHashMap<>();
    private final ForestStore<K> store;
    private final Object owner = new Object();
    private final DrawEngine<K> engine;
    private long version;
    private long round;

    private Forest(Builder<K> builder) {
        store = builder.store;
        engine = new DrawEngine<>(entries, builder.mode, builder.rules, builder.cooldown,
                builder.tolerance, builder.appoint, builder.exclude, builder.random);
        if (store instanceof ForestStore.Versioned) {
            ForestStore.State<K> loaded = ((ForestStore.Versioned<K>) store).loadState();
            version = loaded.version();
            round = loaded.round();
            load(loaded.entries());
        } else if (store != null) {
            load(store.loadAll());
        }
        if (builder.initialWeights != null) {
            List<ForestEntry<K>> additions = new ArrayList<>();
            builder.initialWeights.forEach((key, weight) -> {
                if (key == null || weight == null || !Double.isFinite(weight)) {
                    throw new IllegalArgumentException("Expected non-null key and finite weight");
                }
                if (!entries.containsKey(key)) {
                    additions.add(new ForestEntry<>(key, weight));
                }
            });
            if (!additions.isEmpty()) {
                persist(additions, Collections.emptySet(), round);
            }
        }
    }

    private void load(List<ForestEntry<K>> changes) {
        for (ForestEntry<K> entry : changes) {
            entries.put(entry.getKey(), entry);
        }
    }

    /** 创建可定制的加权森林。 */
    public static <K> Builder<K> builder() {
        return new Builder<>();
    }

    /** 兼容原有的加权轮转，参数表示命中后扣减的权重。 */
    public static <K> Forest<K> rotating(int penalty) {
        return Forest.<K>builder().rules(ForestRules.rotate(penalty)).build();
    }

    /** 每轮等概率抽取。 */
    public static <K> Forest<K> random(Iterable<K> keys) {
        return Forest.<K>builder().uniform().buildWith(keys);
    }

    /** 相同入选次数的对象随机打破平局，优先选择入选次数最少的对象。 */
    public static <K> Forest<K> balanced(Iterable<K> keys) {
        return Forest.<K>builder().balanced().buildWith(keys);
    }

    /** 从实际参与的阶段累计公平份额，优先抽取份额差额最大的成员。 */
    public static <K> Forest<K> opportunityBalanced(Iterable<K> keys) {
        return opportunityBalanced(keys, 0);
    }

    /** 在临界差额上下指定的份额容差内等概率竞争。 */
    public static <K> Forest<K> opportunityBalanced(Iterable<K> keys, double tolerance) {
        return Forest.<K>builder().opportunityBalanced(tolerance).buildWith(keys);
    }

    /** 未抽中时权重增加 1，抽中时权重减半。 */
    public static <K> Forest<K> adaptive(Iterable<K> keys) {
        return Forest.<K>builder().adaptive().buildWith(keys);
    }

    /** 入选后跳过接下来指定数量的参与轮次。 */
    public static <K> Forest<K> cooldown(Iterable<K> keys, int rounds) {
        return Forest.<K>builder().cooldown(rounds).buildWith(keys);
    }

    /** 从快照恢复独立的内存实例，重新创建随机源。 */
    public static <K> Forest<K> restore(ForestSnapshot<K> snapshot) {
        return restore(snapshot, snapshot.rules);
    }

    /** 从快照恢复，并由调用方重新绑定权重规则。 */
    public static <K> Forest<K> restore(ForestSnapshot<K> snapshot, ForestRules<K> rules) {
        Builder<K> builder = Forest.<K>builder().appoint(snapshot.appoint).exclude(snapshot.exclude);
        builder.mode = snapshot.mode;
        builder.rules = Objects.requireNonNull(rules, "rules");
        builder.cooldown = snapshot.cooldown;
        builder.tolerance = snapshot.opportunityTolerance();
        Forest<K> forest = builder.build();
        forest.entries.putAll(snapshot.entries());
        forest.version = snapshot.version();
        forest.round = snapshot.round();
        return forest;
    }

    @Override
    public ForestSnapshot<K> snapshot() {
        return new ForestSnapshot<>(entries, version, round, engine.mode, engine.rules,
                engine.cooldown, engine.tolerance, engine.appoint, engine.exclude);
    }

    @Override
    public Map<K, Double> weights() {
        Map<K, Double> copy = new LinkedHashMap<>();
        entries.forEach((key, entry) -> copy.put(key, entry.getWeight()));
        return Collections.unmodifiableMap(copy);
    }

    @Override
    public void register(K key) {
        registerAll(Collections.singleton(key));
    }

    @Override
    public void registerAll(Iterable<K> keys) {
        if (keys == null) {
            throw new IllegalArgumentException("keys must not be null");
        }
        Map<K, ForestEntry<K>> additions = new LinkedHashMap<>();
        for (K key : keys) {
            if (key == null) {
                throw new IllegalArgumentException("key must not be null");
            }
            if (!entries.containsKey(key)) {
                additions.computeIfAbsent(key, item -> new ForestEntry<>(item, 1.0));
            }
        }
        if (!additions.isEmpty()) {
            persist(new ArrayList<>(additions.values()), Collections.emptySet(), round);
        }
    }

    @Override
    public void sync(Iterable<K> keys) {
        Set<K> current = DrawRequest.keys(keys);
        Set<K> removed = new LinkedHashSet<>(entries.keySet());
        removed.removeAll(current);
        if (!removed.isEmpty() && store != null && !(store instanceof ForestStore.Versioned)) {
            throw new UnsupportedOperationException("Atomic removal during sync requires a versioned store");
        }
        List<ForestEntry<K>> additions = new ArrayList<>();
        for (K key : current) {
            if (!entries.containsKey(key)) {
                additions.add(new ForestEntry<>(key, 1.0));
            }
        }
        if (!additions.isEmpty() || !removed.isEmpty()) {
            persist(additions, Collections.unmodifiableSet(removed), round);
        }
    }

    @Override
    public boolean remove(K key) {
        if (!entries.containsKey(key)) {
            return false;
        }
        persist(Collections.emptyList(), Collections.singleton(key), round);
        return true;
    }

    private void persist(List<ForestEntry<K>> changes, Set<K> removed, long nextRound) {
        if (store instanceof ForestStore.Versioned) {
            ForestStore.Versioned<K> versioned = (ForestStore.Versioned<K>) store;
            if (!versioned.compareAndSet(version, nextRound, Collections.unmodifiableList(changes), removed)) {
                throw new ConcurrentModificationException("Store changed. Reload the forest before retrying");
            }
        } else if (store != null) {
            if (!changes.isEmpty()) {
                store.save(Collections.unmodifiableList(changes));
            }
            removed.forEach(store::remove);
        }
        removed.forEach(entries::remove);
        load(changes);
        round = nextRound;
        version++;
    }

    @Override
    public Set<K> draw(int count) {
        return draw(count, null, null);
    }

    @Override
    public Set<K> draw(int count, Set<K> appointIds, Set<K> excludeIds) {
        DrawRequest.Builder<K> request = DrawRequest.of(Math.max(0, count));
        if (appointIds != null) {
            request.appoint(appointIds);
        }
        if (excludeIds != null) {
            request.exclude(excludeIds);
        }
        return new LinkedHashSet<>(draw(request.build()).selected());
    }

    @Override
    public Set<K> drawExcluding(int count, Set<K> excludeIds) {
        return draw(count, null, excludeIds);
    }

    @Override
    public Set<K> drawFrom(int count, Set<K> candidates, Set<K> excludeIds) {
        DrawRequest.Builder<K> request = DrawRequest.of(Math.max(0, count));
        if (candidates != null) {
            request.candidates(candidates);
        }
        if (excludeIds != null) {
            request.exclude(excludeIds);
        }
        return new LinkedHashSet<>(draw(request.build()).selected());
    }

    @Override
    public DrawResult<K> draw(DrawRequest<K> request) {
        DrawEngine<K> current = prepare(request);
        DrawResult<K> result = current.select(request, Collections.emptySet(), Collections.emptyMap(), null, version);
        return apply(current, request, result);
    }

    private DrawEngine<K> prepare(DrawRequest<K> request) {
        return request.registerCandidates ? engine.withCurrent(request.candidates) : engine;
    }

    @Override
    public DrawResult<K> preview(DrawRequest<K> request) {
        return prepare(request).select(request, Collections.emptySet(), Collections.emptyMap(), owner, version);
    }

    @Override
    public DrawResult<K> commit(DrawResult<K> preview) {
        if (preview.owner != owner) {
            throw new IllegalArgumentException("Expected a preview from this forest");
        }
        checkVersion(preview.version);
        return apply(prepare(preview.request), preview.request, preview);
    }

    private DrawResult<K> apply(DrawEngine<K> current, DrawRequest<K> request, DrawResult<K> result) {
        return finish(current, request, result, Collections.emptyMap());
    }

    DrawResult<K> finish(DrawEngine<K> current, DrawRequest<K> request, DrawResult<K> result,
                         Map<K, Double> balances) {
        if (request.count > 0) {
            Optional<List<ForestEntry<K>>> updates = current.changes(request, result, balances);
            List<ForestEntry<K>> changes = current.includeAdditions(updates.orElseGet(Collections::emptyList));
            if (updates.isPresent() || !changes.isEmpty()) {
                persist(changes, Collections.emptySet(), updates.isPresent() ? round + 1 : round);
            }
        }
        return result;
    }

    @Override
    public DrawSession<K> session() {
        return new DrawSession<>(this, version, engine, null);
    }

    @Override
    public DrawSession<K> session(Iterable<K> currentIds) {
        Set<K> current = DrawRequest.keys(currentIds);
        return new DrawSession<>(this, version, engine.withCurrent(current), current);
    }

    void checkVersion(long expected) {
        if (version != expected) {
            throw new ConcurrentModificationException("The forest changed after this draw was started");
        }
    }

    /** 配置抽取模式、全局约束、随机源和存储。 */
    public static final class Builder<K> {
        private ForestStore<K> store;
        private ForestRules<K> rules = new ForestRules<K>() {};
        private Mode mode = Mode.WEIGHTED;
        private int cooldown;
        private double tolerance;
        private Random random = new Random();
        private Set<K> appoint = Collections.emptySet();
        private Set<K> exclude = Collections.emptySet();
        private Map<K, Double> initialWeights;

        /** 设置初始权重，已存在的存储记录优先。 */
        public Builder<K> initialWeights(Map<K, Double> initialWeights) {
            this.initialWeights = initialWeights;
            return this;
        }

        /** 设置状态存储。 */
        public Builder<K> store(ForestStore<K> store) {
            this.store = Objects.requireNonNull(store, "store");
            return this;
        }

        /** 切换到自定义加权模式。 */
        public Builder<K> rules(ForestRules<K> rules) {
            this.rules = Objects.requireNonNull(rules, "rules");
            return mode(Mode.WEIGHTED, 0);
        }

        /** 切换到每轮等概率模式。 */
        public Builder<K> uniform() {
            return mode(Mode.RANDOM, 0);
        }

        /** 切换到均衡轮转模式。 */
        public Builder<K> balanced() {
            return mode(Mode.BALANCED, 0);
        }

        /** 切换到按实际参与机会均衡的动态模式。 */
        public Builder<K> opportunityBalanced() {
            return opportunityBalanced(0);
        }

        /** 设置机会差额容差，须为有限非负数。零容差仅在同分时随机。 */
        public Builder<K> opportunityBalanced(double tolerance) {
            if (!Double.isFinite(tolerance) || tolerance < 0) {
                throw new IllegalArgumentException("Opportunity tolerance must be finite and non-negative");
            }
            mode(Mode.OPPORTUNITY_BALANCED, 0);
            this.tolerance = tolerance;
            return this;
        }

        /** 切换到自适应加权模式。 */
        public Builder<K> adaptive() {
            this.rules = ForestRules.proportional(1, 0.5);
            return mode(Mode.ADAPTIVE, 0);
        }

        /** 切换到固定参与轮数的冷却模式。 */
        public Builder<K> cooldown(int rounds) {
            if (rounds < 0) {
                throw new IllegalArgumentException("cooldown rounds must not be negative");
            }
            return mode(Mode.COOLDOWN, rounds);
        }

        private Builder<K> mode(Mode mode, int rounds) {
            this.mode = mode;
            this.cooldown = rounds;
            this.tolerance = 0;
            return this;
        }

        /** 指定随机源。 */
        public Builder<K> random(Random random) {
            this.random = Objects.requireNonNull(random, "random");
            return this;
        }

        /** 设置全局必中名单，按迭代顺序确定优先级。 */
        public Builder<K> appoint(Set<K> appoint) {
            this.appoint = appoint == null ? Collections.emptySet() : DrawRequest.keys(appoint);
            return this;
        }

        /** 设置全局排除名单。 */
        public Builder<K> exclude(Set<K> exclude) {
            this.exclude = exclude == null ? Collections.emptySet() : DrawRequest.keys(exclude);
            return this;
        }

        private Forest<K> buildWith(Iterable<K> keys) {
            Forest<K> forest = build();
            forest.registerAll(keys);
            return forest;
        }

        /** 构造森林实例。 */
        public Forest<K> build() {
            return new Forest<>(this);
        }
    }
}
