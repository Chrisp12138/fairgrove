/**
 * @Author: chenpan
 * @Date: 2026/12/17 11:05
 * @Description: 单轮抽取条件
 */
package io.github.fairgrove;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/** 不可变的抽取请求，按输入迭代顺序保留名单。 */
public final class DrawRequest<K> {
    final int count;
    final Set<K> candidates;
    final boolean registerCandidates;
    final Set<K> appoint;
    final Set<K> exclude;
    final boolean strict;
    final boolean diagnostics;

    private DrawRequest(Builder<K> builder) {
        count = builder.count;
        candidates = builder.candidates;
        registerCandidates = builder.registerCandidates;
        appoint = builder.appoint;
        exclude = builder.exclude;
        strict = builder.strict;
        diagnostics = builder.diagnostics;
    }

    /** 创建指定抽取数量的请求构建器。 */
    public static <K> Builder<K> of(int count) {
        return new Builder<>(count);
    }

    static <K> Set<K> keys(Iterable<K> source) {
        Objects.requireNonNull(source, "keys");
        Set<K> copy = new LinkedHashSet<>();
        for (K key : source) {
            if (key == null) {
                throw new IllegalArgumentException("key must not be null");
            }
            copy.add(key);
        }
        return Collections.unmodifiableSet(copy);
    }

    /** 默认抽取全池，允许数量不足。 */
    public static final class Builder<K> {
        private final int count;
        private Set<K> candidates;
        private boolean registerCandidates;
        private Set<K> appoint = Collections.emptySet();
        private Set<K> exclude = Collections.emptySet();
        private boolean strict;
        private boolean diagnostics;

        private Builder(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("count must not be negative");
            }
            this.count = count;
        }

        /** 限定本轮候选范围，空集合表示无人参与。 */
        public Builder<K> candidates(Iterable<K> keys) {
            if (registerCandidates) {
                throw new IllegalArgumentException("Cannot combine candidates and currentCandidates");
            }
            candidates = DrawRequest.keys(keys);
            return this;
        }

        /** 限定实时名单，提交时一并登记新成员，缺席者保留历史。 */
        public Builder<K> currentCandidates(Iterable<K> keys) {
            if (candidates != null && !registerCandidates) {
                throw new IllegalArgumentException("Cannot combine candidates and currentCandidates");
            }
            candidates = DrawRequest.keys(keys);
            registerCandidates = true;
            return this;
        }

        /** 设置本轮必中名单。 */
        public Builder<K> appoint(Iterable<K> keys) {
            appoint = DrawRequest.keys(keys);
            return this;
        }

        /** 设置本轮排除名单。 */
        public Builder<K> exclude(Iterable<K> keys) {
            exclude = DrawRequest.keys(keys);
            return this;
        }

        /** 遇到未知键、约束冲突或数量不足时拒绝整轮。 */
        public Builder<K> strict() {
            strict = true;
            return this;
        }

        /** 记录每个已登记对象的处理原因，并在机会均衡模式下提供阶段诊断。 */
        public Builder<K> diagnostics() {
            diagnostics = true;
            return this;
        }

        /** 固化本轮条件。 */
        public DrawRequest<K> build() {
            return new DrawRequest<>(this);
        }
    }
}
