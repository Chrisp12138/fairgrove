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
 * <p>默认规则:未抽中 +1,抽中保持原权重(即无变化)。业务方通过覆写
 * {@link #grow} 和 {@link #fell} 自定义更新策略。
 *
 * @param <K> 条目键类型
 */
public interface ForestRules<K> {

    /** 非正权重在本轮抽取前的恢复值，默认保持冻结。 */
    default double recover(K key, double weight) {
        return weight;
    }

    /**
     * 保留旧规则的兼容入口，获取本轮计划数请使用 {@link ContextAware} 和 {@link DrawContext}。
     *
     * @return 本轮抽取数量,未设置时为 -1
     */
    default int currentDrawCount() {
        return -1;
    }

    /**
     * 条目未被抽中时的权重更新(长高)。
     *
     * @param key         条目键
     * @param oldWeight   原权重
     * @param suggestedWeight 建议权重,通常为 {@code oldWeight},可忽略
     * @return 最终权重
     */
    default double grow(K key, double oldWeight, double suggestedWeight) {
        return oldWeight + 1;
    }

    /**
     * 条目被抽中时的权重更新(砍伐)。
     *
     * @param key         条目键
     * @param oldWeight   原权重
     * @param suggestedWeight 建议权重,通常为 {@code oldWeight},可忽略
     * @return 最终权重
     */
    default double fell(K key, double oldWeight, double suggestedWeight) {
        return oldWeight;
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

    /**
     * 轮次上下文:森林在每轮抽取后通过此对象向规则提供本轮信息。
     *
     * @param <K> 条目键类型
     */
    final class DrawContext<K> {
        private final int drawCount;
        private final double poolMaxWeight;
        private final int poolSize;

        DrawContext(int drawCount, double poolMaxWeight, int poolSize) {
            this.drawCount = drawCount;
            this.poolMaxWeight = poolMaxWeight;
            this.poolSize = poolSize;
        }

        /**
         * 本轮计划抽取数量。
         *
         * @return 抽取数量
         */
        public int getDrawCount() {
            return drawCount;
        }

        /**
         * 本轮开始时池内最大权重(不含已冷却条目)。
         *
         * @return 最大权重,池为空时为 0
         */
        public double getPoolMaxWeight() {
            return poolMaxWeight;
        }

        /**
         * 本轮范围内未被排除的登记条目数，包含处于冷却中的对象。
         *
         * @return 池子大小
         */
        public int getPoolSize() {
            return poolSize;
        }
    }

    /**
     * 轮次感知规则:可读取 {@link DrawContext}(本轮抽取数、池内最大权重)计算更新。
     *
     * <p>典型用途:砍伐值随本轮抽取数变化(如 {@code fellValue = ceil(poolSize / drawCount) - 1},
     * 计划抽取比例越低，扣减越多)。
     *
     * @param <K> 条目键类型
     */
    interface ContextAware<K> extends ForestRules<K> {

        /**
         * 覆写此方法以读取轮次上下文。
         *
         * @param key       条目键
         * @param oldWeight 原权重
         * @param drawn     是否被抽中
         * @param context   本轮上下文
         * @return 最终权重
         */
        default double resolve(K key, double oldWeight, boolean drawn, DrawContext<K> context) {
            return drawn ? fell(key, oldWeight, oldWeight) : grow(key, oldWeight, oldWeight);
        }

        @Override
        default double resolve(K key, double oldWeight, boolean drawn) {
            return resolve(key, oldWeight, drawn, new DrawContext<>(-1, 0, 0));
        }
    }

    /**
     * 加权轮转规则。未抽中时增加 1，非正权重在每轮抽取前恢复 1。
     *
     * @param poolSize 抽中时扣减的权重
     * @param <K>      条目键类型
     * @return 轮转规则
     */
    static <K> ForestRules<K> rotate(int poolSize) {
        if (poolSize <= 0) {
            throw new IllegalArgumentException("poolSize must be positive");
        }
        return new ForestRules<K>() {
            @Override
            public double recover(K key, double weight) {
                return weight + 1;
            }

            @Override
            public double grow(K key, double oldWeight, double suggestedWeight) {
                return oldWeight + 1;
            }

            @Override
            public double fell(K key, double oldWeight, double suggestedWeight) {
                return oldWeight - poolSize;
            }
        };
    }

    /**
     * 简单加减规则:未抽中 +{@code growth},抽中 +{@code penalty}(通常为负)。
     *
     * @param growth  未抽中时的增量
     * @param penalty 抽中时的增量(通常为负数,如 -2)
     * @param <K>     条目键类型
     * @return 加减规则
     */
    static <K> ForestRules<K> growFell(double growth, double penalty) {
        return new ForestRules<K>() {
            @Override
            public double grow(K key, double oldWeight, double suggestedWeight) {
                return oldWeight + growth;
            }

            @Override
            public double fell(K key, double oldWeight, double suggestedWeight) {
                return oldWeight + penalty;
            }
        };
    }

    /**
     * 比例衰减规则:未抽中 +{@code growth},抽中乘以 {@code keepRatio}。
     *
     * <p>{@code keepRatio} 取 (0,1) 区间时权重保持正,条目不进入冷却期。
     *
     * @param growth    未抽中时的增量
     * @param keepRatio 抽中时保留的比例(如 0.3 表示砍掉 70%)
     * @param <K>       条目键类型
     * @return 比例衰减规则
     */
    static <K> ForestRules<K> proportional(double growth, double keepRatio) {
        return new ForestRules<K>() {
            @Override
            public double grow(K key, double oldWeight, double suggestedWeight) {
                return oldWeight + growth;
            }

            @Override
            public double fell(K key, double oldWeight, double suggestedWeight) {
                return oldWeight * keepRatio;
            }
        };
    }

    /**
     * 基于 lambda 自定义规则,适合不想写匿名类的简单场景。
     *
     * @param growFn 未抽中时的权重计算函数
     * @param fellFn 抽中时的权重计算函数
     * @param <K>    条目键类型
     * @return 自定义规则
     */
    static <K> ForestRules<K> of(
            java.util.function.BiFunction<K, Double, Double> growFn,
            java.util.function.BiFunction<K, Double, Double> fellFn) {
        return new ForestRules<K>() {
            @Override
            public double grow(K key, double oldWeight, double suggestedWeight) {
                return growFn.apply(key, oldWeight);
            }

            @Override
            public double fell(K key, double oldWeight, double suggestedWeight) {
                return fellFn.apply(key, oldWeight);
            }
        };
    }
}
