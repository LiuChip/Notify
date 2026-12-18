---
name: 🧱 架构提案 (Architecture Proposal)
about: 讨论跨模块重构、协议或数据模型变化 / Discuss cross-cutting refactors, protocols or data models
title: '[Architecture] '
labels: 'architecture'
assignees: ''
---

## 背景 / Context

描述当前问题、受影响的模块和为什么需要现在处理。

## 目标 / Goals

列出可以验证的目标。请避免把具体实现直接当成目标。

## 非目标 / Non-goals

明确本次不处理的范围，避免 Issue 不断扩大。

## 建议方案 / Proposal

说明数据模型、接口、迁移路径、兼容策略和失败处理。

## 风险与回滚 / Risks and Rollback

说明数据迁移、权限、网络、性能、磁盘和用户体验风险，以及如何回滚。

## 验收标准 / Acceptance Criteria

- [ ] JVM 单元测试
- [ ] 静态检查
- [ ] 必要的模拟器测试
- [ ] 必要的真机测试
- [ ] 文档与 CHANGELOG 已更新

## 附件与敏感信息 / Attachments and Sensitive Data

不要上传 API Key、真实通知、个人日程、完整模型请求、设备日志或主机绝对路径。需要时请先脱敏。
