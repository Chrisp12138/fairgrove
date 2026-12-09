/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 森林状态存储接口
 */
package io.github.fairgrove;

import java.util.List;

/**
 * 森林状态存储接口。
 *
 * <p>{@link Forest} 通过该接口加载与持久化每个条目的权重状态,
 * 便于替换为内存、JDBC、Redis 等不同实现。
 */
public interface ForestStore<K> {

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
     * <p>默认空实现:仅依赖内存状态管理的场景可忽略;持久化实现
     * (JDBC/Redis 等)应覆写以同步删除存储中的对应条目。
     *
     * @param key 条目键
     */
    default void remove(K key) {
    }

    /**
     * 森林条目状态。
     *
     * @param <K> 条目键类型
     */
    final class ForestEntry<K> {
        private final K key;
        private final double weight;

        /**
         * 构造森林条目状态。
         *
         * @param key    条目键
         * @param weight 当前权重
         */
        public ForestEntry(K key, double weight) {
            this.key = key;
            this.weight = weight;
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
            return Double.compare(weight, that.weight) == 0
                    && (key == null ? that.key == null : key.equals(that.key));
        }

        @Override
        public int hashCode() {
            int result = key == null ? 0 : key.hashCode();
            return 31 * result + Double.hashCode(weight);
        }

        @Override
        public String toString() {
            return "ForestEntry{key=" + key + ", weight=" + weight + "}";
        }
    }
}
