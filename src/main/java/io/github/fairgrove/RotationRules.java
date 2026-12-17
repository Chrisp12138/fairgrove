/**
 * @Author: chenpan
 * @Date: 2026/12/9 11:52
 * @Description: 轮次感知的轮转规则集合
 */
package io.github.fairgrove;

/**
 * 轮次感知的森林规则预设。
 *
 * <p>与 {@link ForestRules} 的静态预设相比,这里的规则可以读取
 * {@link ForestRules.DrawContext}(本轮抽取数量、池内最大权重),
 * 适合每轮抽取数量不同、需要按比例计算砍伐力度的场景。
 */
public final class RotationRules {

    private RotationRules() {
    }

    /**
     * 比例轮转规则，计划抽取比例越低，扣减越多。
     *
     * <p>砍伐值 {@code fellValue = ceil(poolSize / drawCount) - 1},即
     * "整池要抽多少轮才能轮完,被抽中者就要冷却多少轮减一"。
     * 等价于督查抽取业务 {@code getDivideRound(poolSize, singleNum) - 1} 的语义。
     *
     * @param growth 未抽中时的增量(通常为 1)
     * @param <K>    条目键类型
     * @return 轮次感知的比例轮转规则
     */
    public static <K> ForestRules.ContextAware<K> proportionalToDrawCount(double growth) {
        if (!Double.isFinite(growth) || growth <= 0) {
            throw new IllegalArgumentException("growth must be positive and finite");
        }
        return new ForestRules.ContextAware<K>() {
            @Override
            public double recover(K key, double weight) {
                return weight + growth;
            }

            @Override
            public double grow(K key, double oldWeight, double suggestedWeight) {
                return oldWeight + growth;
            }

            @Override
            public double resolve(K key, double oldWeight, boolean drawn, ForestRules.DrawContext<K> context) {
                if (!drawn) {
                    return grow(key, oldWeight, oldWeight);
                }
                int drawCount = Math.max(context.getDrawCount(), 1);
                int poolSize = Math.max(context.getPoolSize(), 1);
                int fellValue = (int) Math.ceil((double) poolSize / drawCount) - 1;
                if (fellValue < 0) {
                    fellValue = 0;
                }
                return oldWeight + growth - fellValue;
            }
        };
    }
}
