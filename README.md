# FairGrove

[![CI](https://github.com/Chrisp12138/fairgrove/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Chrisp12138/fairgrove/actions/workflows/ci.yml)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.chrisp12138/fairgrove)](https://central.sonatype.com/artifact/io.github.chrisp12138/fairgrove)
[![License Apache-2.0](https://img.shields.io/badge/License-Apache--2.0-blue.svg)](LICENSE)

A lightweight Java library for weighted sampling, fair rotation, and stateful random selection.

FairGrove 用于从一组对象中抽取不重复的成员，并在多轮抽取之间保存状态。适合轮值排班、专家抽取、质量抽检和任务分配。支持 Java 11 及以上版本，无第三方运行时依赖。

从 `0.3.0` 开始，动态抽取可选[公平容差与诊断](#公平容差与诊断)，默认仍按差额排名抽取，兼容 `0.2.0` 的零容差用法。从 `0.1.1` 升级时请先阅读[迁移说明](#从-011-迁移)。

## 目录

- [快速开始](#快速开始) · [Maven 安装](#maven-安装) · [如何选择算法](#如何选择算法)
- [一轮抽取](#一轮抽取) · [动态名单与同步](#动态名单与同步) · [多阶段抽取](#多阶段抽取)
- [预抽、重抽与确认](#预抽重抽与确认) · [快照和自定义规则](#快照和自定义规则) · [并发和持久化](#并发和持久化)
- [公平容差与诊断](#公平容差与诊断) · [临界区抽样](#临界区抽样) · [容差实验](#容差实验) · [抽取性能](#抽取性能)
- [算法对比](#算法对比) · [抽取图解](#抽取图解) · [数学原理](#数学原理) · [可复现仿真实验](#可复现仿真实验)
- [从 0.1.1 迁移](#从-011-迁移) · [开发与验证](#开发与验证)

## 快速开始

有 6 名成员，每轮随机选 2 人，希望所有人轮到一次后才开始下一轮覆盖。创建一次森林，连续调用同一个实例。

```java
import io.github.fairgrove.Forest;
import java.util.List;

public class DutyRoster {
    public static void main(String[] args) {
        Forest<String> forest = Forest.balanced(List.of("A", "B", "C", "D", "E", "F"));
        for (int round = 1; round <= 3; round++) {
            System.out.println(forest.draw(2));
        }
    }
}
```

一种可能的输出如下。每次运行的组合可以不同，三轮合起来正好覆盖 6 人。

```text
[A, D]
[B, F]
[C, E]
```

反复新建森林会丢失历史。需要跨请求共享时请查看[并发和持久化](#并发和持久化)。

## Maven 安装

在使用方的 `pom.xml` 中加入以下 Maven Central 依赖。

```xml
<dependency>
    <groupId>io.github.chrisp12138</groupId>
    <artifactId>fairgrove</artifactId>
    <version>0.3.0</version>
</dependency>
```

后续片段各自独立，可放在方法内运行，使用 `import io.github.fairgrove.*;` 和 `import java.util.*;`。

## 如何选择算法

**固定名单优先用 `balanced`，名单经常变化且希望按实际参与机会分配时优先用 `opportunityBalanced`。** 如果业务要求明确的禁抽轮数，使用 `cooldown`。完整的[选型流程](#选型流程)与[算法对比](#算法对比)见后文。

| 我需要 | 入口 | 多轮行为 |
|---|---|---|
| 每轮等概率随机 | `Forest.random(ids)` | 允许连续入选，权重不变 |
| 优先照顾入选次数最少的成员 | `Forest.balanced(ids)` | 先按次数从低到高选，同次数内随机 |
| 新成员无需补齐加入前的历史 | `Forest.opportunityBalanced(ids)` | 只对有资格参加的随机阶段计算差额 |
| 让差额接近的候选人也有机会入选 | `Forest.opportunityBalanced(ids, 0.05)` | 临界值上下各 0.05 份内等概率竞争 |
| 尽量减少近期重复，仍保留随机性 | `Forest.adaptive(ids)` | 命中权重减半，未命中加 1 |
| 命中后明确跳过 3 个参与轮次 | `Forest.cooldown(ids, 3)` | 独立冷却计数，名额不足时允许少抽 |
| 自定义奖惩或沿用旧规则 | `Forest.builder().rules(...).build()` | 按 `ForestRules` 更新权重 |
| 只按已有权重抽取一次 | `WeightedSampler.sampleWithoutReplacement(...)` | 无状态，不保存历史 |

**均衡保证有适用条件。** 固定候选池、初始次数相同、所有成员始终可选、无指定或排除时，`balanced` 在每轮结束后保证最大与最小累计入选次数之差不超过 1。每轮数量可以不同。若中途增删、限制候选或强制指定，系统仍会优先选择本轮可选对象中累计次数较少的成员，全池差值可能超过 1。新登记对象从 0 次开始。

**冷却只计算参与轮次。** `cooldown(ids, 2)` 中，某对象第 1 轮命中，若此后每轮都参与，第 2、3 轮跳过，第 4 轮恢复。范围外或被排除的轮次不计入冷却。默认模式下，即使所有参与者都在冷却，提交一次正数请求也会推进冷却。严格模式失败不会推进冷却。

### 只做一次加权抽样

```java
Map<String, Double> weights = Map.of("A", 1.0, "B", 3.0, "C", 0.0);
List<String> selected = WeightedSampler.sampleWithoutReplacement(
        List.of("A", "B", "C"), weights::get, 1, new Random(42));
System.out.println(selected);
```

此例只抽 1 个，A 和 B 的入选概率分别是 25% 和 75%。请传入有限权重，非正权重跳过。抽取多个对象时，每次从剩余对象中按权重选择。输入为列表时按位置不放回，值相同的两个位置仍可同时入选。按业务 ID 去重可使用 `Forest`。

抽样器使用 A-Res 的指数随机键，为每个有效位置生成排序分数，保留最优的 k 项。权重函数对每个输入位置最多调用一次。最坏时间复杂度为 O(n log(k + 1))，辅助空间为 O(k)。有效项不超过 k 时按原顺序返回全部有效项，不消耗随机数。固定种子复现还需要相同的输入顺序、状态和调用序列，不保证跨版本的随机序列相同。

## 一轮抽取

简单调用返回 `Set<K>`，每次调用都会独立结算一次。以下示例依次执行四轮。

```java
Forest<String> forest = Forest.balanced(List.of("A", "B", "C", "D"));
Set<String> everyone = forest.draw(2);
Set<String> withoutA = forest.drawExcluding(2, Set.of("A"));
Set<String> group = forest.drawFrom(1, Set.of("A", "B"));
Set<String> withB = forest.draw(2, Set.of("B"), Set.of("C"));
```

`draw(count, appoint, exclude)` 的后两个参数依次为必中、排除。`drawFrom(count, candidates, exclude)` 的后两个参数依次为候选范围、排除。多个条件同时使用时推荐请求对象。

### 指定、排除和诊断

```java
Forest<String> forest = Forest.<String>builder()
        .balanced()
        .appoint(Set.of("D"))
        .build();
forest.registerAll(List.of("A", "B", "C", "D"));

DrawRequest<String> request = DrawRequest.<String>of(3)
        .candidates(List.of("A", "B", "C"))
        .appoint(List.of("A"))
        .exclude(Set.of("C"))
        .diagnostics()
        .build();

DrawResult<String> result = forest.draw(request);
System.out.println(result.selected());
System.out.println(result.shortfall());
System.out.println(result.reasons());
```

结果为 A、B，缺额为 1。A 被指定，B 随机入选，C 被排除，D 虽然是全局必中，但不在本轮候选范围内，其状态保持不变。

规则按下列顺序执行。

1. 从已登记对象中确定候选。省略 `candidates` 表示全池，传空集合表示无人参与。
2. 去除全局和本轮排除对象。范围外与被排除的对象都不更新权重、次数或冷却。
3. 先处理全局必中，再处理本轮必中。按各自迭代顺序去重，每个入选对象占用一个名额。需要稳定顺序时用 `List` 或 `LinkedHashSet`。
4. 有效必中可以跳过冷却。固定冷却模式会重新开始计时。加权模式的非正权重先恢复到参与池的最大正权重，无正权重时用 1，再执行命中规则。
5. 从可选的剩余对象中抽样，最多补足计划数量。零名额或无参与对象时不推进轮次。

| 条件 | 默认行为 | 请求加上 `.strict()` |
|---|---|---|
| 普通候选、指定或排除名单含未知键（实时名单中的新键视作已知） | 忽略 | 抛出 `IllegalArgumentException` |
| 本轮指定对象在范围外或被排除 | 忽略该指定 | 抛出 `IllegalArgumentException` |
| 全局必中在本轮范围外或被排除 | 本轮忽略 | 本轮忽略 |
| 有效必中数超过名额 | 按顺序截断 | 抛出 `IllegalArgumentException` |
| 可选对象不足 | 返回实际数量 | 抛出 `IllegalArgumentException` |

严格模式校验失败时不写存储，不改变权重、次数、轮次或版本。请求数量不能为负。旧版整型重载对非正数量仍返回空集合。

`DrawResult` 的集合均为只读快照。

| 方法 | 含义 |
|---|---|
| `selected()`、`selectedCount()` | 全部入选键与实际数量 |
| `appointed()`、`sampled()` | 指定入选和随机入选两个不相交的集合 |
| `requestedCount()`、`shortfall()`、`isComplete()` | 计划数、缺额和是否抽满 |
| `reasons()` | 开启 `.diagnostics()` 后，返回全部登记键的处理原因。默认返回空映射 |
| `opportunityStages()` | 机会均衡开启诊断后，普通请求返回一个阶段，会话返回各成功阶段。其他情况返回空列表 |

诊断区分 `APPOINTED`、`SAMPLED`、`OUT_OF_SCOPE`、`EXCLUDED`、`COOLDOWN`、`NON_POSITIVE_WEIGHT`、`APPOINTMENT_LIMIT`、`NOT_SELECTED`。诊断需要遍历全池并额外保存每个对象的原因，大池按需开启。

## 公平容差与诊断

若名单每天变化，成员的差额通常很少恰好相同。默认的 `opportunityBalanced(ids)` 会优先补足差额，下一轮的名单可能完全由历史决定。希望给差额相近的成员留出随机机会时，只需多传一个数。

```java
List<String> ids = List.of("A", "B", "C", "D", "E");
Forest<String> forest = Forest.opportunityBalanced(ids, 0.05);
Set<String> today = forest.drawFromCurrent(2, ids);
Set<String> tomorrow = forest.drawFromCurrent(2, List.of("A", "B", "C", "E", "F"));
```

容差 $\varepsilon$ 的单位是一次入选的份额。`0.05` 表示从最后一个名额的临界差额向两侧各放宽 0.05 份，不能解读为增加 5 个百分点的概率。各候选人仍按实际参与机会累计份额。

| 容差 | 适合先试的场景 | 调整依据 |
|---:|---|---|
| `0`（默认） | 优先补足机会差额 | 严格按差额排名，同级才随机 |
| `0.025` | 公平优先的任务分配 | 只放宽非常接近的排名 |
| `0.05` | 动态排班、轮换抽查 | 同时观察完全确定轮次和期末偏差 |
| `0.10` | 希望更多成员参与竞争的巡查 | 检查最大绝对偏差能否接受 |
| `0.20` | 可接受较大短期偏差的分配 | 结合重复率和最长连中复核 |

容差须为有限非负数。构建器支持 `.opportunityBalanced(0.05)`，切换到其他模式或调用无参 `.opportunityBalanced()` 会清零容差。请求的 `.strict()` 只控制名单和名额校验，能与任意容差一起使用。若要求每名有效候选人本轮等概率，直接用 `Forest.random(ids)`。容差模式仍可能出现完全确定的轮次。

### 单轮诊断

```java
Forest<String> forest = Forest.<String>builder()
        .opportunityBalanced(0.05)
        .random(new Random(42))
        .store(new InMemoryForestStore<>())
        .build();
DrawRequest<String> request = DrawRequest.<String>of(3)
        .currentCandidates(List.of("A", "B", "C", "D", "E", "F"))
        .appoint(List.of("A"))
        .exclude(List.of("F"))
        .diagnostics()
        .build();
DrawResult<String> result = forest.draw(request);
OpportunityStage<String> stage = result.opportunityStages().get(0);
System.out.println(stage.fairShare());
System.out.println(stage.determinedCount());
System.out.println(stage.details().get("B"));
```

本例 A 指定入选、F 被排除。B 至 E 起始差额均为零，4 人竞争 2 个名额，每人理论份额和条件入选概率均为 0.5，确定的随机名额数为 0。历史差额不同时，这两个数可能相差很大，见[临界区抽样](#临界区抽样)。

| 阶段读取方法 | 统计口径 |
|---|---|
| `stageIndex()` | 从 1 开始的执行序号 |
| `eligibleCount()`、`sampledCount()`、`fairShare()` | 有效随机人数 $N$、实际随机名额 $R$、理论份额 $R/N$。空池取 0 |
| `threshold()`、`tolerance()` | 量化后的临界值（`OptionalDouble`）和配置容差。无随机名额或全选时临界值为空 |
| `priorityCount()`、`competitionCount()`、`competitionSlots()` | 优先人数、临界区人数、分给临界区的名额。无临界值时三者为 0 |
| `determinedCount()` | 概率为 1 的随机名额数。含临界区全部入选及全员入选，不含指定者 |
| `meanAbsoluteDeviation()`、`maxAbsoluteDeviation()` | 本阶段有效随机候选在结算后的平均、最大绝对差额。无人时均为 0 |
| `details()` | 以成员键索引的只读明细。仅保存阶段范围内已登记和临时新增的成员 |

`OpportunityDetail` 用 `balanceBefore()`、`fairShare()`、`probability()`、`selected()`、`balanceAfter()` 分别给出阶段前差额、理论份额、条件入选概率、本阶段是否新增入选和结算后差额。`category()` 标出随机抽取类别。

- `PRIORITY`、`COMPETITION`、`LOW_PRIORITY` 对应临界区上方、区内、下方。
- `ALL_SELECTED`、`NO_SLOTS` 表示全部可选者入选或随机名额为零，差额保持原值。
- `NOT_PARTICIPATING` 表示没有参与本阶段的随机分配。指定入选者概率为 1，被排除、先前已选或权重非正且未被指定者概率为 0。这些成员本阶段份额均为 0。

### 多阶段诊断

```java
List<String> ids = List.of("A", "B", "C", "D", "E", "F");
Forest<String> forest = Forest.opportunityBalanced(ids, 0.05);
try (DrawSession<String> session = forest.session(ids).diagnostics()) {
    session.select(List.of("A"));
    session.drawFrom(1, List.of("A", "B", "C"));
    session.drawFrom(1, List.of("B", "C", "D"));
    session.fillTo(4);
    DrawResult<String> result = session.commit();
    for (OpportunityStage<String> stage : result.opportunityStages()) {
        System.out.println(stage.stageIndex() + "  " + stage.fairShare());
        System.out.println(stage.details());
    }
}
```

本例产生 4 个阶段。第二阶段未中的成员带着 +0.5 份进入第三阶段，已选者在后续阶段的新增入选概率为 0。应在首个成功阶段前开启 `diagnostics()`，之后开启会抛出 `IllegalStateException`。每次成功调用都会记录一个阶段，包括没有剩余名额的 `fillTo`。会话保留空的 `reasons()`，逐阶段查看 `details()`。

诊断不额外消耗随机数。`preview(request)` 提供预计结算，`commit(preview)` 复用选择。诊断明细仅随只读结果返回，不写入持久层。未开启时不会构建逐成员明细。

## 动态名单与同步

每轮从业务系统取得当前名单，复用同一个森林。以巡检为例，暂时停业的门店应当保留原先的抽取历史，新开门店只从开业后参与。

```java
Forest<String> forest = Forest.opportunityBalanced(List.of("A", "B", "C"));
Set<String> day1 = forest.drawFromCurrent(1, List.of("A", "B", "C"));
Set<String> day2 = forest.drawFromCurrent(1, List.of("A", "C", "D"));
Set<String> day3 = forest.drawFromCurrent(1, List.of("A", "B", "C", "D"));
double balance = forest.snapshot().entries().get("B").getOpportunityBalance();
System.out.println(balance);
```

第二天 D 首次登记，差额从 0 开始。B 第二天不累积份额，第三天继续使用第一天结算后的差额。所有按键抽取的接口均按键去重。

| 操作 | 新键 | 本轮缺席的旧键 | 结算抽取 |
|---|---|---|---|
| `registerAll(ids)` | 登记 | 保留 | 否 |
| `drawFrom(k, ids)` | 忽略 | 冻结 | 是 |
| `drawFromCurrent(k, ids)` | 提交时登记 | 冻结 | 是 |
| `sync(ids)` | 登记 | **永久删除历史** | 否 |
| `remove(id)` | 不登记 | 只删除指定键 | 否 |

**只把完整的成员名册交给 `sync`。** 传入空集合会清空整个森林。传入某个班次或标签的名单会删除其他成员。重新登记的成员按新成员处理。名单不变时版本和轮次都不变，名单改变只推进版本。

```java
Forest<String> forest = Forest.opportunityBalanced(List.of("A", "B", "C"));
forest.draw(1);
forest.sync(List.of("A", "C", "D"));
System.out.println(forest.weights().keySet());
```

需要同时指定、排除和预抽时，使用 `currentCandidates`。它与 `candidates` 互斥。前者临时接纳新键，后者只允许已登记键参与。动态登记适用于所有模式。

```java
Forest<String> forest = Forest.<String>builder()
        .opportunityBalanced()
        .random(new Random(42))
        .store(new InMemoryForestStore<>())
        .build();

DrawRequest<String> request = DrawRequest.<String>of(2)
        .currentCandidates(List.of("A", "B", "C", "D"))
        .appoint(List.of("A"))
        .exclude(List.of("D"))
        .strict()
        .build();
DrawResult<String> preview = forest.preview(request);
System.out.println(forest.weights().size());
forest.commit(preview);
System.out.println(forest.weights().size());
```

两次输出分别为 0 和 4。A 占一个名额，D 被排除，B、C 各获得半个随机份额。随机入选者的差额为 −0.5，另一人为 +0.5，A 和 D 的差额仍为 0。所有新键与抽取结果一起保存。零名额请求不登记新键。正数请求下若所有对象均被排除，默认模式会登记新键，轮次保持不变。预抽取消、严格校验失败或版本冲突均不保留临时登记。

### 限定多阶段抽取范围

```java
Forest<String> forest = Forest.opportunityBalanced(List.of("A", "B", "OUT"));
try (DrawSession<String> session = forest.session(List.of("A", "B", "C", "D"))) {
    session.select(List.of("A"));
    session.drawFrom(1, List.of("A", "B", "C", "OUT"));
    session.drawFrom(1, List.of("B", "C", "D"));
    session.fillTo(5);
    DrawResult<String> result = session.commit();
    System.out.println(result.shortfall());
}
```

本轮至多抽出 4 人，输出缺额 1。`OUT` 不会被补入。`session(currentIds)` 固定会话范围，各组先与范围求交集。`select` 指定越界对象时该阶段失败。`fillTo` 也遵守会话范围。提交正数请求时，实时名单中的新键一并登记。关闭未提交会话会丢弃新键和临时差额。

机会均衡按阶段计算，已选成员退出后续阶段。前一阶段未中的成员会带着新增份额进入下一阶段。若某成员之后被指定，之前已获得的份额保留。其他算法按各阶段参与范围的并集结算一次。整个会话只提交一次正式状态。

## 预抽、重抽与确认

需要人工确认时使用 `preview`。可连续预抽，最后只提交确认的那一份。以下示例将首批对象排除后重抽。

```java
Forest<String> forest = Forest.balanced(List.of("A", "B", "C", "D"));
DrawResult<String> first = forest.preview(DrawRequest.<String>of(2).build());
DrawResult<String> replacement = forest.preview(DrawRequest.<String>of(2)
        .exclude(first.selected())
        .strict()
        .build());

forest.commit(replacement);
System.out.println(forest.snapshot().round());
```

输出为 1。预抽会消耗随机数，但不修改正式条目、轮次、版本或存储。放弃结果即可取消预抽。确认时直接应用已选名单，不会重新随机。

- `commit` 仅接受同一实例的预抽结果。普通 `draw` 已经提交，不能再次确认。
- 登记新对象、删除对象或提交有效轮次后，旧版本结果失效。遇到 `ConcurrentModificationException` 应基于最新状态重新预抽。
- 已正式提交的抽取不会因后续重抽自动撤销。需要撤销流程时应在确认前预抽，或使用独立快照分支。

## 多阶段抽取

以下示例采用不限定范围的 `session()`。一次业务抽取包含指定成员、分组选择和补齐时，用会话避免每个阶段都更新一次权重。

```java
Forest<String> forest = Forest.adaptive(List.of("A", "B", "C", "D", "E", "F"));
try (DrawSession<String> session = forest.session()) {
    session.select(List.of("A"));
    session.drawFrom(1, Set.of("A", "B", "C"));
    session.drawFrom(1, Set.of("B", "C", "D"));
    session.fillTo(4);
    DrawResult<String> result = session.commit();
    System.out.println(result.selected());
}
```

- `select` 指定尚未选择的成员，未知或被排除的对象会导致该阶段失败。
- `drawFrom(n, keys)` 尝试**新增** n 个对象。不同阶段自动去重。业务侧可通过 `session.selected()` 计算重叠标签还差几人。
- `fillTo(total)` 将本轮目标改为总数 total，缺额从全池补齐。目标不能小于已经选择的数量。
- 普通模式在提交时对各阶段范围的并集更新一次，机会均衡按阶段累计差额。无范围会话有实际补齐请求时范围扩展到全池。全局必中在各阶段自己的候选范围和名额内生效。
- 关闭未提交的会话会放弃选择。会话不长期持锁，其他操作改变版本会使会话失效。业务层负责标签配额、先后顺序及可行性判断。

## 快照和自定义规则

```java
Forest<String> forest = Forest.cooldown(List.of("A", "B", "C"), 2);
forest.draw(1);
ForestSnapshot<String> snapshot = forest.snapshot();
Forest<String> copy = Forest.restore(snapshot);
copy.draw(1);
System.out.println(snapshot.entries());
System.out.println(forest.snapshot().round());
```

`snapshot()` 保存条目、算法模式、冷却配置、机会容差（`opportunityTolerance()`）、全局名单、轮次和状态版本。条目可读取 `getWeight()`、`getSelectionCount()`（均衡模式）、`getRemainingCooldown()`（固定冷却模式）和 `getOpportunityBalance()`（机会均衡模式）。`weights()` 只返回权重，单独复制它会丢失次数、冷却和机会差额。

快照用于进程内恢复，恢复后使用独立状态和新随机源，不复制存储连接或随机数进度。键和规则对象按引用保留，应使用不可变键和无副作用的规则。自定义规则可通过 `Forest.restore(snapshot, rules)` 重新绑定。

```java
Forest<String> forest = Forest.<String>builder()
        .initialWeights(Map.of("A", 3.0, "B", 1.0))
        .rules(ForestRules.proportional(1.0, 0.3))
        .random(new Random(42))
        .build();
forest.draw(1);
System.out.println(forest.weights());
```

- `Forest.builder()` 保留默认加权规则，未中加 1，命中权重不变。也可选 `.uniform()`、`.balanced()`、`.adaptive()`、`.cooldown(n)`。最后一次设置模式或 `.rules(...)` 生效。
- `ForestRules.growFell(growth, penalty)` 采用加法，`ForestRules.proportional(growth, keepRatio)` 命中时保留一定比例，`ForestRules.of(grow, fell)` 支持自定义函数。
- `Forest.rotating(n)` 等价于 `ForestRules.rotate(n)` 的加权轮转。命中扣 n，未中加 1。非正权重每个参与轮次抽取前恢复 1，恢复后未入选不重复增长。n 是扣减值，不能用它指定精确冷却时间。
- 自定义规则的非正权重默认保持冻结。需要自动恢复时覆写 `recover`。上下文规则 `ForestRules.ContextAware` 可读取本轮计划数、范围内未排除的对象数和最大正权重。`RotationRules.proportionalToDrawCount(growth)` 根据本轮抽取比例调整扣减。

## 并发和持久化

`Forest` 适合单线程或调用方自行同步。多线程共享同一实例时，所有调用统一通过 `SynchronizedForest` 包装器。

```java
InMemoryForestStore<String> store = new InMemoryForestStore<>();
ForestApi<String> forest = SynchronizedForest.of(
        Forest.<String>builder().balanced().store(store).build());
forest.registerAll(List.of("A", "B", "C"));
forest.draw(1);
Forest<String> reopened = Forest.<String>builder().balanced().store(store).build();
System.out.println(reopened.snapshot().round());
```

默认状态仅在当前对象内保存。`InMemoryForestStore` 支持同一进程内共享存储，示例中的 `reopened` 读到第 1 轮。重启恢复需要实现持久化存储，重建时使用相同模式、规则和全局配置。

| 存储接口 | 实现要求 |
|---|---|
| `ForestStore` | `loadAll` 读取条目，`save` 增量写入，默认委托 `saveAll`，按键更新或插入。需要删除时实现 `remove`。适合单写入者 |
| `ForestStore.Versioned` | `loadState` 一致地读取版本、轮次和条目。`compareAndSet` 仅在版本匹配时原子写入变更、删除项及下一轮次，并将版本加 1。即使条目未变化也要提交有效轮次 |

使用 `sync` 批量删除时，内存森林可以直接执行。外接存储须实现 `ForestStore.Versioned`，普通存储遇到需要删除的名单同步会在写入任何新增键之前抛出 `UnsupportedOperationException`。只新增的同步仍支持普通存储。

均衡或冷却模式需要持久化对应的计数和冷却字段。机会均衡模式还需保存有限的双精度差额 `opportunityBalance`。普通存储不恢复轮次和版本。多个实例共享写入应使用版本化存储，在数据库事务或等价的原子操作中完成检查和写入。版本不匹配时返回 `false`，调用方收到 `ConcurrentModificationException` 后重新加载并重试。写入失败时本地状态不会提前推进，外部存储自身需要保证写入原子性。

从 `0.2.0` 升级无需修改 `ForestEntry`、`ForestStore` 或数据库列。`Forest.restore(snapshot)` 继承原容差。用外部存储重建时，调用方须再次设置 `.opportunityBalanced(容差)`，无参时默认为 0。

## 算法对比

### 选型流程

```mermaid
flowchart TD
  Start{必须跳过固定轮数吗} -->|是| Cool[Cooldown]
  Start -->|否| Weight{有明确业务权重吗}
  Weight -->|是| State{需要跨轮更新权重吗}
  State -->|否| W[WeightedSampler]
  State -->|是| Rules[ForestRules 或 ContextAware]
  Weight -->|否| Guarantee{要求固定池严格轮转吗}
  Guarantee -->|是| B[Balanced]
  Guarantee -->|否| Dynamic{需要按实际参与机会均衡吗}
  Dynamic -->|名单变化且需要均衡| O[OpportunityBalanced]
  Dynamic -->|否| History{需要抑制近期重复吗}
  History -->|否| R[Random]
  History -->|是| Penalty{希望直接指定扣减值吗}
  Penalty -->|否| A[Adaptive]
  Penalty -->|是| T[Rotating]
```

### 功能对比

| 模式 | 随机性 | 权重作用 | 主要跨轮状态 | 冷却方式 | 名单变化时的行为 |
|---|---|---|---|---|---|
| Random | 等概率 | 正值仅作准入 | 无个体历史影响 | 无 | 每轮重新等概率 |
| Weighted | 按权重 | 正权重决定概率 | 无状态 | 无 | 由本次输入决定 |
| Adaptive | 按权重 | 动态衰减与增长 | 当前权重 | 软性抑制 | 缺席者冻结，新人从 1 开始 |
| Balanced | 同次数随机 | 正值仅作准入 | 累计命中数 | 无 | 新人从 0 开始，可能连续追赶 |
| OpportunityBalanced | 默认同差额随机，可放宽至临界区 | 正值仅作准入 | 随机份额差额 | 无 | 缺席不记账，新人无需追赶 |
| Cooldown | 可选者等概率 | 正值仅作准入 | 剩余禁抽轮数 | 硬性禁抽，必中例外 | 缺席时暂停倒计时 |
| Rotating | 按权重 | 固定扣减 | 权重 | 非正时逐轮恢复 | 扣减值不随池大小变化 |
| ContextAware Rotation | 按权重 | 根据本轮规模扣减 | 权重 | 非正时逐轮恢复 | 重新计算当轮扣减值 |

### 数学保证对比

| 模式 | 能够保证的性质 | 适用条件和边界 |
|---|---|---|
| Random | 每个大小相同的子集等可能 | 仅看可随机抽取的集合，多轮允许连续命中 |
| Weighted | 与按剩余权重逐次抽取的无序集合分布一致 | 正有限权重，最终入选概率通常不与权重成正比 |
| Adaptive | 命中削减权重，未中增长 | 降低近期重复的倾向，无确定的最长等待时间 |
| Balanced | 累计次数极差至多 1 | 固定池、初始次数相同、全员可选、无指定，每轮一次全池抽取 |
| OpportunityBalanced | 每阶段差额守恒，零容差最小化单阶段平方偏差 | 实数运算下成立。动态约束下不保证全体次数极差或最长等待时间 |
| Cooldown | 随机命中后跳过接下来的 L 个参与轮次 | 指定可跳过冷却，名额可能不足 |
| Rotating | 有限的非正权重按固定步长恢复 | 参与期间生效。没有固定的命中间隔 |
| ContextAware Rotation | 扣减量随本轮计划比例增大而不增 | 成长步长固定时成立。不能据此推导完整覆盖周期 |

### 复杂度对比

设 $M$ 为已登记人数，$n$ 为本阶段扫描的候选数，$k$ 为本阶段目标数，$h=\min(n,k)$，$T=n\log(h+1)$（$k>0$）。假设键的哈希查找、规则回调均为常数时间。表内列出抽样和本轮结算，名单构造、诊断及存储 I/O 单独考虑。

| 模式 | 抽样最坏时间 | 抽样堆空间 | 正式状态空间 | 本轮结算时间 | 待写条目上界 |
|---|---|---|---|---|---|
| Random | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | 0 |
| WeightedSampler | $O(T)$ | $O(h)$ | 无 | 无 | 0 |
| Adaptive | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | $n$ |
| Balanced | $O(T)$ | $O(h)$ | $O(M)$ | 抽出时 $O(h)$，空结果最坏 $O(n)$ | $h$ |
| OpportunityBalanced | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | $n$ |
| Cooldown | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | $n$ |
| Rotating | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | $n$ |
| ContextAware Rotation | $O(T)$ | $O(h)$ | $O(M)$ | $O(n)$ | $n$ |

- 请求会复制显式提供的候选、指定和排除名单，按名单长度计时和占用空间。还需扫描全局与本轮必中名单。全池抽取可以直接遍历登记键。
- 表中待写条目不含新增登记。动态名单额外暂存新键，版本化存储即使条目未变也会记录有效轮次。全量同步需要比较两份名册，时间和辅助空间为 $O(M+n)$。
- 机会均衡单轮直接生成增量，提交前最多保留 $O(n)$ 项。会话暂存范围并集、已选集合和各阶段累计差额，时间按阶段相加。阶段诊断的额外空间与记录的各阶段范围人数之和成正比，范围重叠会重复记录。普通请求的 `reasons()` 另需 $O(M)$ 空间。

### 业务选型对比

| 业务目标 | 推荐方案 | 需要留意 |
|---|---|---|
| 固定名单轮值、周期覆盖 | `Forest.balanced(ids)` | 每轮重建实例会丢失次数 |
| 动态排班、门店抽查 | `Forest.opportunityBalanced(ids)` 配合 `drawFromCurrent` | 先确定哪些人真正有机会参与 |
| 动态抽查且需解释入选机会 | `Forest.opportunityBalanced(ids, 0.05)` 和 `diagnostics()` | 检查概率在 0 和 1 之间的人数以及偏差变化 |
| 专家抽取、回避名单 | `random` 配合 `exclude` 和 `strict` | 需要固定回避期时改用 `cooldown` |
| 风险分级质量抽检 | `WeightedSampler` | 业务权重与多名额入选概率含义不同 |
| 任务分配、内容曝光 | `adaptive` | 希望减少重复且保留概率波动时使用 |
| 既有扣减规则迁移 | `rotating` 或 `RotationRules.proportionalToDrawCount` | 先明确扣减值是否应随本轮规模变化 |
| 指定成员、分组配额与补齐 | `session(currentIds)` | 同一对象在不同组中的配额归属由调用方计算 |

## 数学原理

以下推导默认键互异、权重有限，采用理想连续随机数和实数运算。令 $C$ 为完成范围限制、排除、必中分配、去重和模式准入后的随机候选集合，$n=|C|$，$k$ 为剩余随机名额，$r=\min(k,n)$。当 $n=0$ 或 $r=0$ 时跳过随机抽样。以下例子均不额外指定成员，另有说明的除外。

### 1. Random 等概率无放回抽样

对 $n$ 个可选者赋相同权重。每个对象产生独立同分布的连续随机键，取最小的 $r$ 个。由排列对称性，任意大小为 $r$ 的子集 $S$ 都有相同的概率。

$$
P(S)=\frac{1}{\binom{n}{r}},\qquad
P(i\in S)=\frac{\binom{n-1}{r-1}}{\binom{n}{r}}=\frac{r}{n}.
$$

如果有 $m$ 人属于一个指定组，本轮该组入选人数 $X$ 服从超几何分布。

$$
P(X=x)=\frac{\binom{m}{x}\binom{n-m}{r-x}}{\binom{n}{r}}.
$$

每轮不改变个体权重。固定池下连续两轮独立抽取 $r$ 人，上轮每个入选者再次入选的概率为 $r/n$，预期交集大小为 $r^2/n$。至少有一人重复的概率为

$$
1-\frac{\binom{n-r}{r}}{\binom{n}{r}}.
$$

当可选人数不足时组合数按 0 计算。例如 6 选 2，单人本轮入选概率为 1/3，两轮至少重复一人的概率为 3/5。每轮公平并不限制个人连续入选或长时间未入选。

### 2. Weighted 指数竞争与 A-Res

目标是依次按**剩余权重**抽取，每次移除已选位置。对正权重 $w_i$ 独立生成 $U_i\sim \mathrm{Uniform}(0,1)$，令

$$
T_i=-\frac{\ln U_i}{w_i}.
$$

因为 $P(T_i>t)=P(U_i<e^{-w_i t})=e^{-w_i t}$（$t\geq 0$），所以 $T_i$ 服从速率为 $w_i$ 的指数分布。令 $W=\sum_j w_j$。第一个到达者为 $i$ 的概率为

$$
P(T_i=\min_j T_j)=\int_0^\infty w_i e^{-w_i t}
\prod_{j\ne i}e^{-w_j t}\,dt=\frac{w_i}{W}.
$$

利用指数分布的无记忆性，第一个到达者移除后，剩余对象从相同起点重新竞争，速率不变。于是取最小的 $r$ 个到达时间就得到目标分布。A-Res 原始随机键 $U_i^{1/w_i}=e^{-T_i}$ 越大越优。实现比较 $\ln T_i=\ln(-\ln U_i)-\ln w_i$，用最大堆保留最小的 $r$ 项，避免直接计算幂。返回集合的迭代顺序不代表到达顺序。

**三个对象的算例。** A、B、C 权重分别为 1、2、3，抽两个。A 可能第一个到达，或者排在 B、C 之后第二个到达。

$$
P(A\text{ 入选})=\frac16+\frac26\frac14+\frac36\frac13
=\frac5{12}\ne 2\cdot\frac16.
$$

这里 $w_i/W$ 只描述第一个位置。多名额最终入选概率通常不能写成 $rw_i/W$。抽样器不保存权重的跨轮变化，后续轮次需要调用方提供权重。

### 3. Adaptive 自适应权重

目标是降低近期重复的概率，同时让历史和随机性共同影响结果。对本轮正常参与且权重为正的对象，用上述加权抽样选取，然后更新

$$
w_i'=\begin{cases}
\alpha w_i & i\text{ 入选},\\
w_i+\beta & i\text{ 未入选}.
\end{cases}
$$

`adaptive` 采用 $\alpha=0.5,\ \beta=1$。连续入选 $s$ 次后权重为 $\alpha^s w_i$，连续未中 $s$ 次后权重为 $w_i+s\beta$。内置模式将衰减后的值限制在最小正 `double` 以上，避免浮点下溢导致永久失去资格。

例如两个对象初始权重均为 1，首轮 A 入选后权重变为 0.5 和 2，下一轮只抽 1 个时 A 的概率为 20%。A 仍可能连中。该规则没有确定的次数差或覆盖期限。若要更改系数，可使用 `ForestRules.proportional(growth, keepRatio)`。

### 4. Balanced 累计次数均衡

令 $a_i$ 为累计入选次数。按 $a_i$ 从小到大选取，只有相同次数的对象才随机竞争。命中后 $a_i\leftarrow a_i+1$，指定入选也计入次数。

**固定池保证。** 假设初始次数相等，每轮所有人都有资格、不指定、不分组。每轮结束后有

$$
\max_i a_i-\min_i a_i\leq 1.
$$

归纳证明如下。初始极差为 0。假设一轮开始时所有次数为 $m$ 或 $m+1$，其中 $b$ 人为 $m$。若 $r\leq b$，只会从低层选择，结束后所有次数仍为 $m$ 或 $m+1$。若 $r>b$，低层全部升至 $m+1$，余下名额使部分高层升至 $m+2$。两种情况下极差都至多为 1，因此每轮数量变化也不影响结论。

例如 6 人每轮选 2 人，3 轮必定全覆盖。若 A、B、C 已各入选 10 次，此时新增 D 并每轮只选 1 人，D 从 0 开始，会连续入选 10 次。若成员只应承担加入后的份额，建议使用下一个模式。

### 5. OpportunityBalanced 按参与机会均衡

把一次普通抽取视为一个阶段，或把一次会话分为多个阶段。第 $t$ 阶段的 $C_t$ 排除本阶段指定者、必不中者、之前阶段已选者、范围外成员和非正权重对象。令 $N_t=|C_t|$，$K_t$ 为分配必中后的随机名额，$R_t=\min(K_t,N_t)$。公平份额基准为

$$
p_t=\begin{cases}R_t/N_t & N_t>0,\\0 & N_t=0.\end{cases}
$$

令 $S_t$ 为本阶段的随机入选集合。成员 $i$ 在前 $t$ 个阶段累计的理论份额、实际随机入选次数和公平差额为

$$
E_i(t)=\sum_{\tau=1}^{t}\mathbf{1}_{i\in C_\tau}p_\tau,\qquad
A_i(t)=\sum_{\tau=1}^{t}\mathbf{1}_{i\in S_\tau},\qquad
D_i(t)=E_i(t)-A_i(t).
$$

每个新成员从 $D_i=0$ 起步。本阶段每名随机候选人都增加相同份额，因此可以按结算前差额决定优先级。容差只影响名单选择，所有容差都按同一公式更新未量化的 `double` 差额。

$$
D_i(t)=D_i(t-1)+
\begin{cases}
p_t-1 & i\in S_t,\\
p_t & i\in C_t\setminus S_t,\\
0 & i\notin C_t.
\end{cases}
$$

#### 临界区抽样

省略阶段下标。$N=0$ 或 $R=0$ 时跳过抽样，$R=N>0$ 时全员入选。三种情况都不改变差额。其余情况下，将差额从高到低记为 $D_{(1)}\ge\cdots\ge D_{(N)}$，取第 $R$ 高的差额 $\theta=D_{(R)}$。给定容差 $\varepsilon\ge 0$，将随机候选分成三组。

$$
\begin{aligned}
H &= \{i\in C:D_i>\theta+\varepsilon\},\\
M &= \{i\in C:|D_i-\theta|\le\varepsilon\},\\
L &= \{i\in C:D_i<\theta-\varepsilon\}.
\end{aligned}
$$

$H$ 全部入选，$L$ 暂不入选。临界区 $M$ 包含上下边界，共有 $b=|M|$ 人，分配 $s=R-|H|$ 个名额。由于第 $R$ 名落在区内，$1\le s\le b$。从 $M$ 中均匀无放回抽取 $s$ 人，再与 $H$ 合并。

$$
S=H\cup\operatorname{UniformSample}(M,s),\qquad
P(i\in S\mid C,D,R,\varepsilon)=
\begin{cases}
1 & i\in H,\\
s/b & i\in M,\\
0 & i\in L.
\end{cases}
$$

当 $s=b$ 时，即使有临界区，整份结果也已确定。若 $s<b$，每个竞争者出现在 $\binom{b-1}{s-1}$ 个等可能子集中，所以条件概率为 $s/b$。**理论份额 $p=R/N$ 用于记账，条件概率描述在本阶段状态下实际入选的机会。** 指定名额占用总名额，指定者本阶段不获得随机份额。

![临界差额为 0.60，容差 0.05，A 和 B 优先入选，C、D、E 竞争最后一个名额](docs/opportunity-tolerance.svg)

图中 7 人的理论份额均为 $3/7$。若最后一个名额由 D 获得，D 的差额变为 $0.58+3/7-1\approx0.00857$，未中的 C 变为 $0.60+3/7\approx1.02857$。零容差时同一组数据会选 A、B、C，三个名额全部确定。

**实现与成本。** 零容差沿用 `0.2.0` 的 `WeightedSampler` 和原随机数调用顺序。非零容差第一遍统计有效人数，用容量至多 $R$ 的堆求临界值。所有优先入选者均在堆内，因而可以直接确定剩余名额。第二遍收集优先者并对临界区做蓄水池抽样。前 $s$ 人先入池，此后第 $q$ 人均匀生成一个从 0 到 $q-1$ 的整数，小于 $s$ 时替换对应位置。按 $q$ 归纳，每个大小为 $s$ 的子集始终等可能。

有效候选的抽样最坏耗时为 $O(N\log(R+1))$（$R>0$），另计扫描不合格成员的时间。抽样辅助空间 $O(R)$，无需全量排序。普通抽取直接生成变更条目，会话才保留跨阶段的临时差额。全选时保留输入顺序，不消耗抽样随机数。

**数值约定。** 排名沿用 `Math.round(-D * 1e9)`，数值越小越优先。容差按同一刻度量化，边界比较做饱和保护。极端外部初值超过 `long` 可表示的刻度范围（绝对差额约 $9.22\times10^9$）会饱和，可能出现额外平局。持久化仍使用原始有限差额。诊断不额外抽样。

#### 单阶段最优性与误差

给定同一阶段的候选集、初始差额和名额，令 $x_i=\mathbf 1_{i\in S}$。因为 $x_i^2=x_i$ 且 $\sum_i x_i=R$，结算后的平方偏差和可以展开为

$$
\begin{aligned}
J(S)&=\sum_{i\in C}(D_i+p-x_i)^2\\
&=\sum_{i\in C}(D_i+p)^2+(1-2p)R-2\sum_{i\in C}D_i x_i.
\end{aligned}
$$

前两项对所有可行集合相同。因此最小化 $J$ 等价于最大化入选者差额之和。零容差在理想实数模型中选取最大的 $R$ 项，是单阶段最优解 $S^*$。相同差额之间的替换不改变目标值。

容差抽样与严格最优解都包含 $H$ 且不含 $L$。若两者各有 $j$ 个独有成员，将严格解中被换出的成员和容差解中新选的成员一一配对。每对都在同一个宽度为 $2\varepsilon$ 的临界区内，因此

$$
0\le J(S)-J(S^*)=2\sum_{(a,b)}(D_a-D_b)
\le\boxed{4j\varepsilon}.
$$

这个界比较**相同阶段开始状态**下的两种决策。若区间端点与排序经过量化，真实差额上的界还会有微小舍入误差。忽略浮点乘法误差且刻度未饱和时，每个差额和容差的舍入误差至多半个刻度，因此每对的损失上界至多再加 $4\times10^{-9}$。后续候选范围、已选对象和差额都可能不同，不能把单阶段界直接当作长期偏差保证。

**差额守恒。** 无论容差和竞争结果如何，每个非空阶段都恰好分配 $R_t$ 个随机名额，差额增量之和为

$$
\sum_{i\in C_t}\Delta D_i=N_t\frac{R_t}{N_t}-R_t=0.
$$

因此缺席冻结、从 0 新增成员都保持原有差额总和。删除一个差额非零的成员会改变剩余成员的总和。有限精度计算可能留下微小残差。动态池的守恒性质不能推出任意成员组合下的全局次数差上界。

**与 Balanced 的关系。** 零容差、初始差额相同、固定池全员可选、无指定且每轮只抽一次时，每个人的 $E_i$ 相等。选择最大 $D_i$ 等价于选择最小 $A_i$，因而享有相同的固定池均衡保证。若前三人已经各抽 10 次且各自差额为 0，此时新成员加入也从 0 开始。下一轮 4 选 1，每个人的入选概率都是 1/4。入选者差额为 −0.75，其余为 +0.25。

#### 抽取图解

零容差且初始差额均为 0。第一阶段从 A、B 中抽 1 人，第二阶段从 A、B、C 中再抽 1 人，已选者自动排除。

![机会均衡抽取流程。第一阶段平局选中 A，第二阶段排除 A 后 B 的差额高于 C，优先选中 B](docs/opportunity-balanced.svg)

每阶段两名候选人各加 0.5 份，入选者再减 1。第二阶段 A 的差额冻结，B 的差额从 +0.5 回到 0，三人差额之和仍为 0。

同一成员可以在尚未入选的多个阶段分别获得份额。改变分组顺序会改变各阶段有效候选集合。所有差额只在会话最终提交时写入一次。

### 6. Cooldown 固定冷却

令 $c_i$ 是目前剩余的禁抽轮数，$L$ 为冷却配置。只有 $c_i=0$ 且正权重的对象可参与等概率随机选择。对参与池中的对象按以下方式结算。

$$
c_i'=\begin{cases}
L & i\text{ 入选},\\
\max(0,c_i-1) & i\text{ 未入选}.
\end{cases}
$$

缺席者保持原值。必中可越过冷却并重新开始计时。无指定时，同一成员相邻两次随机命中的参与轮次编号至少相差 $L+1$。

在从零冷却开始的固定池内，若每轮要求抽满 $K$ 人，全员正权重、无排除、无指定，则持续抽满的充要条件是

$$
N\geq K(L+1).
$$

任意连续 $L+1$ 轮必须选出互不重复的 $K(L+1)$ 人，因此条件必要。反过来，任一轮开始时最多有 $KL$ 人处于冷却，至少还剩 $K$ 人可选，故条件充分。

例如 10 人每轮抽 4 人、冷却 2 轮，持续抽满需要 12 人。默认模式从初始状态依次抽出 4、4、2 人并重复。严格模式在第 3 轮失败，冷却不会自动推进，原样反复重试不能消除缺额。

### 7. Rotating 固定扣减的加权轮转

设 $w$ 为参与前权重，$d>0$ 为命中扣减值。抽取前非正权重恢复 1，得到 $v=w+\mathbf{1}_{w\leq0}$。仅 $v>0$ 可随机入选。未指定时本轮结束后的权重为

$$
w'=\begin{cases}
v-d & \text{入选},\\
w+1 & \text{未入选}.
\end{cases}
$$

已经在抽取前恢复过的对象，未中时不再重复增长。若命中后的值为 $x\leq0$，满足 $x+j>0$ 的最小正整数 $j$ 为 $\lfloor -x\rfloor+1$，这就是下一次恢复随机资格的参与轮次偏移。若 $x>0$，下一次参与时仍然有资格。

例如 `rotating(3)` 中初始权重 1 命中后为 −2，接下来抽取前先后恢复为 −1、0、1，第三次参与时恢复资格。若原权重为 5，命中后仍为 2。扣减量相同，实际等待轮数会不同。

### 8. ContextAware Rotation 按比例扣减

`RotationRules.proportionalToDrawCount(growth)` 使用本轮上下文。设 $P$ 为候选范围内未被排除的已登记对象数（包含非正权重与指定对象），$q$ 为本轮计划数量，$g>0$ 为增长值。这里使用整轮参数，与随机阶段的 $N_t,R_t$ 含义不同。

$$
d=\max\left(0,\left\lceil\frac{P}{\max(1,q)}\right\rceil-1\right),
\qquad v=w+g\mathbf{1}_{w\leq0}.
$$

正常随机抽取使用恢复后的正权重 $v$。命中后 $w'=v+g-d$，未中后 $w'=w+g$。若使用必中唤醒，上述两种轮转规则按前文的唤醒规则替换仍为非正的 $v$。

例如 $P=100,q=10,g=1$ 时 $d=9$，权重 1 的对象命中后变为 −7。若池子缩到 30 人，其他参数不变，扣减值降至 2，权重 1 命中后变为 0。此公式根据计划比例调整扣减幅度，不能保证每个周期完整覆盖，也不能替代固定冷却。

## 可复现仿真实验

在仓库根目录运行测试。输出包括 Markdown 表格、新人入选次数和三种权重的实测频率。

```shell
mvn -B -Dtest=AlgorithmSimulationTest test
```

[仿真源码](src/test/java/io/github/fairgrove/AlgorithmSimulationTest.java) 使用 JUnit 5。每组运行 30 个种子（1 至 30），对象编号从 0 开始，保持输入顺序。抽样随机源与日程随机源分离，后者使用种子 10001 至 10030，便于各算法共享相同的候选日程。下表来自本分支在 JDK 21 上以 Java 11 为目标编译后的实测。统计量保留有限小数，显示 0.00 不一定代表数学上的零。

### 实验设计

| 场景 | 名单、轮次与目标 |
|---|---|
| FIXED | 100 人，1,000 轮，每轮抽 10 人 |
| JOIN | 前 30 轮 3 人，每轮 1 人，第 31 轮加入第 4 人，继续抽 10 轮 |
| RETURN | 20 人，每轮 2 人。编号 0 至 4 在第 41 至 140 轮缺席，第 141 轮返回，至第 160 轮结束 |
| CHURN | 100 人，500 轮。每轮洗牌后取 30 至 80 人参与，抽 10 人 |
| VARIABLE | 100 人，500 轮。每轮目标在 1 至 10 中等概率产生 |
| WEIGHTED | 3 个对象，权重 1、3、6，独立抽取 10,000 轮，每轮 1 个 |
| STAGES | 20 人，200 轮。每轮指定编号 0，分别从 0 至 9、5 至 14 各新增 2 人，再补至 6 人 |
| SHORTAGE | 10 人，300 轮，每轮目标 4 人，命中后冷却 2 轮 |

`Opportunity` 代表零容差的 `OpportunityBalanced`。`Cooldown` 取 2，`Rotating` 扣 9，`Context` 使用增长值 1。所有按轮变化的名单均通过动态接口传入，始终复用同一轮转状态。WEIGHTED 使用无状态抽样器。

### 指标口径

先在每个种子内独立计算指标，再对 30 次运行取算术平均。表中最大值类指标也是每次运行的最大值再取平均。

- **实抽/计划、完成率**为每组的累计数量和完成百分比。变动名额场景的分子、分母都取跨种子平均，完成率单独按各组的比值取平均。
- **覆盖率**以互不重叠的 10 轮为一个周期，用周期内至少入选一次的不同对象数除以该周期出现过的不同候选数，再对周期取平均。
- **首次全覆盖**记录从实验开始到所有实验成员都至少入选一次的轮数，包含中途加入的成员。若部分运行未完成，显示达到全覆盖的运行数。
- **极差、σ**分别为累计入选次数的最大值减最小值、总体标准差 $\sqrt{\sum_i(a_i-\bar a)^2/M}$。统计包括必中，缺席轮次不给成员增加次数。
- **重复率**为相邻轮次入选集合交集的累计人数除以第 2 轮起的累计实抽数。**连中**为任一成员最长连续入选轮数，缺席打断连续记录。STAGES 的固定指定对象每轮都在场，所以该项为 200。
- **平均偏差、最大偏差**用独立计数器计算每个成员期末累计份额与随机入选次数的绝对差，再取成员均值和最大值。普通场景以该阶段实抽随机数除以提供的随机候选数作为统一参考，包含因算法内部冷却而暂时不可选的成员。STAGES 扣除指定与先前已选对象后逐阶段计算。WEIGHTED 按 10%、30%、60% 累计份额。不同名额、轮数和目标的场景应分开比较。

### 实测结果

| 场景 | 算法 | 实抽/计划 | 完成% | 覆盖% | 首次全覆盖 | 极差 | σ | 重复% | 连中 | 平均偏差 | 最大偏差 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| FIXED | Random | 10000.0/10000.0 | 100.00 | 65.18 | 51.17 | 47.90 | 9.43 | 10.00 | 4.73 | 7.473 | 25.967 |
| FIXED | Adaptive | 10000.0/10000.0 | 100.00 | 72.38 | 30.97 | 22.50 | 4.65 | 5.96 | 3.23 | 3.713 | 12.233 |
| FIXED | Balanced | 10000.0/10000.0 | 100.00 | 100.00 | 10.00 | 0.00 | 0.00 | 0.98 | 2.00 | 0.000 | 0.000 |
| FIXED | Opportunity | 10000.0/10000.0 | 100.00 | 100.00 | 10.00 | 0.00 | 0.00 | 0.98 | 2.00 | 0.000 | 0.000 |
| FIXED | Cooldown | 10000.0/10000.0 | 100.00 | 72.51 | 39.10 | 38.27 | 7.52 | 0.00 | 1.00 | 6.013 | 20.933 |
| FIXED | Rotating | 10000.0/10000.0 | 100.00 | 83.69 | 13.90 | 2.07 | 0.50 | 2.65 | 2.77 | 0.254 | 1.067 |
| FIXED | Context | 10000.0/10000.0 | 100.00 | 68.23 | 16.47 | 11.07 | 2.19 | 8.49 | 4.40 | 1.721 | 6.000 |
| JOIN | Random | 40.0/40.0 | 100.00 | 97.85 | 29/30 runs | 13.07 | 4.96 | 30.77 | 3.97 | 1.967 | 3.433 |
| JOIN | Adaptive | 40.0/40.0 | 100.00 | 100.00 | 33.20 | 11.73 | 4.61 | 19.06 | 2.50 | 0.950 | 1.533 |
| JOIN | Balanced | 40.0/40.0 | 100.00 | 81.25 | 31.00 | 0.00 | 0.00 | 30.94 | 10.00 | 3.750 | 7.500 |
| JOIN | Opportunity | 40.0/40.0 | 100.00 | 100.00 | 32.43 | 10.43 | 4.31 | 9.74 | 2.00 | 0.500 | 0.500 |
| RETURN | Random | 320.0/320.0 | 100.00 | 71.89 | 49.80 | 23.97 | 6.99 | 11.98 | 3.47 | 3.063 | 8.578 |
| RETURN | Adaptive | 320.0/320.0 | 100.00 | 80.72 | 21.47 | 19.00 | 6.07 | 6.79 | 2.53 | 1.627 | 4.744 |
| RETURN | Balanced | 320.0/320.0 | 100.00 | 88.51 | 10.00 | 6.00 | 2.35 | 3.54 | 2.00 | 3.000 | 6.000 |
| RETURN | Opportunity | 320.0/320.0 | 100.00 | 95.86 | 10.00 | 14.00 | 5.79 | 1.46 | 2.00 | 0.333 | 0.667 |
| CHURN | Random | 5000.0/5000.0 | 100.00 | 65.22 | 46.73 | 33.50 | 6.68 | 9.95 | 4.33 | 5.026 | 16.996 |
| CHURN | Adaptive | 5000.0/5000.0 | 100.00 | 71.77 | 32.37 | 19.50 | 3.78 | 6.16 | 3.30 | 2.486 | 8.424 |
| CHURN | Balanced | 5000.0/5000.0 | 100.00 | 90.54 | 13.07 | 2.00 | 0.33 | 1.66 | 2.10 | 1.764 | 5.969 |
| CHURN | Opportunity | 5000.0/5000.0 | 100.00 | 87.45 | 13.73 | 11.07 | 2.21 | 0.00 | 1.00 | 0.252 | 0.544 |
| VARIABLE | Random | 2754.6/2754.6 | 100.00 | 43.21 | 89.10 | 25.63 | 5.06 | 5.57 | 3.47 | 4.002 | 13.944 |
| VARIABLE | Adaptive | 2754.6/2754.6 | 100.00 | 46.67 | 57.97 | 14.03 | 2.71 | 3.29 | 2.77 | 2.149 | 7.815 |
| VARIABLE | Balanced | 2754.6/2754.6 | 100.00 | 52.25 | 18.97 | 0.97 | 0.37 | 0.34 | 2.00 | 0.305 | 0.734 |
| VARIABLE | Opportunity | 2754.6/2754.6 | 100.00 | 52.25 | 18.97 | 0.97 | 0.37 | 0.34 | 2.00 | 0.305 | 0.734 |
| WEIGHTED | Weighted | 10000.0/10000.0 | 100.00 | 87.39 | 7.30 | 5008.90 | 2058.80 | 45.93 | 17.00 | 40.111 | 60.167 |
| STAGES | Random | 1200.0/1200.0 | 100.00 | 85.38 | 36.80 | 190.80 | 41.96 | 44.50 | 200.00 | 5.046 | 16.166 |
| STAGES | Adaptive | 1200.0/1200.0 | 100.00 | 95.36 | 16.37 | 178.13 | 36.55 | 32.27 | 200.00 | 8.855 | 21.831 |
| STAGES | Balanced | 1200.0/1200.0 | 100.00 | 100.00 | 6.63 | 161.00 | 33.00 | 22.78 | 200.00 | 16.297 | 33.981 |
| STAGES | Opportunity | 1200.0/1200.0 | 100.00 | 91.18 | 12.60 | 187.00 | 41.53 | 18.82 | 200.00 | 0.269 | 0.590 |
| SHORTAGE | Cooldown | 1000.0/1200.0 | 83.33 | 100.00 | 3.00 | 0.00 | 0.00 | 0.00 | 1.00 | 0.000 | 0.000 |

### 如何读这些结果

- **固定池**中两种均衡算法在第 10 轮首次全覆盖，累计次数极差为 0。仍有约 0.98% 的相邻重复，因为一个轮转周期末尾入选的人也可能在下个周期开始时入选。要求相邻两轮绝不重复时应考虑固定冷却。
- **新增成员**只参与最后 10 轮，理论公平份额是 2.5 次。Random、Adaptive、Balanced、Opportunity 实测平均分别为 2.433、2.233、10.000、2.567 次。Balanced 的全员累计次数完全相同，新人的实际负担却超过了加入后的公平份额。
- **持续变化**时 Balanced 的累计次数极差较小（2.00 对 11.07），Opportunity 的平均绝对偏差较小（0.252 对 1.764）。前者适合比较累计工作量，后者适合按实际出勤比较分配。某次仿真没有连中，并不构成长期保证。
- **加权抽样**共抽取 300,000 次，三个位置的实测频率分别为 9.959%、29.993%、60.048%。这些值可以直接与单名额的理论概率比较。
- **重叠分组**中的指定者不参与随机份额计算。仅看总次数或最长连中会被固定指定者影响，应结合阶段偏差判断。**冷却容量不足**时完成率只有 83.33%，即使每个人的累计次数完全相同，也不能说明任务已经抽满。

### 容差实验

**动态名单中，容差 0.05 将完全确定轮次从 98.83% 降至 8.39%。** 在 CHURN 的 30 组共 15,000 轮中，六档容差均抽满。与零容差相比，0.05 的期末平均绝对差额增加约 0.9%，平均最大绝对差额增加约 6.3%。不过仍有 66.31% 的随机名额在抽取前已确定，不能把“这一轮有随机性”解读为“所有人都有机会”。

| CHURN 验收指标 | 零容差 | 容差 0.05 | 本实验目标 |
|---|---:|---:|---:|
| 完成率 | 100% | 100% | 100% |
| 完全确定轮次占比 | 98.83% | 8.39% | ≤ 15% |
| 期末 MAE | 0.25193 | 0.25418 | 相对增幅 ≤ 5% |
| 期末 MaxAE | 0.54439 | 0.57851 | 相对增幅 ≤ 10% |

这些阈值仅用于此处的 CHURN 日程。容差提高到 0.10 时，完全确定轮次进一步降至 0.93%，但 MaxAE 增至 0.62832。调参时建议用实际出勤日程同时观察随机性和偏差。

```shell
mvn -B -Dtest=OpportunitySimulationTest test
```

[容差仿真](src/test/java/io/github/fairgrove/OpportunitySimulationTest.java) 复用上面的日程与种子，每组均通过正式的 `draw` 或 `DrawSession` 执行。CLOSE 额外设置 100 名成员的初始差额为 $(i-49.5)\times10^{-4}$，编号 $i=0,\ldots,99$，每轮抽 10 人，共 500 轮。期末差额由独立计数器累计，含初始差额，并与快照核对。

- **全确定**要求一轮的所有随机阶段都无需随机决定入选集合。**确定名额**是条件概率为 1 的随机名额除以实际分配的随机名额。两项均不把指定者当作随机入选者。
- **竞争人次**统计每轮 $0<P_i<1$ 的成员人次，多阶段分别计数。**竞争%** 用竞争总人次除以有效随机候选总人次。临界区全选时，区内成员不计入竞争人次。
- **熵**以 bit 计。每阶段的条件结果熵为 $\log_2\binom{b}{s}$，没有竞争时为 0。按实际路径逐阶段相加后取轮均值。多阶段统计保留选择顺序，不能直接视为最终无序名单的熵。
- **MAE、MaxAE、重复、连中**沿用前表口径。**J、ΔJ** 分别是有随机名额的阶段结算平方偏差和、相对于同一初始状态严格最优解的增量，均按阶段取平均。仅测试中的对照计算对差额全排序。

| 场景 | ε | 完成% | 全确定% | 确定名额% | 竞争人次 | 竞争% | 熵 bit | MAE | MaxAE | J | ΔJ | 重复% | 连中 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| CHURN | 0.000 | 100.00 | 98.83 | 99.32 | 0.23 | 0.42 | 0.146 | 0.25193 | 0.54439 | 4.74071 | 0.00000 | 0.00 | 1.00 |
| CHURN | 0.025 | 100.00 | 27.46 | 82.23 | 3.29 | 5.97 | 1.958 | 0.25211 | 0.55330 | 4.76589 | 0.02512 | 0.00 | 1.00 |
| CHURN | 0.050 | 100.00 | 8.39 | 66.31 | 6.24 | 11.35 | 4.181 | 0.25418 | 0.57851 | 4.85460 | 0.11283 | 0.00 | 1.00 |
| CHURN | 0.100 | 100.00 | 0.93 | 47.23 | 10.78 | 19.60 | 8.163 | 0.26044 | 0.62832 | 5.17502 | 0.42943 | 0.00 | 1.03 |
| CHURN | 0.200 | 100.00 | 0.01 | 29.98 | 17.05 | 31.01 | 13.700 | 0.28042 | 0.72596 | 6.23099 | 1.40592 | 0.06 | 2.00 |
| CHURN | 0.300 | 100.00 | 0.01 | 21.56 | 21.67 | 39.39 | 17.390 | 0.30615 | 0.84036 | 7.67657 | 2.61300 | 0.75 | 2.00 |

<details>
<summary>查看其余六个场景的全部容差结果</summary>

| 场景 | ε | 完成% | 全确定% | 确定名额% | 竞争人次 | 竞争% | 熵 bit | MAE | MaxAE | J | ΔJ | 重复% | 连中 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| FIXED | 0.000 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.98 | 2.00 |
| FIXED | 0.025 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.99 | 2.00 |
| FIXED | 0.050 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.99 | 2.00 |
| FIXED | 0.100 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.99 | 2.00 |
| FIXED | 0.200 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.99 | 2.00 |
| FIXED | 0.300 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00000 | 0.00000 | 16.50000 | 0.00000 | 0.99 | 2.00 |
| JOIN | 0.000 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 9.74 | 2.00 |
| JOIN | 0.025 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 10.43 | 2.00 |
| JOIN | 0.050 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 10.43 | 2.00 |
| JOIN | 0.100 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 10.43 | 2.00 |
| JOIN | 0.200 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 10.43 | 2.00 |
| JOIN | 0.300 | 100.00 | 30.00 | 30.00 | 1.88 | 57.69 | 0.965 | 0.50000 | 0.50000 | 0.50208 | 0.00000 | 10.43 | 2.00 |
| RETURN | 0.000 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.46 | 2.00 |
| RETURN | 0.025 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.40 | 2.00 |
| RETURN | 0.050 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.40 | 2.00 |
| RETURN | 0.100 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.40 | 2.00 |
| RETURN | 0.200 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.40 | 2.00 |
| RETURN | 0.300 | 100.00 | 7.50 | 10.31 | 9.22 | 54.63 | 4.554 | 0.33333 | 0.66667 | 2.69583 | 0.00000 | 1.40 | 2.00 |
| VARIABLE | 0.000 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.34 | 2.00 |
| VARIABLE | 0.025 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.42 | 2.00 |
| VARIABLE | 0.050 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.42 | 2.00 |
| VARIABLE | 0.100 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.42 | 2.00 |
| VARIABLE | 0.200 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.42 | 2.00 |
| VARIABLE | 0.300 | 100.00 | 0.91 | 3.98 | 55.04 | 55.04 | 19.893 | 0.30490 | 0.73433 | 16.66753 | 0.00000 | 0.42 | 2.00 |
| STAGES | 0.000 | 100.00 | 32.70 | 79.78 | 2.51 | 7.62 | 1.284 | 0.26933 | 0.59037 | 1.22233 | 0.00000 | 18.82 | 200.00 |
| STAGES | 0.025 | 100.00 | 22.13 | 74.10 | 3.28 | 9.97 | 1.675 | 0.26394 | 0.61778 | 1.21675 | 0.00163 | 18.90 | 200.00 |
| STAGES | 0.050 | 100.00 | 14.35 | 66.94 | 4.16 | 12.64 | 2.135 | 0.29648 | 0.60944 | 1.23216 | 0.00800 | 19.04 | 200.00 |
| STAGES | 0.100 | 100.00 | 3.68 | 48.71 | 6.42 | 19.50 | 3.390 | 0.30494 | 0.63574 | 1.23014 | 0.04724 | 18.75 | 200.00 |
| STAGES | 0.200 | 100.00 | 0.40 | 29.41 | 9.77 | 29.70 | 5.252 | 0.31237 | 0.66852 | 1.35796 | 0.16158 | 20.04 | 200.00 |
| STAGES | 0.300 | 100.00 | 0.07 | 20.07 | 12.24 | 37.19 | 6.555 | 0.33533 | 0.71574 | 1.55281 | 0.28667 | 22.46 | 200.00 |
| CLOSE | 0.000 | 100.00 | 100.00 | 100.00 | 0.00 | 0.00 | 0.000 | 0.00250 | 0.00495 | 16.33583 | 0.00000 | 0.00 | 1.00 |
| CLOSE | 0.025 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00250 | 0.00495 | 16.49963 | 0.06974 | 0.97 | 2.00 |
| CLOSE | 0.050 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00250 | 0.00495 | 16.49963 | 0.06974 | 0.97 | 2.00 |
| CLOSE | 0.100 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00250 | 0.00495 | 16.49963 | 0.06974 | 0.97 | 2.00 |
| CLOSE | 0.200 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00250 | 0.00495 | 16.49963 | 0.06974 | 0.97 | 2.00 |
| CLOSE | 0.300 | 100.00 | 10.00 | 10.00 | 54.00 | 54.00 | 30.685 | 0.00250 | 0.00495 | 16.49963 | 0.06974 | 0.97 | 2.00 |

</details>

CLOSE 中初始差额互不相同，零容差时每轮都完全确定。容差 0.025 已覆盖所有初始差额，扩大到 0.30 没有继续增加熵。固定池中，未中和已中的差额经常恰好相差 1，较小容差也不会让两个群体混合竞争。跨场景比较应先核对差额分布和名额比例。

### 抽取性能

[独立性能测试](src/test/java/io/github/fairgrove/OpportunityBenchmark.java) 不随常规 `verify` 运行，不设绝对耗时门槛。

```shell
mvn -B -Dtest=OpportunityBenchmark "-DargLine=-Xmx1280m" test
```

实测环境为 Windows、AMD Ryzen 5 9600X、JDK 21.0.11。每组从相同名单独立抽取 100 人，随机种子 42。初始差额为 $(((7919i)\bmod N)+0.5)/N-0.5$。先用 1 万人对四种配置各预热 20 次，再对每组预热 1 次，报告随后 5 次的中位数。计时只覆盖 `forest.draw(request)`，包括抽样、差额更新、内存写入和可选诊断。存储实现只统计变更数量，不含建池、请求构建、网络或数据库 I/O。

| 候选人数 | ε=0（ms） | ε=0 诊断（ms） | ε=0.05（ms） | ε=0.05 诊断（ms） | 每组变更条目 |
|---:|---:|---:|---:|---:|---:|
| 10000 | 0.702 | 1.633 | 0.718 | 1.651 | 10000 |
| 100000 | 3.857 | 12.304 | 5.144 | 11.042 | 100000 |
| 1000000 | 46.298 | 163.869 | 49.367 | 162.712 | 1000000 |

本例每轮都有剩余候选，所有有效成员的差额都改变，写入量等于候选人数。即便只抽 100 人，持久层仍需准备批量写入。百万候选时，开启诊断还会同时产生全池原因与逐成员明细。耗时受 JIT、GC 和机器负载影响，建议用业务规模复测。

## 从 0.1.1 迁移

原有 `draw`、`drawExcluding`、`drawFrom`、`rotating`、`ForestRules` 和 `weights` 调用方式仍可用。升级前请核对以下行为变化。

| 原有用法 | 0.2.0 行为 |
|---|---|
| 全局必中加候选子集 | 范围外对象不入选，范围外和被排除对象的状态冻结 |
| 必中包含非正权重对象 | 按名单顺序统一占用名额，结果不会超过计划数 |
| `rotating(n)` 或按比例轮转 | 内置轮转规则会恢复非正权重。需要永久冻结时使用自定义规则 |
| 同时配置 `initialWeights` 与存储 | 已存条目优先，缺失的初始条目会写入存储。重复提供已删除键会重新登记 |
| 自定义存储依赖默认 `remove` | 未实现删除时会抛出 `UnsupportedOperationException`，请实现持久化删除 |
| 自行实现 `ForestApi` | 旧方法仍可用，新增高级能力需要自行实现。内置森林和同步包装器已经支持 |
| 升级自定义持久层 | 原有 `ForestEntry` 两参数和四参数构造器保留，差额默认为 0。机会均衡应增加双精度列（默认值 0），按 `new ForestEntry<>(key, weight, selectionCount, remainingCooldown, opportunityBalance)` 恢复，保存时读取 `getOpportunityBalance()` |
| 从 Balanced 改用机会均衡 | 旧累计次数无法反推出历史出勤机会。建议在新周期以零差额起步，或按完整历史名单和随机结果回算 |
| 依赖固定种子和历史输出 | 重新核对输入顺序和抽样结果，避免将旧版具体输出当成跨版本协议 |

## 开发与验证

```shell
mvn clean verify
```

测试覆盖加权频率、抽样名额、均衡次数、轮转恢复、冷却、范围与指定冲突、严格模式、预抽和会话、快照恢复、并发提交、存储写入失败、动态登记与同步、阶段公平差额，以及 30 组固定种子的可复现仿真。

机会均衡另有零容差固定种子回归、边界量化、竞争子集频率、阶段诊断透明性、会话与版本冲突验证。[小池穷举测试](src/test/java/io/github/fairgrove/OpportunityTest.java) 遍历 4 人、每人 3 种初始差额、1 至 3 个名额的组合，检查单阶段最优性、守恒和每个可行竞争子集的损失上界。

## 许可证

[Apache License 2.0](LICENSE)（SPDX 标识符 `Apache-2.0`）
