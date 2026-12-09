/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 公平轮转森林状态机
 */
package io.github.fairgrove;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * 公平轮转森林状态机。
 *
 * <p>在加权随机不放回抽样的基础上,维护每个条目的权重状态:
 * <ul>
 *   <li>被抽中的条目被“砍伐”,权重削减;</li>
 *   <li>未被抽中的条目“长高”,权重增长;</li>
 *   <li>权重小于等于 0 的条目进入冷却期,不再参与抽样。</li>
 * </ul>
 * 该机制保证条目在时间维度上被均匀、随机地轮巡,避免近期重复抽取。
 *
 * <p>状态通过 {@link ForestStore} 持久化,可替换为内存、JDBC、Redis 等实现。
 *
 * <p>线程安全:本类非线程安全,外部调用需自行同步(如仅在单线程或加锁环境下使用)。
 *
 * @param <K> 条目键类型
 */
public class Forest<K> implements ForestApi<K> {

    private final Map<K, Double> weights = new LinkedHashMap<>();
    private final ForestStore<K> store;
    private final ForestRules<K> rules;
    private final Random random;
    private final Set<K> appoint;
    private final Set<K> exclude;
    private int plannedDrawCount = -1;

    private Forest(Builder<K> builder) {
        this.store = builder.store;
        this.rules = builder.rules;
        this.random = builder.random;
        this.appoint = builder.appoint == null ? Collections.emptySet() : new LinkedHashSet<>(builder.appoint);
        this.exclude = builder.exclude == null ? Collections.emptySet() : new LinkedHashSet<>(builder.exclude);
        for (ForestStore.ForestEntry<K> entry : store.loadAll()) {
            weights.put(entry.getKey(), entry.getWeight());
        }
    }

    /**
     * 创建森林构建器。
     *
     * @param <K> 条目键类型
     * @return 构建器
     */
    public static <K> Builder<K> builder() {
        return new Builder<>();
    }

    /**
     * 最简构造:等概率轮转森林,未抽中 +1、抽中砍 {@code poolSize}。
     *
     * <p>等价于 {@code Forest.builder().rules(ForestRules.rotate(poolSize)).build()},
     * 适合不想显式配置规则、只用默认轮转语义的场景。
     *
     * @param poolSize 池子大小(单轮最大抽取数)
     * @param <K>      条目键类型
     * @return 轮转森林实例
     */
    public static <K> Forest<K> rotating(int poolSize) {
        return Forest.<K>builder().rules(ForestRules.rotate(poolSize)).build();
    }

    /**
     * 登记条目。若条目已存在则忽略,不存在则以初始权重登记。
     *
     * @param key 条目键
     */
    public void register(K key) {
        weights.putIfAbsent(key, 1.0);
    }

    /**
     * 批量登记条目。
     *
     * @param keys 条目键集合
     */
    public void registerAll(Iterable<K> keys) {
        for (K key : keys) {
            weights.putIfAbsent(key, 1.0);
        }
    }

    /**
     * 移除条目及其权重状态。
     *
     * @param key 条目键
     * @return 移除前是否存在该条目
     */
    public boolean remove(K key) {
        return weights.remove(key) != null;
    }

    /**
     * 执行一次抽样并更新权重状态。
     *
     * @param k 需要抽取的数量
     * @return 抽中的条目键集合
     */
    public Set<K> draw(int k) {
        return draw(k, null, null);
    }

    /**
     * 执行一次抽样并更新权重状态,支持按轮次指定必中/必不中。
     *
     * <p>本次指定的名单与构建时的名单合并:必中并集、必不中并集。
     *
     * @param k          需要抽取的数量
     * @param appointIds 本次必中的条目键,可为 null
     * @param excludeIds 本次必不中的条目键,可为 null
     * @return 抽中的条目键集合
     */
    public Set<K> draw(int k, Set<K> appointIds, Set<K> excludeIds) {
        this.plannedDrawCount = k;
        Set<K> effectiveAppoint = new LinkedHashSet<>(appoint);
        if (appointIds != null) {
            effectiveAppoint.addAll(appointIds);
        }
        Set<K> effectiveExclude = new LinkedHashSet<>(exclude);
        if (excludeIds != null) {
            effectiveExclude.addAll(excludeIds);
        }
        List<K> pool = new ArrayList<>(weights.keySet());
        Set<K> forced = new LinkedHashSet<>();
        List<K> deadForced = new ArrayList<>();
        for (K key : effectiveAppoint) {
            if (!weights.containsKey(key) || effectiveExclude.contains(key)) {
                continue;
            }
            // 冷却中的必中条目先恢复到最大权重,再参与砍伐,避免死亡螺旋
            if (weights.get(key) <= 0) {
                deadForced.add(key);
            } else {
                forced.add(key);
            }
        }
        List<K> candidates = pool;
        if (!forced.isEmpty() || !deadForced.isEmpty() || !exclude.isEmpty()) {
            candidates = new ArrayList<>(pool);
            for (K key : forced) {
                candidates.remove(key);
            }
            for (K key : deadForced) {
                candidates.remove(key);
            }
            if (!effectiveExclude.isEmpty()) {
                candidates.removeAll(effectiveExclude);
            }
        }
        // 恢复冷却中的必中条目权重
        for (K key : deadForced) {
            double maxWeight = Double.NEGATIVE_INFINITY;
            for (double weight : weights.values()) {
                if (weight > maxWeight) {
                    maxWeight = weight;
                }
            }
            weights.put(key, maxWeight);
        }
        int remaining = k - forced.size();
        if (remaining < 0) {
            // 必中数量超过 k 时截断
            List<K> truncated = new ArrayList<>(forced).subList(0, k);
            applyUpdates(truncated);
            return new LinkedHashSet<>(truncated);
        }
        List<K> drawn = new ArrayList<>(forced);
        drawn.addAll(deadForced);
        if (remaining > 0) {
            drawn.addAll(WeightedSampler.sampleWithoutReplacement(candidates, weights::get, remaining, random));
        }
        applyUpdates(drawn);
        return new LinkedHashSet<>(drawn);
    }

