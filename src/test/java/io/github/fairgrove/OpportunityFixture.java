package io.github.fairgrove;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntToDoubleFunction;

final class OpportunityFixture implements ForestStore<Integer> {
    private final int size;
    private final IntToDoubleFunction initial;
    int changed;

    OpportunityFixture(int size, IntToDoubleFunction initial) {
        this.size = size;
        this.initial = initial;
    }

    @Override
    public List<ForestEntry<Integer>> loadAll() {
        List<ForestEntry<Integer>> entries = new ArrayList<>(size);
        for (int key = 0; key < size; key++) {
            entries.add(new ForestEntry<>(key, 1, 0, 0, initial.applyAsDouble(key)));
        }
        return entries;
    }

    @Override
    public void saveAll(List<ForestEntry<Integer>> changes) {
        changed += changes.size();
    }
}
