# fairgrove

Weighted random sampling without replacement (WRSWOR) for Java, with a fair-rotation "forest" state machine.

fairgrove 是一个零第三方依赖的 Java 抽样库,核心解决两类问题:

1. **加权随机不放回抽样(WRSWOR)**:按权重抽取 k 个不重复元素,权重越大越容易被抽中。
2. **公平轮转**:在抽样基础上维护每个条目的权重状态——被抽中则"砍伐"(削减权重),未被抽中则"长高"(增长权重),权重归负后进入冷却期不再参与抽样,保证条目在时间维度上被均匀、随机地轮巡。

## 安装

```xml
<dependency>
    <groupId>io.github.chrisp12138</groupId>
    <artifactId>fairgrove</artifactId>
    <version>0.1.1</version>
</dependency>
```

要求 Java 11 或更高版本。

## 快速上手

### 0. 三行上手(推荐)

最常见的"公平轮转"场景,现在只需要三行:

```java
Forest<String> forest = Forest.rotating(2);       // 池子 2 个:抽中冷却约 2 轮
forest.registerAll(List.of("a", "b", "c", "d")); // 批量登记
Set<String> drawn = forest.draw(2);              // 抽 2 个
```

并发场景换一行构造:

```java
ForestApi<String> forest = SynchronizedForest.rotating(2);
```

### 1. 纯加权抽样(无状态)

```java
List<Item> items = ...;
List<Item> picked = WeightedSampler.sampleWithoutReplacement(
        items, Item::getWeight, 5);
```

权重小于等于 0 的元素自动跳过。

**可复现抽样**:传入固定种子的 `Random` 可保证相同输入产生相同结果(适合测试):

```java
List<Item> picked = WeightedSampler.sampleWithoutReplacement(
        items, Item::getWeight, 5, new Random(42));
```

### 2. 公平轮转森林(有状态)

```java
Forest<String> forest = Forest.<String>builder()
        .rules(new ForestRules<String>() {
            @Override
            public double grow(String key, double oldWeight, double newWeight) {
                return oldWeight + 1;   // 未抽中:长高
            }
            @Override
            public double fell(String key, double oldWeight, double newWeight) {
                return oldWeight - 2;   // 抽中:砍伐
            }
        })
        .build();

forest.register("project-a");
forest.register("project-b");

Set<String> drawn = forest.draw(1);   // 抽 1 个并自动更新状态
```

`draw` 返回抽中的条目键,同时内部自动完成两件事:

- 被抽中的条目走 `fell`(砍伐),其余条目走 `grow`(长高);
- 砍伐后权重 ≤ 0 的条目进入冷却期,不再参与后续抽样。

查询当前所有条目权重:

```java
Map<String, Double> weights = forest.weights();   // 只读视图
```

删除条目(业务下线/不再考核):

```java
forest.remove("project-c");
```

### 3. 必中 / 必不中

```java
Forest<String> forest = Forest.<String>builder()
        .appoint(Set.of("must-check"))
        .exclude(Set.of("skip-this"))
        .build();
```

两个约束的行为:

- **必中**(`appoint`):每次 `draw` 都会被抽中;若必中条目已在冷却期(权重 ≤ 0),会被自动恢复到当前森林的最大权重后参与抽中,避免"冷却越砍越负"的死循环。
- **必不中**(`exclude`):永远不参与抽样;若必中与必不中同时包含同一条目,以必不中为准。
- **数量冲突**:必中条目数超过 `draw(k)` 的 `k` 时,按必中名单顺序截断到 `k` 个。

### 按轮次排除 / 候选范围

只需要本次临时排除时,不必修改森林的长期 `exclude` 名单:

```java
Set<String> drawn = forest.drawExcluding(2, Set.of("temporarily-skip"));
```

只在某个分组或标签内抽取时,使用候选范围:

```java
Set<String> candidates = Set.of("in-1", "in-2");
Set<String> drawn = forest.drawFrom(2, candidates, Set.of("in-2"));
```

`drawFrom` 会把候选范围外的条目冻结:这一轮既不参与抽样,也不执行 `grow`;范围内的条目正常抽样并更新状态。

### 从快照重建(重抽 / 临时副本)

重抽、试抽等"不能污染正式状态"的场景,可以基于当前权重快照构建一个独立森林:

```java
Forest<String> copy = Forest.<String>builder()
        .initialWeights(forest.weights())   // 复制当前权重状态
        .rules(ForestRules.rotate(2))
        .build();

Set<String> drawn = copy.draw(1);           // 副本抽取,正式森林不受影响
```

`initialWeights` 与 `ForestStore` 同时使用时,store 加载的条目会覆盖初始权重。

### 4. 自定义存储

实现 `ForestStore<K>` 接口即可把状态持久化到数据库、Redis 等:

```java
Forest.<String>builder()
        .store(new JdbcForestStore<>(dataSource))
        .build();
```

默认提供 `InMemoryForestStore`。

`ForestStore<K>` 的核心方法:

```java
public interface ForestStore<K> {
    List<ForestEntry<K>> loadAll();                 // 构建时加载全部状态
    void saveAll(List<ForestEntry<K>> entries);     // 每次 draw 后全量保存
    default void save(List<ForestEntry<K>> changed); // 增量保存变化条目(默认委托 saveAll)
    default void remove(K key);                     // 移除条目(默认空实现)
}
```

