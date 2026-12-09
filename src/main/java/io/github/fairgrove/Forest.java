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
 * @param <K> 条目键类型
 */
public class Forest<K> {

    private final Map<K, Double> weights = new LinkedHashMap<>();
    private final ForestStore<K> store;
    private final ForestRules<K> rules;
    private final Random random;
    private final Set<K> appoint;
    private final Set<K> exclude;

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
     * 登记条目。若条目已存在则忽略,不存在则以初始权重登记。
     *
     * @param key 条目键
     */
    public void register(K key) {
        weights.putIfAbsent(key, 1.0);
    }

    /**
     * 执行一次抽样并更新权重状态。
     *
     * @param k 需要抽取的数量
     * @return 抽中的条目键集合
     */
    public Set<K> draw(int k) {
        List<K> pool = new ArrayList<>(weights.keySet());
        Set<K> forced = new LinkedHashSet<>();
        for (K key : appoint) {
            if (weights.containsKey(key) && !exclude.contains(key)) {
                forced.add(key);
            }
        }
        List<K> candidates = new ArrayList<>(pool);
        candidates.removeAll(forced);
        candidates.removeAll(exclude);
        int remaining = k - forced.size();
        List<K> drawn = new ArrayList<>(forced);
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
        for (Map.Entry<K, Double> entry : weights.entrySet()) {
            K key = entry.getKey();
            double oldWeight = entry.getValue();
            double newWeight = rules.resolve(key, oldWeight, drawnSet.contains(key));
            entry.setValue(newWeight);
            entries.add(new ForestStore.ForestEntry<>(key, newWeight));
        }
        store.saveAll(entries);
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
