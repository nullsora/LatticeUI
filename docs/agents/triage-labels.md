# Triage Labels

| 技能角色 | 本项目状态 | 含义 |
| --- | --- | --- |
| needs-triage | needs-triage | 待维护者评估 |
| needs-info | needs-info | 等待补充信息 |
| ready-for-agent | ready-for-agent | 需求充分，可交给代理执行 |
| ready-for-human | ready-for-human | 需要人工处理 |
| wontfix | wontfix | 不予处理 |

技能提到某个 triage 角色时，使用对应状态名称。
本地实现任务通过文件顶部附近的 `Status:` 行记录状态。
这些状态表示 triage 角色；Wayfinder 决策任务的生命周期规则见 `issue-tracker.md`。