`draw` 默认走 `save` 增量路径:只持久化本轮权重发生变化的条目,实现可覆写 `save` 减少数据库写入量;`register`/`remove` 会同步 `save`/`remove` 保持存储一致。

示例:基于数据库表 `fairgrove_state(key, weight)` 的 JDBC 存储:

```java
public class JdbcForestStore implements ForestStore<String> {
    private final DataSource dataSource;

    public JdbcForestStore(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public List<ForestEntry<String>> loadAll() {
        // SELECT key, weight FROM fairgrove_state
        ...
    }

    @Override
    public void saveAll(List<ForestEntry<String>> entries) {
        // INSERT ... ON DUPLICATE KEY UPDATE weight = VALUES(weight)
        ...
    }
}
```

> 注意:`Forest` 本身非线程安全,并发场景请在业务层加锁,或保证单线程调用 `draw`。

**并发场景:使用 `SynchronizedForest` 包装。**

```java
ForestApi<String> forest = SynchronizedForest.of(
        Forest.<String>builder()
                .rules(...)
                .build());

// 多线程并发调用安全
forest.draw(1);
forest.register("new-item");
forest.remove("old-item");
forest.weights();
```

`SynchronizedForest` 的实现方式:

- **装饰器模式**:持有原 `Forest` 实例,所有公开方法在内部锁上同步,单次 `draw`(抽样 + 状态更新)是原子操作;
- **重复包装幂等**:`of(of(forest))` 返回同一实例;
- **锁范围**:`draw` 从随机抽样到写 store 全程持锁,同一时刻只有一个线程在推进状态;
- **不覆盖的场景**:多个 `Forest`/`SynchronizedForest` 实例共享同一个 `ForestStore` 时,store 实现需自行保证并发安全(如数据库行锁、Redis 原子操作)。

并发测试已验证:8 线程 × 200 次 `draw(2)` 共 3200 次抽取,总抽取数守恒、条目数守恒、单次抽取不超过 k。

### 5. 自定义规则

**预设规则**:内置四组常用模板,直接用,不用写匿名类:

```java
// 1) 轮转:未中 +1,抽中砍 poolSize(最常用,等价于 Forest.rotating(n))
ForestRules<String> r1 = ForestRules.rotate(poolSize);

// 2) 加减:未中 +growth,抽中 +penalty(如 -2)
ForestRules<String> r2 = ForestRules.growFell(1.0, -2.0);

// 3) 比例衰减:未中 +1,抽中保留 30%(权重保持正,不冷却)
ForestRules<String> r3 = ForestRules.proportional(1.0, 0.3);

// 4) Lambda:两个函数搞定自定义规则
ForestRules<String> r4 = ForestRules.of(
        (key, weight) -> weight + 1,
        (key, weight) -> weight - 3);
```

`ForestRules` 的钩子决定权重如何随时间演变:

| 钩子 | 触发时机 | 默认行为 |
|---|---|---|
| `grow(key, oldWeight, suggested)` | 条目未被抽中 | `oldWeight + 1` |
| `fell(key, oldWeight, suggested)` | 条目被抽中 | `oldWeight`(不变) |
| `resolve(key, oldWeight, drawn)` | 兜底入口,一般不用覆写 | 调 `fell` 或 `grow` |

常用规则模板:

```java
// 等概率轮转:每个条目被抽一次后冷却 N 轮
ForestRules<String> rotate = new ForestRules<String>() {
    @Override
    public double grow(String key, double oldWeight, double suggested) {
        return oldWeight + 1;
    }
    @Override
    public double fell(String key, double oldWeight, double suggested) {
        return oldWeight - poolSize;   // 砍到负值,冷却约 poolSize 轮
    }
};

// 比例衰减:被抽中的条目按比例砍,权重越大罚越重,但保持正权重(不冷却)
ForestRules<String> proportional = new ForestRules<String>() {
    @Override
    public double grow(String key, double oldWeight, double suggested) {
        return oldWeight + 1;
    }
    @Override
    public double fell(String key, double oldWeight, double suggested) {
        return oldWeight * 0.3;
    }
};
```

> 冷却语义:权重 ≤ 0 即冷却,冷却期间不参与抽样、权重不再变化,直到必中名单唤醒或业务侧显式调整。

## 算法说明

- **抽样内核**:`WeightedSampler` 实现 Efraimidis–Spirakis 的 **A-Res / A-ExpJ** 算法(2005)。为每个元素生成随机键 `key = U^(1/w)`,取键最大的 k 个。数学上等价于轮盘赌不放回抽样,但只需一次遍历,期望复杂度 O(n)。
- **森林状态机**:`Forest` 在抽样之上维护权重状态,把"树高"显式拆分为权重 + 增长/削减规则 + 冷却阈值,替代隐式的正负判断。

> 命名说明:库内使用中性词(weight / grow / fell / cool),文档保留"森林/树高"比喻以呼应算法起源。

## 测试

```bash
mvn test
```

包含抽样频率卡方级验证、不放回语义、轮转公平性、冷却期与约束行为测试。

## License

Apache License 2.0. 详见 [LICENSE](LICENSE)。
