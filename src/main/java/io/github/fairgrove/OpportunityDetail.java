/**
 * @Author: chenpan
 * @Date: 2026/12/17 18:17
 * @Description: 机会均衡单个成员的阶段诊断
 */
package io.github.fairgrove;

/** 一个成员在本阶段的条件概率与结算结果。 */
public final class OpportunityDetail {
    /** 无临界值时用 ALL_SELECTED 或 NO_SLOTS 表示有效候选。 */
    public enum Category {
        PRIORITY, COMPETITION, LOW_PRIORITY, NOT_PARTICIPATING, ALL_SELECTED, NO_SLOTS
    }

    private final double before;
    private final double share;
    private final double probability;
    private final boolean selected;
    private final Category category;
    private final double after;

    OpportunityDetail(double before, double share, double probability, boolean selected, Category category) {
        this.before = before;
        this.share = share;
        this.probability = probability;
        this.selected = selected;
        this.category = category;
        this.after = OpportunitySampler.settle(before, share, selected);
    }

    /** 该阶段开始时的公平差额。 */
    public double balanceBefore() {
        return before;
    }

    /** 该成员获得的理论份额，未参与随机抽取时为零。 */
    public double fairShare() {
        return share;
    }

    /** 给定阶段开始状态时，本阶段新增入选的概率。 */
    public double probability() {
        return probability;
    }

    /** 本阶段是否新增入选，包含指定入选。 */
    public boolean selected() {
        return selected;
    }

    /** 该成员在本阶段的随机竞争类别。 */
    public Category category() {
        return category;
    }

    /** 本阶段结算后的公平差额。 */
    public double balanceAfter() {
        return after;
    }

    @Override
    public String toString() {
        return "OpportunityDetail{before=" + before + ", share=" + share + ", probability=" + probability
                + ", selected=" + selected + ", category=" + category + ", after=" + after + "}";
    }
}
