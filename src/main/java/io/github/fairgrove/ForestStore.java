/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 森林状态存储接口
 */
package io.github.fairgrove;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 森林状态存储接口。
 *
 * <p>{@link Forest} 通过该接口加载与持久化每个条目的权重状态,
 * 便于替换为内存、JDBC、Redis 等不同实现。
 */
public interface ForestStore<K> {

    /** 支持原子读取及按版本提交增量的存储。 */
    interface Versioned<K> extends ForestStore<K> {
        /** 同时读取条目、版本及轮次。 */
        State<K> loadState();

        /** 仅在版本匹配时原子写入增量、删除项和轮次，版本加一。 */
        boolean compareAndSet(long expectedVersion, long nextRound,
                              List<ForestEntry<K>> changes, Set<K> removed);

        @Override
        default List<ForestEntry<K>> loadAll() {
            return loadState().entries();
        }

        @Override
        default void saveAll(List<ForestEntry<K>> entries) {
            throw new UnsupportedOperationException("Use compareAndSet");
        }

        @Override
        default void remove(K key) {
            throw new UnsupportedOperationException("Use compareAndSet");
        }
    }

    /** 原子读取的持久化状态。 */
    final class State<K> {
        private final long version;
        private final long round;
        private final List<ForestEntry<K>> entries;

        /** 构造一致的版本快照。 */
        public State(long version, long round, List<ForestEntry<K>> entries) {
            if (round < 0 || version < round) {
                throw new IllegalArgumentException("Expected 0 <= round <= version");
            }
            this.version = version;
            this.round = round;
            this.entries = List.copyOf(entries);
        }

        /** 存储版本。 */
        public long version() {
            return version;
        }

        /** 已提交的轮次。 */
        public long round() {
            return round;
        }

        /** 已登记的条目状态。 */
        public List<ForestEntry<K>> entries() {
            return entries;
        }
    }

    /**
     * 加载全部条目状态。
     *
     * @return 已存在的条目状态列表
     */
    List<ForestEntry<K>> loadAll();

    /**
     * 批量保存条目状态。
     *
     * @param entries 需要保存的条目状态
     */
    void saveAll(List<ForestEntry<K>> entries);

    /**
     * 保存本轮发生变化的条目状态(增量持久化)。
     *
     * <p>默认实现把变化集委托给 {@link #saveAll} 全量保存;实现类可覆写
     * 此方法以利用增量语义(如 JDBC 只更新变化行),减少持久化开销。
     *
     * @param changedEntries 本轮发生变化的条目状态
     */
    default void save(List<ForestEntry<K>> changedEntries) {
        saveAll(changedEntries);
    }

    /**
     * 移除指定条目状态。
     *
     * <p>持久化实现应显式支持删除，避免恢复时重新加载已删除的对象。
     *
     * @param key 条目键
     */
    default void remove(K key) {
        throw new UnsupportedOperationException("Store does not support removal");
    }

    /**
     * 森林条目状态。
     *
     * @param <K> 条目键类型
     */
    final class ForestEntry<K> {
        private final K key;
        private final double weight;
        private final long selectionCount;
        private final int remainingCooldown;
        private final double opportunityBalance;

        /**
         * 构造森林条目状态。
         *
         * @param key    条目键
         * @param weight 当前权重
         */
        public ForestEntry(K key, double weight) {
            this(key, weight, 0, 0);
        }

        /** 构造包含均衡计数和剩余冷却轮数的条目。 */
        public ForestEntry(K key, double weight, long selectionCount, int remainingCooldown) {
            this(key, weight, selectionCount, remainingCooldown, 0);
        }

        /** 构造完整条目，机会差额为累计公平份额减随机入选次数。 */
        public ForestEntry(K key, double weight, long selectionCount, int remainingCooldown, double opportunityBalance) {
            this.key = Objects.requireNonNull(key, "key");
            if (!Double.isFinite(weight) || !Double.isFinite(opportunityBalance)
                    || selectionCount < 0 || remainingCooldown < 0) {
                throw new IllegalArgumentException("Invalid entry state for " + key);
            }
            this.weight = weight;
            this.selectionCount = selectionCount;
            this.remainingCooldown = remainingCooldown;
            this.opportunityBalance = opportunityBalance;
        }

        /** 机会均衡模式累计差额，正数表示应优先抽取。 */
        public double getOpportunityBalance() {
            return opportunityBalance;
        }

        /** 均衡模式累计入选次数。 */
        public long getSelectionCount() {
            return selectionCount;
        }

        /** 冷却模式剩余禁抽轮数。 */
        public int getRemainingCooldown() {
            return remainingCooldown;
        }

        /**
         * 获取条目键。
         *
         * @return 条目键
         */
        public K getKey() {
            return key;
        }

        /**
         * 获取当前权重。
         *
         * @return 当前权重
         */
        public double getWeight() {
            return weight;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ForestEntry)) {
                return false;
            }
            ForestEntry<?> that = (ForestEntry<?>) other;
            return Double.compare(weight, that.weight) == 0 && key.equals(that.key)
                    && selectionCount == that.selectionCount && remainingCooldown == that.remainingCooldown
                    && Double.compare(opportunityBalance, that.opportunityBalance) == 0;
        }

        @Override
        public int hashCode() {
            return Objects.hash(key, weight, selectionCount, remainingCooldown, opportunityBalance);
        }

        @Override
        public String toString() {
            return "ForestEntry{key=" + key + ", weight=" + weight + ", selectionCount="
                    + selectionCount + ", remainingCooldown=" + remainingCooldown
                    + ", opportunityBalance=" + opportunityBalance + "}";
        }
    }
}
