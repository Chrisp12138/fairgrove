/**
 * @Author: chenpan
 * @Date: 2026/12/9 10:52
 * @Description: 线程安全森林包装器
 */
package io.github.fairgrove;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@link Forest} 的线程安全装饰器。
 *
 * <p>所有公开方法都在内部锁上同步,保证多线程并发调用 {@link #draw}、
 * {@link #register}、{@link #remove} 时的状态一致性。适用于督查抽取等
 * 多接口并发访问同一份考核对象池的场景。
 *
 * <p>用法:
 *
 * <pre>{@code
 * Forest<String> plain = Forest.<String>builder()
 *         .rules(...)
 *         .build();
 * ForestApi<String> forest = SynchronizedForest.of(plain);
 * forest.draw(1);   // 并发安全
 * }</pre>
 *
 * <p>注意:装饰器锁只保护委托调用本身;若多个 {@link Forest} 实例共享
 * 同一个 {@link ForestStore},store 实现需自行保证并发安全。
 *
 * @param <K> 条目键类型
 */
public final class SynchronizedForest<K> implements ForestApi<K> {

    private final ForestApi<K> delegate;
    private final Object lock;

    private SynchronizedForest(ForestApi<K> delegate) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.lock = delegate;
    }

    /**
     * 将已有森林包装为线程安全版本。重复包装返回原实例。
     *
     * @param forest 原森林,可为普通实现或已包装实例
     * @param <K>    条目键类型
     * @return 线程安全的森林实例
     */
    public static <K> SynchronizedForest<K> of(ForestApi<K> forest) {
        if (forest instanceof SynchronizedForest) {
            @SuppressWarnings("unchecked")
            SynchronizedForest<K> synced = (SynchronizedForest<K>) forest;
            return synced;
        }
        return new SynchronizedForest<>(forest);
    }

    /**
     * 最简构造线程安全轮转森林:等价于
     * {@code SynchronizedForest.of(Forest.rotating(poolSize))}。
     *
     * @param poolSize 池子大小(单轮最大抽取数)
     * @param <K>      条目键类型
     * @return 线程安全的轮转森林
     */
    public static <K> SynchronizedForest<K> rotating(int poolSize) {
        if (poolSize <= 0) {
            throw new IllegalArgumentException("poolSize must be positive");
        }
        return SynchronizedForest.of(Forest.rotating(poolSize));
    }

    @Override
    public void register(K key) {
        synchronized (lock) {
            delegate.register(key);
        }
    }

    @Override
    public boolean remove(K key) {
        synchronized (lock) {
            return delegate.remove(key);
        }
    }

    @Override
    public void sync(Iterable<K> keys) {
        synchronized (lock) {
            delegate.sync(keys);
        }
    }

    @Override
    public Set<K> drawFromCurrent(int count, Iterable<K> currentIds) {
        synchronized (lock) {
            return delegate.drawFromCurrent(count, currentIds);
        }
    }

    @Override
    public Set<K> draw(int k) {
        synchronized (lock) {
            return delegate.draw(k);
        }
    }

    @Override
    public Set<K> draw(int k, Set<K> appointIds, Set<K> excludeIds) {
        synchronized (lock) {
            return delegate.draw(k, appointIds, excludeIds);
        }
    }

    @Override
    public Set<K> drawExcluding(int k, Set<K> excludeIds) {
        synchronized (lock) {
            return delegate.drawExcluding(k, excludeIds);
        }
    }

    @Override
    public Set<K> drawFrom(int k, Set<K> candidates, Set<K> excludeIds) {
        synchronized (lock) {
            return delegate.drawFrom(k, candidates, excludeIds);
        }
    }

    @Override
    public Map<K, Double> weights() {
        synchronized (lock) {
            return delegate.weights();
        }
    }

    @Override
    public DrawResult<K> draw(DrawRequest<K> request) {
        synchronized (lock) {
            return delegate.draw(request);
        }
    }

    @Override
    public DrawResult<K> preview(DrawRequest<K> request) {
        synchronized (lock) {
            return delegate.preview(request);
        }
    }

    @Override
    public DrawResult<K> commit(DrawResult<K> preview) {
        synchronized (lock) {
            return delegate.commit(preview);
        }
    }

    @Override
    public ForestSnapshot<K> snapshot() {
        synchronized (lock) {
            return delegate.snapshot();
        }
    }

    @Override
    public DrawSession<K> session() {
        synchronized (lock) {
            return delegate.session();
        }
    }

    @Override
    public DrawSession<K> session(Iterable<K> currentIds) {
        synchronized (lock) {
            return delegate.session(currentIds);
        }
    }

    /**
     * 批量登记条目并保持线程安全。
     *
     * @param keys 条目键集合
     */
    public void registerAll(Iterable<K> keys) {
        synchronized (lock) {
            delegate.registerAll(keys);
        }
    }
}
