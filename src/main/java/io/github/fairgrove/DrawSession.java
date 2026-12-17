/**
 * @Author: chenpan
 * @Date: 2026/12/17 11:09
 * @Description: 多阶段抽取会话
 */
package io.github.fairgrove;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 同一轮内逐步选取，提交时对各阶段参与范围的并集更新一次。关闭未提交的会话会丢弃选择。 */
public final class DrawSession<K> implements AutoCloseable {
    private final Forest<K> forest;
    private final long version;
    private final DrawEngine<K> engine;
    private final Set<K> current;
    private final Map<K, Double> balances = new LinkedHashMap<>();
    private final Set<K> selected = new LinkedHashSet<>();
    private final Set<K> appointed = new LinkedHashSet<>();
    private final Set<K> sampled = new LinkedHashSet<>();
    private final Set<K> candidates = new LinkedHashSet<>();
    private int requested;
    private boolean started;
    private List<OpportunityStage<K>> stages;
    private boolean fullPool;
    private boolean closed;

    DrawSession(Forest<K> forest, long version, DrawEngine<K> engine, Set<K> current) {
        this.forest = forest;
        this.version = version;
        this.engine = engine;
        this.current = current;
    }

    /** 在第一个成功阶段前开启机会均衡诊断。 */
    public DrawSession<K> diagnostics() {
        synchronized (forest) {
            checkOpen();
            if (started) {
                throw new IllegalStateException("Enable diagnostics before the first stage");
            }
            stages = new ArrayList<>();
            return this;
        }
    }

    /** 指定尚未选中的条目，遇到未注册或被排除的条目时拒绝该阶段。 */
    public Set<K> select(Iterable<K> keys) {
        synchronized (forest) {
            checkOpen();
            Set<K> scope = DrawRequest.keys(keys);
            if (current != null && !current.containsAll(scope)) {
                throw new IllegalArgumentException("Appointment outside the session scope");
            }
            Set<K> additions = new LinkedHashSet<>(scope);
            additions.removeAll(selected);
            return stage(DrawRequest.<K>of(additions.size()).candidates(scope).appoint(additions)
                    .strict().build(), Math.addExact(requested, additions.size()));
        }
    }

    /** 从指定范围新增最多 count 个条目，自动跳过本轮已选对象。 */
    public Set<K> drawFrom(int count, Iterable<K> keys) {
        synchronized (forest) {
            checkOpen();
            Set<K> group = new LinkedHashSet<>(DrawRequest.keys(keys));
            if (current != null) {
                group.retainAll(current);
            }
            return stage(DrawRequest.<K>of(count).candidates(group).build(), Math.addExact(requested, count));
        }
    }

    /** 将本轮目标数量设为 total，在会话范围内补齐。 */
    public Set<K> fillTo(int total) {
        synchronized (forest) {
            checkOpen();
            if (total < selected.size()) {
                throw new IllegalArgumentException("Target is smaller than the current selection");
            }
            DrawRequest.Builder<K> request = DrawRequest.of(total - selected.size());
            if (current != null) {
                request.candidates(current);
            }
            return stage(request.build(), total);
        }
    }

    private Set<K> stage(DrawRequest<K> request, int nextTarget) {
        DrawResult<K> result = engine.select(request, selected, balances, null, version,
                stages == null ? 0 : stages.size() + 1);
        engine.accrue(request, selected, result, balances);
        started = true;
        if (stages != null) {
            stages.addAll(result.opportunityStages());
        }
        if (request.count > 0 && !fullPool) {
            if (request.candidates == null) {
                fullPool = true;
            } else {
                candidates.addAll(request.candidates);
            }
        }
        selected.addAll(result.selected());
        appointed.addAll(result.appointed());
        sampled.addAll(result.sampled());
        requested = nextTarget;
        return result.selected();
    }

    /** 当前所有阶段已选条目的快照。 */
    public Set<K> selected() {
        synchronized (forest) {
            return Collections.unmodifiableSet(new LinkedHashSet<>(selected));
        }
    }

    /** 校验起始版本并统一提交，发生冲突时应重新开启会话。 */
    public DrawResult<K> commit() {
        synchronized (forest) {
            checkOpen();
            DrawRequest.Builder<K> request = DrawRequest.of(requested);
            if (!fullPool) {
                request.candidates(candidates);
            }
            DrawResult<K> result = new DrawResult<>(requested, appointed, sampled, Collections.emptyMap(),
                    null, version, null, 0, stages == null ? Collections.emptyList() : stages);
            forest.finish(engine, request.build(), result, balances);
            closed = true;
            return result;
        }
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("Session is closed");
        }
        forest.checkVersion(version);
    }

    @Override
    public void close() {
        synchronized (forest) {
            closed = true;
        }
    }
}
