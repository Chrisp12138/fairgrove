/**
 * @Author: chenpan
 * @Date: 2026/12/17 11:07
 * @Description: 森林轮次、配置与条目快照
 */
package io.github.fairgrove;

import io.github.fairgrove.ForestStore.ForestEntry;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 独立的内存快照。键和自定义规则需保持不可变，随机源和存储连接不随快照复制。 */
public final class ForestSnapshot<K> {
    private final Map<K, ForestEntry<K>> entries;
    private final long version;
    private final long round;
    final Forest.Mode mode;
    final ForestRules<K> rules;
    final int cooldown;
    private final double tolerance;
    final Set<K> appoint;
    final Set<K> exclude;

    ForestSnapshot(Map<K, ForestEntry<K>> entries, long version, long round,
                   Forest.Mode mode, ForestRules<K> rules, int cooldown, double tolerance,
                   Set<K> appoint, Set<K> exclude) {
        this.entries = Collections.unmodifiableMap(new LinkedHashMap<>(entries));
        this.version = version;
        this.round = round;
        this.mode = mode;
        this.rules = rules;
        this.cooldown = cooldown;
        this.tolerance = tolerance;
        this.appoint = appoint;
        this.exclude = exclude;
    }

    /** 已登记条目的只读快照。 */
    public Map<K, ForestEntry<K>> entries() {
        return entries;
    }

    /** 已提交轮次。 */
    public long round() {
        return round;
    }

    /** 状态版本，登记和删除也会推进版本。 */
    public long version() {
        return version;
    }

    /** 当前算法模式。 */
    public Forest.Mode mode() {
        return mode;
    }

    /** 显式冷却模式的禁抽轮数。 */
    public int cooldownRounds() {
        return cooldown;
    }

    /** 机会均衡模式的公平份额容差，其他模式返回零。 */
    public double opportunityTolerance() {
        return tolerance;
    }

    /** 全局必中名单。 */
    public Set<K> appointed() {
        return appoint;
    }

    /** 全局排除名单。 */
    public Set<K> excluded() {
        return exclude;
    }
}
