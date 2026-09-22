# Issue tracker: Local Markdown

本项目的 spec 和任务保存在项目根目录的 `.scratch/` 下。

## 路径与记录规则

- 每个功能一个目录：`.scratch/<feature-slug>/`。
- Spec：`.scratch/<feature-slug>/spec.md`。
- 实现任务：`.scratch/<feature-slug>/issues/<NN>-<slug>.md`。
- 每张任务独立成文件，编号从 01 开始，按目录内已有编号顺延。
- 实现任务的 triage 状态写在文件顶部附近的 `Status:` 行；状态名称见 `triage-labels.md`。
- 实现任务结案另记 `Completion: completed` 与 `Completed: YYYY-MM-DD`，在评论中记录验收依据及转交后续的事项；`Status:` 保留最后的 triage 分类，不表示结案后仍待处理。
- 实现任务依赖以被依赖任务的 `Completion: completed` 解除；不与下文 Wayfinder 的 `resolved` 生命周期混用。
- 依赖通过 `Blocked by:` 行记录任务编号；跨目录引用使用文件路径。
- 评论与讨论追加在文件末尾的 `## Comments` 下。

## 技能操作映射

- “发布到 issue tracker”：在上述路径创建或更新对应文件。
- “获取相关任务”：读取用户指定的文件；仅提供编号且存在歧义时，确认所属功能目录。
- 链接 spec 或其他任务时，使用相对路径。

## Wayfinder 决策地图

- 地图：`.scratch/<effort>/map.md`，包含 Notes、Decisions-so-far、Fog。
- 子任务：`.scratch/<effort>/issues/<NN>-<slug>.md`。
- `Type:` 为 research、prototype、grilling 或 task。
- 这些决策任务的 `Status:` 使用 open、claimed、resolved，与实现任务的五种 triage 标签分别解释。
- `Blocked by:` 列出的任务全部 resolved 后，依赖才解除。
- 从 open 且无阻塞的任务中按编号选择，开始工作前写入 claimed。
- 完成后追加 `## Answer`，改为 resolved，并在地图的 Decisions-so-far 中补充结论摘要和链接。
