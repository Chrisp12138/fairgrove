/**
 * @Author: chenpan
 * @Date: 2026/12/17 18:17
 * @Description: 机会均衡阶段统计与成员明细
 */
package io.github.fairgrove;

import java.util.Collections;
import java.util.Map;
import java.util.OptionalDouble;

/** 机会均衡的单阶段只读诊断。随机名额统计不含指定入选者。 */
public final class OpportunityStage<K> {
    private final int index;
    private final int eligible;
    private final int sampled;
    private final OptionalDouble threshold;
    private final double tolerance;
    private final int priority;
    private final int competition;
    private final double meanDeviation;
    private final double maxDeviation;
    private final Map<K, OpportunityDetail> details;

    OpportunityStage(int index, int eligible, int sampled, OptionalDouble threshold, double tolerance,
                     int priority, int competition, double meanDeviation, double maxDeviation,
                     Map<K, OpportunityDetail> details) {
        this.index = index;
        this.eligible = eligible;
        this.sampled = sampled;
        this.threshold = threshold;
        this.tolerance = tolerance;
        this.priority = priority;
        this.competition = competition;
        this.meanDeviation = meanDeviation;
        this.maxDeviation = maxDeviation;
        this.details = Collections.unmodifiableMap(details);
    }

    /** 阶段序号，从 1 开始。 */
    public int stageIndex() {
        return index;
    }

    /** 有效随机候选人数。 */
    public int eligibleCount() {
        return eligible;
    }

    /** 实际分配的随机名额数。 */
    public int sampledCount() {
        return sampled;
    }

    /** 每名有效候选获得的理论份额。 */
    public double fairShare() {
        return eligible == 0 ? 0 : (double) sampled / eligible;
    }

    /** 量化后的临界差额，无随机名额或全选时为空。 */
    public OptionalDouble threshold() {
        return threshold;
    }

    /** 配置的公平份额容差。 */
    public double tolerance() {
        return tolerance;
    }

    /** 高于临界区的人数。 */
    public int priorityCount() {
        return priority;
    }

    /** 临界区内的人数。 */
    public int competitionCount() {
        return competition;
    }

    /** 分配给临界区的名额数。 */
    public int competitionSlots() {
        return threshold.isPresent() ? sampled - priority : 0;
    }

    /** 条件入选概率为 1 的随机名额数，包含全选的情形。 */
    public int determinedCount() {
        return competitionSlots() == competition ? sampled : priority;
    }

    /** 有效随机候选结算后的平均绝对差额。 */
    public double meanAbsoluteDeviation() {
        return meanDeviation;
    }

    /** 有效随机候选结算后的最大绝对差额。 */
    public double maxAbsoluteDeviation() {
        return maxDeviation;
    }

    /** 范围内已知成员及临时新增成员的只读明细。 */
    public Map<K, OpportunityDetail> details() {
        return details;
    }
}
