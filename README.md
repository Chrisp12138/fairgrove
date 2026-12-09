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
    <version>0.1.0</version>
</dependency>
```

要求 Java 11 或更高版本。

## 快速上手

### 1. 纯加权抽样(无状态)

```java
List<Item> items = ...;
List<Item> picked = WeightedSampler.sampleWithoutReplacement(
        items, Item::getWeight, 5);
```

权重小于等于 0 的元素自动跳过。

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

### 3. 必中 / 必不中

```java
Forest<String> forest = Forest.<String>builder()
        .appoint(Set.of("must-check"))
        .exclude(Set.of("skip-this"))
        .build();
```

### 4. 自定义存储

实现 `ForestStore<K>` 接口即可把状态持久化到数据库、Redis 等:

```java
Forest.<String>builder()
        .store(new JdbcForestStore<>(dataSource))
        .build();
```

默认提供 `InMemoryForestStore`。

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