    /**
     * 应用权重更新:抽中砍伐,未中长高。
     *
     * @param drawn 抽中的条目键
     */
    private void applyUpdates(List<K> drawn) {
        Set<K> drawnSet = new LinkedHashSet<>(drawn);
        List<ForestStore.ForestEntry<K>> entries = new ArrayList<>(weights.size());
        ForestRules.DrawContext<K> context = new ForestRules.DrawContext<>(plannedDrawCount, maxActiveWeight(), weights.size());
        this.plannedDrawCount = -1;
        for (Map.Entry<K, Double> entry : weights.entrySet()) {
            K key = entry.getKey();
            double oldWeight = entry.getValue();
            boolean isDrawn = drawnSet.contains(key);
            double newWeight;
            if (!isDrawn && oldWeight <= 0) {
                newWeight = oldWeight;
            } else if (rules instanceof ForestRules.ContextAware) {
                @SuppressWarnings("unchecked")
                ForestRules.ContextAware<K> aware = (ForestRules.ContextAware<K>) rules;
                newWeight = aware.resolve(key, oldWeight, isDrawn, context);
            } else {
                newWeight = rules.resolve(key, oldWeight, isDrawn);
            }
            entry.setValue(newWeight);
            entries.add(new ForestStore.ForestEntry<>(key, newWeight));
        }
        store.saveAll(entries);
    }

    /**
     * 计算当前池内最大正权重(不含冷却条目),池为空时返回 0。
     *
     * @return 最大正权重
     */
    private double maxActiveWeight() {
        double max = 0;
        for (double weight : weights.values()) {
            if (weight > max) {
                max = weight;
            }
        }
        return max;
    }

    /**
     * 获取当前全部权重状态。
     *
     * @return 条目键到权重的只读视图
     */
    public Map<K, Double> weights() {
        return Collections.unmodifiableMap(weights);
    }

    /**
     * 森林构建器。
     *
     * @param <K> 条目键类型
     */
    public static final class Builder<K> {
        private ForestStore<K> store = new InMemoryForestStore<>();
        private ForestRules<K> rules = new ForestRules<K>() {
        };
        private Random random = new Random();
        private Set<K> appoint;
        private Set<K> exclude;

        /**
         * 设置状态存储。
         *
         * @param store 森林状态存储
         * @return 构建器
         */
        public Builder<K> store(ForestStore<K> store) {
            this.store = store;
            return this;
        }

        /**
         * 设置权重更新规则。
         *
         * @param rules 森林规则
         * @return 构建器
         */
        public Builder<K> rules(ForestRules<K> rules) {
            this.rules = rules;
            return this;
        }

        /**
         * 设置随机源。
         *
         * @param random 随机源
         * @return 构建器
         */
        public Builder<K> random(Random random) {
            this.random = random;
            return this;
        }

        /**
         * 设置必中名单。
         *
         * @param appoint 必中条目键集合
         * @return 构建器
         */
        public Builder<K> appoint(Set<K> appoint) {
            this.appoint = appoint;
            return this;
        }

        /**
         * 设置必不中名单。
         *
         * @param exclude 必不中条目键集合
         * @return 构建器
         */
        public Builder<K> exclude(Set<K> exclude) {
            this.exclude = exclude;
            return this;
        }

        /**
         * 构建森林。
         *
         * @return 森林实例
         */
        public Forest<K> build() {
            return new Forest<>(this);
        }
    }
}
