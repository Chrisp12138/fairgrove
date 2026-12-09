/**
 * @Author: chenpan
 * @Date: 2026/12/9 9:36
 * @Description: 内存版森林状态存储
 */
package io.github.fairgrove;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于内存 Map 的森林状态存储实现,适用于单机、测试或轻量场景。
 *
 * @param <K> 条目键类型
 */
public class InMemoryForestStore<K> implements ForestStore<K> {

    private final Map<K, ForestStore.ForestEntry<K>> data = new LinkedHashMap<>();

    /**
     * 加载全部条目状态。
     *
     * @return 已存在的条目状态列表
     */
    @Override
    public List<ForestStore.ForestEntry<K>> loadAll() {
        return new ArrayList<>(data.values());
    }

    /**
     * 批量保存条目状态。
     *
     * @param entries 需要保存的条目状态
     */
    @Override
    public void saveAll(List<ForestStore.ForestEntry<K>> entries) {
        for (ForestStore.ForestEntry<K> entry : entries) {
            data.put(entry.getKey(), entry);
        }
    }

    /**
     * 增量保存变化的条目状态。
     *
     * @param entries 发生变化的条目状态
     */
    @Override
    public void save(List<ForestStore.ForestEntry<K>> entries) {
        for (ForestStore.ForestEntry<K> entry : entries) {
            data.put(entry.getKey(), entry);
        }
    }
}
