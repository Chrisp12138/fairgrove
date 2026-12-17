/**
 * @Author: chenpan
 * @Date: 2026/12/17 11:05
 * @Description: 不可变抽取结果及诊断信息
 */
package io.github.fairgrove;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 一次抽取的结果。所有集合均不可修改。 */
public final class DrawResult<K> {
    /** 已登记条目的本轮处理原因。 */
    public enum Reason {
        APPOINTED, SAMPLED, OUT_OF_SCOPE, EXCLUDED, COOLDOWN, NON_POSITIVE_WEIGHT,
        APPOINTMENT_LIMIT, NOT_SELECTED
    }

    private final int requested;
    private final Set<K> appointed;
    private final Set<K> sampled;
    private final Set<K> selected;
    private final Map<K, Reason> reasons;
    private final List<OpportunityStage<K>> stages;
    final double fairShare;
    final Object owner;
    final long version;
    final DrawRequest<K> request;

    DrawResult(int requested, Set<K> appointed, Set<K> sampled, Map<K, Reason> reasons,
               Object owner, long version, DrawRequest<K> request, double fairShare,
               List<OpportunityStage<K>> stages) {
        this.requested = requested;
        this.appointed = DrawRequest.keys(appointed);
        this.sampled = DrawRequest.keys(sampled);
        Set<K> union = new LinkedHashSet<>(appointed);
        union.addAll(sampled);
        this.selected = Collections.unmodifiableSet(union);
        this.reasons = Collections.unmodifiableMap(reasons);
        this.owner = owner;
        this.version = version;
        this.request = request;
        this.fairShare = fairShare;
        this.stages = List.copyOf(stages);
    }

    /** 计划抽取数量。 */
    public int requestedCount() {
        return requested;
    }

    /** 实际抽取数量。 */
    public int selectedCount() {
        return selected.size();
    }

    /** 全部入选对象。 */
    public Set<K> selected() {
        return selected;
    }

    /** 因指定而入选的对象。 */
    public Set<K> appointed() {
        return appointed;
    }

    /** 通过随机抽样入选的对象。 */
    public Set<K> sampled() {
        return sampled;
    }

    /** 尚缺的名额。 */
    public int shortfall() {
        return requested - selectedCount();
    }

    /** 是否达到计划数量。 */
    public boolean isComplete() {
        return shortfall() == 0;
    }

    /** 逐项原因，未启用诊断时为空。 */
    public Map<K, Reason> reasons() {
        return reasons;
    }

    /** 按执行顺序返回机会均衡阶段，其他模式或未启用诊断时为空。 */
    public List<OpportunityStage<K>> opportunityStages() {
        return stages;
    }
}
