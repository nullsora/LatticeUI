# Domain Docs

本项目采用 single-context 领域文档结构。

## 阅读规则

探索代码或处理设计、实现任务前：

1. 阅读项目根目录的 `CONTEXT.md`，获取领域术语。
2. 阅读 `docs/adr/` 中与当前工作有关的决策记录。
3. 处理产品范围或阶段规划时，阅读 `docs/early-design.md`；已发布功能的详细要求再读取对应 spec。

领域文档或 ADR 目录尚不存在时，直接继续。
术语和决策明确后，由 domain-modeling 按需创建。

## 文档职责

- `CONTEXT.md`：领域术语表，不存放实现方案。
- `docs/adr/`：值得长期保留的架构取舍及其原因。
- `docs/early-design.md`：早期设计范围、共识与待验证事项。
- `.scratch/<feature>/spec.md`：对应功能的详细规格。

## 使用规则

- 输出中的领域概念采用术语表里的标准名称。
- 出现真实术语缺口时，交由 domain-modeling 补充。
- 方案与现有 ADR 冲突时，明确指出相关 ADR 和重开讨论的理由。
