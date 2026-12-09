/**
 * @Author: chenpan
 * @Date: 2026/12/9 10:52
 * @Description: 森林操作接口
 */
package io.github.fairgrove;

import java.util.Map;
import java.util.Set;

/**
 * 森林操作的公共接口,供 {@link Forest} 与 {@link SynchronizedForest} 共同实现。
 *
 * <p>调用方可面向该接口编程,根据并发需求选择实现:
 *
 * <pre>{@code
 * ForestApi<String> singleThread = Forest.<String>builder().build();
 * ForestApi<String> concurrent = SynchronizedForest.of(Forest.<String>builder().build());
 * }</pre>
 *
 * @param <K> 条目键类型
 */
public interface ForestApi<K> {

    /**
     * 登记条目。若条目已存在则忽略,不存在则以初始权重登记。
     *
     * @param key 条目键
     */
    void register(K key);

    /**
     * 批量登记条目。
     *
     * @param keys 条目键集合
     */
    void registerAll(Iterable<K> keys);

    /**
     * 移除条目及其权重状态。
     *
     * @param key 条目键
     * @return 移除前是否存在该条目
     */
    boolean remove(K key);

    /**
     * 执行一次抽样并更新权重状态。
     *
     * @param k 需要抽取的数量
     * @return 抽中的条目键集合
     */
    Set<K> draw(int k);

    /**
     * 执行一次抽样并更新权重状态,支持按轮次指定必中/必不中。
     *
     * @param k          需要抽取的数量
     * @param appointIds 本次必中的条目键,可为 null
     * @param excludeIds 本次必不中的条目键,可为 null
     * @return 抽中的条目键集合
     */
    Set<K> draw(int k, Set<K> appointIds, Set<K> excludeIds);

    /**
     * 获取当前全部权重状态。
     *
     * @return 条目键到权重的只读视图
     */
    Map<K, Double> weights();
}
