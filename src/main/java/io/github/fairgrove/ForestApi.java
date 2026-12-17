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

    /** 用完整名单同步成员，永久删除缺席者的历史。空名单清空森林。 */
    default void sync(Iterable<K> keys) {
        throw new UnsupportedOperationException("Membership synchronization is not supported");
    }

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
     * 执行一次抽样并更新权重状态,只指定必不中名单。
     *
     * @param k          需要抽取的数量
     * @param excludeIds 本次必不中的条目键,可为 null
     * @return 抽中的条目键集合
     */
    Set<K> drawExcluding(int k, Set<K> excludeIds);

    /**
     * 从指定候选子集中抽样,子集外条目本轮状态冻结(不参与抽样也不成长)。
     *
     * <p>适用于"只在某个标签/分组内抽取"的场景:候选外的条目保持原权重,
     * 候选内的条目正常参与抽样并按规则更新。子集外的必中条目本轮被忽略。
     *
     * @param k          需要抽取的数量
     * @param candidates 候选条目键集合(本轮抽样的范围)
     * @param excludeIds 在候选内额外必不中的条目键,可为 null
     * @return 抽中的条目键集合
     */
    Set<K> drawFrom(int k, Set<K> candidates, Set<K> excludeIds);

    /** 仅在候选子集中抽取。 */
    default Set<K> drawFrom(int count, Set<K> candidates) {
        return drawFrom(count, candidates, null);
    }

    /** 限定在本轮实时名单内抽取，提交时登记新增对象。 */
    default Set<K> drawFromCurrent(int count, Iterable<K> currentIds) {
        return new java.util.LinkedHashSet<>(draw(DrawRequest.<K>of(Math.max(0, count))
                .currentCandidates(currentIds).build()).selected());
    }

    /** 根据本轮条件抽取并提交。 */
    default DrawResult<K> draw(DrawRequest<K> request) {
        throw new UnsupportedOperationException("Draw requests are not supported");
    }

    /** 预抽，不更新条目、轮次或存储。 */
    default DrawResult<K> preview(DrawRequest<K> request) {
        throw new UnsupportedOperationException("Previews are not supported");
    }

    /** 确认当前森林当前版本产生的预抽结果。 */
    default DrawResult<K> commit(DrawResult<K> preview) {
        throw new UnsupportedOperationException("Previews are not supported");
    }

    /** 获取独立的状态快照。 */
    default ForestSnapshot<K> snapshot() {
        throw new UnsupportedOperationException("Snapshots are not supported");
    }

    /** 开启多阶段抽取，共享一次状态更新。 */
    default DrawSession<K> session() {
        throw new UnsupportedOperationException("Sessions are not supported");
    }

    /** 开启限定在实时名单内的会话，所有阶段共享该范围上限。 */
    default DrawSession<K> session(Iterable<K> currentIds) {
        throw new UnsupportedOperationException("Scoped sessions are not supported");
    }

    /**
     * 获取当前全部权重状态。
     *
     * @return 条目键到权重的只读视图
     */
    Map<K, Double> weights();
}
