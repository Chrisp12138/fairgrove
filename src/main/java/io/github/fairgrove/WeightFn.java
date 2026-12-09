/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 元素权重提取函数
 */
package io.github.fairgrove;

/**
 * 从元素 T 中取出抽样权重的函数。
 *
 * <p>返回值语义:
 * <ul>
 *   <li>正数:正常参与抽样,权重越大越容易被抽中;</li>
 *   <li>0 或负数:该元素不参与本次抽样(冷却/砍伐状态)。</li>
 * </ul>
 */
@FunctionalInterface
public interface WeightFn<T> {

    /**
     * 返回元素的抽样权重。
     *
     * @param element 待取权重的元素
     * @return 权重值,小于等于 0 表示不参与抽样
     */
    double weight(T element);

    /**
     * 基于对象方法构造权重提取函数。
     *
     * @param <T> 元素类型
     * @return 恒为正 1 的权重提取函数(即等概率抽样)
     */
    static <T> WeightFn<T> uniform() {
        return element -> 1.0;
    }
}
