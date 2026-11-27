# 进入穿搭页后立即返回首页

## 原因与责任

上次会话续期修改的前后端字段没有对齐。现有 StorefrontController.SessionView 返回 `journeyExpiresAt`，新增前端计时器却读取 `expiresAt`；Date.parse(undefined) 得到 NaN。5 秒定时检查随即核验会话，又读取同一错误字段，将仍然有效的登录误判为 IDLE，清空页面并退回入口。

先前 Python HTTP 测试只覆盖服务端会话有效性，Node 测试夹具也错误使用 expiresAt，未跨越真实 HTTP 返回与前端消费的边界。此前“会话问题已全部修复”的结论不足，本次补充了这条边界的验证。

## 修复

- 前端开始、续期、核验及页面会话更新统一读取已发布的 journeyExpiresAt 字段。
- 同一任务仍认证有效但时间元数据异常时，不直接将顾客退出；继续等待真实后端认证状态确认。真实过期、其他窗口更换顾客、网络错误及迟到响应的原保护逻辑保留。
- 纠正所有 Node 夹具，新增真实字段进入、无效元数据、旧字段与新字段冲突三项回归。
- 增加独立 HTTP→实际前端模块的契约测试，使用真实游客开始、读取和续期响应；验证倒计时数值、经过四次5秒检查不退出、续期与核验正常，并比较运行JAR提供的JS与验证源码完全一致。

## 验证

- Node 12 项通过，0 跳过/失败；`target/session-entry-contract-node.log`。
- `scripts/test-storefront-entry-contract.py` 真实 API 契约、运行模块一致性、实际响应传入前端计时器三项通过；`target/storefront-entry-contract-report.json`。
- 本次只修改前端，语法检查和资源重新打包通过。后端沿用上一构建1,804项全量结果，本次没有重跑全量后端测试。
- 部署 `09c7e36dc642`，PID 16192，HTTP 200。
- 当前浏览器已刷新并点击游客开始，19:31:16 进入后超过两分钟仍显示穿搭页；通过实际“挑上衣”按钮提交请求，6 件候选正常显示，MESSAGE COMPLETE/HTTP200。同一个任务最后活动更新到19:32:44，到期时间从20:16:16延长到20:17:44，ended_at仍为空。数据库证据 `target/browser-session-entry-evidence.json`；截图 `target/storefront-entry-fixed.png`。清空仅由本次验证输入的草稿，页面保留在可继续使用的游客体验中。

未重新启用旧的过期会话，会员长期偏好不改写。共享设备当前停留在新游客体验；会员可重新登录原账号。
