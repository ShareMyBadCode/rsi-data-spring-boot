# rsi-data-spring-boot · 人工编排记忆结构（后端）

week4 流程自进化组：在 rsi-flow 平台上用**人工编排的记忆结构**修复 MemoryAgentBench 错题。本仓库是后端项目，实现了一套 9 节点记忆流水线 + 结构驱动解释器。

## 记忆结构（9 节点）

**写链路**（把对话切成块 → 抽取事实与偏好 → 写入记忆分区）：

```
N1 事实与偏好抽取(FLOW_CODE_FACT_EXTRACT) → N2 写入记忆(FLOW_CODE_MEMORY_WRITE)
```

**读链路**（解析问题 → 扩展 → 检索 → 裁决 → 筛选 → 计算 → 作答）：

```
N3 问题解析(QUERY_PARSE) → N4 查询扩展(QUERY_EXPAND) → N5 多路检索(RETRIEVE)
  → N6 冲突裁决(RESOLVE) → N65 语义筛选(SEMANTIC_FILTER) → N7 确定性计算(AGGREGATE) → N8 作答(ANSWER)
```

针对不同失败机制，读链路按需裁剪成 **4 骨架**：

| 骨架 | 失败机制 | 读链路 | 案例 |
|------|---------|--------|------|
| K 知识更新 | 新旧值冲突（答旧值） | QP→QE→RT→**RS**→SF→AN（含 Resolve） | case1/2/3 |
| T 时间推理 | 时间词零交集 + 算日期错 | QP→QE→RT→SF→**AG**→AN（含 Aggregate） | case4/5/6 |
| M 多会话聚合 | 事实分散未聚合 | 同 T（Aggregate COUNT/DIFF） | case7/8 |
| P·U 偏好/对象 | 未个性化 / 词法零交集 | QP→QE→RT→SF→AN（跳过计算） | case9/10 |

**核心思想**：把 LLM 不可靠的环节下沉到确定性节点——Resolve 取最新、Aggregate 纯 Java 算数、QueryExpand 同义词、Retrieve 偏好 topic 匹配，Answer 只做「证据 + 计算结果 → 组织语言」。

## 关键文件

```
core-flow/src/main/java/com/horsecoder/common/whuTalent/core/flow/
├── Memory/store/MemoryStore.java        # 静态单例，Map<contextId, ContextMemory> 分区（跨请求持久）
├── Memory/client/LlmClient.java         # OkHttp 直连 uniapi（Proxy.NO_PROXY），config 驱动
├── Memory/code/                         # 9 个 @FlowComponent 节点（无状态，可 new 直调）
│   ├── FlowCodeFactExtract.java         # LLM 抽取事实+偏好（批量+并发6+按 context 缓存）
│   ├── FlowCodeMemoryWrite.java         # 写入记忆分区
│   ├── FlowCodeQueryParse.java          # 规则判别操作类型 COUNT/SUM/DIFF/DATE_DIFF/PLAIN
│   ├── FlowCodeQueryExpand.java         # 14 组同义词扩展
│   ├── FlowCodeRetrieve.java            # 事实倒排 + 块BM25 + 偏好topic 三路检索
│   ├── FlowCodeResolve.java             # 同 entity|attribute 按 time 取最新
│   ├── FlowCodeSemanticFilter.java      # LLM 挑相关 value（失败 fallback）
│   ├── FlowCodeAggregate.java           # 纯 Java COUNT/SUM/DIFF/DATE_DIFF
│   └── FlowCodeAnswer.java              # LLM 作答（重试1次+保守兜底，矛盾时以证据为准）
└── Run/code/FlowCodeRun.java            # 结构驱动解释器（核心）

core-flow/src/main/resources/
├── flow/Orchestration/flow-memory-write.json   # 写链路 flow
├── flow/Orchestration/flow-memory-query.json   # 读链路 flow（通用 7 节点）
├── flow/Run/flow-run.json                      # FLOW_RUN 入口（收 structure）
└── memory-demo/chunks_ctx0~4.json              # 10 道演示题的对话块（classpath 资源）

core-web/.../flow/FlowEngineController.java      # POST /api/engine/flow 入口（@CrossOrigin）
core-test/.../starter/AppTestStarter.java        # 测试启动类（内嵌 MariaDB，端口 39910）
```

## 结构驱动解释器（FlowCodeRun）

点击前端「运行」→ 前端把画布 structure（题目数据 + 节点序列）POST 到 `FLOW_RUN` → `FlowCodeRun` 解析 structure：

1. 取 `qid/contextId/question/elements/links`；
2. `ensureMemoryWritten`：若该 context 未写入则读 chunks → 抽取 → 写入（`factCount>0` 判断）；
3. `topoReferences`：对 elements 做 Kahn 拓扑排序，提取每个节点的 `skill.reference`；
4. 按拓扑序直接 `new` 无状态节点并调用（节点间通过 `FlowEngine.instance().register/retrieve` 传 JSON 字符串）；
5. `retrieve("answer")` → 返回 `{qid, contextId, question, answer}`。

题目数据塞在 structure 里、后端方法签名不变——为后续「LLM 自动生成结构」留口子（结构即执行，人只设目标 + 验收）。

## 运行方式

```bash
# 1. 编译（JDK8 + 私服 central.horsecoder.com:8081）
mvn -pl core-flow -am install -DskipTests

# 2. 生成 classpath
cd core-test
mvn dependency:build-classpath -Dmdep.outputFile=cp.txt -Dmdep.includeScope=test -q

# 3. 启动（内嵌 MariaDB + Tomcat 39910）
#    LLM 配置已内置默认值（uniapi + qwen3.5-plus），直接启动即可跑通，无需额外传参；
#    如需换 key/模型，用 -Dllm.base.url / -Dllm.api.key / -Dllm.model 覆盖。
java -cp "target\test-classes;target\classes;<cp.txt 内容>" \
  com.horsecoder.common.whuTalent.core.test.starter.AppTestStarter
```

## 成果

- 修复成功率：design 25/59 = 42.4%、validation 11/40 = 27.5%（baseline RAG 全错 0%），10 套针对性结构端到端 10/10。
- 对应文档仓库：[rsi-data-analysis](https://github.com/ShareMyBadCode/rsi-data-analysis)（10 案例前后端编排 + 结果 + 机制分析）。
- 对应前端仓库：[rsi-data-platform](https://github.com/ShareMyBadCode/rsi-data-platform)（10 套编排 UI）。
