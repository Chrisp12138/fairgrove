/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 森林权重更新规则接口
 */
package io.github.fairgrove;

/**
 * 森林权重更新规则。
 *
 * <p>“森林”把每个条目的权重状态视为一棵树:被抽中则“砍伐”(权重削减),
 * 未被抽中则“长高”(权重增长)。权重小于等于 0 表示进入冷却期,不再参与抽样。
 *
 * @param <K> 条目键类型
 */
public interface ForestRules<K> {

    /**
     * 条目未被抽中时的权重更新(长高)。
     *
     * @param key         条目键
     * @param oldWeight   原权重
     * @param newWeight   期望更新后的权重,返回该值或 {@link #resolve} 的结果
     * @return 最终权重
     */
    default double grow(K key, double oldWeight, double newWeight) {
        return newWeight;
    }

    /**
     * 条目被抽中时的权重更新(砍伐)。
     *
     * @param key         条目键
     * @param oldWeight   原权重
     * @param newWeight   期望更新后的权重,返回该值或 {@link #resolve} 的结果
     * @return 最终权重
     */
    default double fell(K key, double oldWeight, double newWeight) {
        return newWeight;
    }

    /**
     * 自定义裁决:当 {@link #grow} 或 {@link #fell} 无法表达时介入。
     *
     * @param key       条目键
     * @param oldWeight 原权重
     * @param drawn     是否被抽中
     * @return 最终权重
     */
    default double resolve(K key, double oldWeight, boolean drawn) {
        return drawn ? fell(key, oldWeight, oldWeight) : grow(key, oldWeight, oldWeight);
    }
}
