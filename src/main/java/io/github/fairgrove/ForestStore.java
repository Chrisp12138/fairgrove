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
     * 森林条目状态。
     *
     * @param <K> 条目键类型
     */
    final class ForestEntry<K> {
        private final K key;
        private double weight;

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

        /**
         * 设置当前权重。
         *
         * @param weight 当前权重
         */
        public void setWeight(double weight) {
            this.weight = weight;
        }
    }
}
