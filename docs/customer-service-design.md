# 前台在线客服（Customer Service）设计方案

> 目标版本：`plugin-claw-bot-notify` 1.0.4
> 状态：设计待评审
> 关联文档：[compatibility.md](./compatibility.md)、[ai-assistant.md](./ai-assistant.md)

## 1. 目标与范围

### 1.1 必须实现

1. 访客**无需登录**即可在博客前台打开客服窗口并发送消息。
2. 访客可选填邮箱：填了就在管理员回复时收到邮件；不填则完全跳过邮件通道。
3. **已登录用户**同样可在前台打开窗口，且身份与匿名访客可区分。
4. 访客消息转发到微信 ClawBot；管理员在微信里**引用通知直接回复**，回复同步展示到对应前台会话。
5. 会话标识与上下文保持；多人同时咨询时消息不串流。
6. 记录消息的发送方、时间、状态。
7. **仅管理员可回复**；任何用户（含登录用户）都不能查看他人会话。
8. 处理发送失败与重复消息。

### 1.2 明确不做（v1）

- 图片/文件/语音消息（仅文本）。
- 多点客服坐席、坐席分配、内部转接。
- 访客主动发起邮件询问（邮件仅用于"管理员已回复"通知）。
- 跨设备恢复匿名会话（见 §16 已知限制）。
- SSE/WebSocket 实时推送，v1 用轮询。

## 2. 复用现有架构的三个不变量

扩展必须遵守以下既有约定，否则会破坏原行为：

**不变量 A：`OutboundTask` 只存可重建的引用，不存正文。**
正文在派发时用当前权限/当前状态重新渲染（`MessageComposer.compose`）。因此客服消息正文**不能**塞进 `OutboundTask.spec`，只能存 `sessionName` / `messageName` 引用，派发时再读。

**不变量 B：事件键确定性去重。**
同一业务事件重复处理必须落到同一资源名（`StableIds.hash`）。访客重复提交、微信协议重投、管理员重复确认都依赖这一点。

**不变量 C：结果未知不重放。**
`OutboundDeliveryWorker` 把"已发出但没拿到确认"记为 `UNKNOWN`，永不自动重发。客服链路同样遵守；失败只对访客和站点暴露状态，不自动重投。

## 3. 数据模型

### 3.1 `ChatSession`（`chatsessions`，group `clawbot.xhhao.com/v1alpha1`）

```java
@GVK(group = "clawbot.xhhao.com", version = "v1alpha1",
     kind = "ChatSession", plural = "chatsessions", singular = "chatsession")
class ChatSession extends AbstractExtension { Spec spec; Status status; }

class Spec {
    VisitorType visitorType;    // ANONYMOUS | USER
    String visitorKey;          // 匿名: "anon:"+sha256(token)；登录: "user:"+username
    String username;            // 登录用户才有
    boolean hasEmail;           // 邮箱本体在加密 Secret，不进 spec
    String emailRef;            // Secret 名，形如 clawbot-cs-contact-<hash>
    String displayName;         // 登录用户显示名；匿名为"访客"
    String sessionCode;         // "K-7F3A9C"，微信里肉眼识别用
    State state;                // OPEN | AWAITING_AGENT | AWAITING_VISITOR | CLOSED
    long generation;            // 创建时的绑定代次，重新绑定即失效
    long nextSeq;               // 乐观并发分配消息序号，从 1 起
    long lastMessageSeq;
    String entryUrl;            // 发起页面（仅 path），供管理员判断上下文
    Instant lastMessageAt;      // 管理员列表排序依据
    Instant lastVisitorAt;
    Instant lastAgentAt;
    Instant closedAt;
    Instant expiresAt;          // 闲置过期
    Instant emailNotifiedAt;    // 本轮邮件通知时间，避免同一次连发重复发信
    String closeReason;
}
class Status {
    int unreadForAgent;
    int unreadForVisitor;
    Instant lastNotifiedAt;
    String lastErrorCode;
}
```

**索引**（已登记于 `ClawBotNotifyPlugin.start()`）：

| 名称 | 唯一 | 说明 |
| --- | --- | --- |
| `spec.sessionScopeKey` | 是 | `代次:访客键`，一个访客每代次一个会话；资源名也由它派生 |
| `spec.visitorKey` | 否 | 访客标识查询 |
| `spec.sessionCode` | 是 | 全局短码唯一，避免跨代次撞码 |
| `spec.state` | 否 | 控制台队列筛选 |
| `spec.lastMessageAt` | 否 | 控制台按最近消息排序 |
| `spec.expiresAt` | 否 | 过期清理扫描 |
| `spec.generation` | 否 | 代次隔离 |

### 3.2 `ChatMessage`（`chatmessages`）

```java
class Spec {
    String sessionName;
    long seq;                   // 会话内单调递增，轮询游标
    Role role;                  // VISITOR | AGENT | SYSTEM
    Kind kind;                  // TEXT（预留 IMAGE/FILE）
    String bodyRef;             // 加密正文 Secret 名
    String clientMessageId;     // 访客端 UUID，幂等键（AGENT 消息为空）
    State state;                // STORED | FORWARDED | FORWARD_FAILED
    String forwardTaskName;     // 对应的 OutboundTask 名
    String inboundCommandName;  // 管理员回复对应的 InboundCommand 名
    Instant clientSentAt;       // 客户端时间，仅展示参考，不参与排序
    Instant emailNotifiedAt;
    Instant cleanedAt;          // 正文清理标记
    String errorCode;
}
```

时间权威值是 `metadata.creationTimestamp`（Halo 已内置索引），不在 spec 重复存一份。
`State` 只描述投递状态：客服与系统消息停留在 `STORED` 即为可见，
访客消息从 `STORED` 推进到 `FORWARDED` 或 `FORWARD_FAILED`。

**索引**：`spec.sessionName`、`spec.sessionSeq`（`"<session>:<seq>"` 唯一，守卫序号分配）、
`spec.state`、`spec.cleanedAt`。

`clientMessageId` **不建索引**：重复提交拦截依赖确定性资源名（见下），不是靠索引。

**命名规则**（幂等的核心）：

```text
消息名 = "cs-msg-" + hash(sessionName, clientMessageId)
通知名 = "out-"    + hash(generation, "CS_MESSAGE", sessionName + ":" + messageName)
```

同名创建冲突 → 查回既有记录，不重复入队。

### 3.3 字段为什么这样放

- **正文只进加密 Secret**：与 `bodyRef` 现有做法一致，避免访客原文留在 CRD 里被任意读接口看到；也让 §12 的保留期清理能独立于业务记录执行。
- **邮箱只存 Secret**：邮箱是 PII。`spec.hasEmail` 供 UI 判断是否有邮件通道，地址本身按需解密。
- **`nextSeq` 放在 Session 而不是独立计数器资源**：一个会话的写入方只有这一个访客（多人并发是不同会话），乐观锁重试代价极低，不值得引入新资源类型。
- **`visitorType` 而不是 `kind`**：`kind` 在 Halo 语境里指资源类型，继续用会与 `@GVK(kind=...)` 混淆。

## 4. 会话标识与上下文保持

### 4.1 匿名访客

1. 首次 `POST /csSessions`：服务端生成 32 字节随机令牌 `T`（无填充 base64url，43 字符），
   `visitorKey = "anon:" + sha256(T)`，创建会话。
2. 响应 `Set-Cookie: clawbot_cs=T; HttpOnly; SameSite=Lax; Path=/; Max-Age=...`（HTTPS 下加 `Secure`）。
3. 后续每次请求都由服务端**从 Cookie 取 `T` → 校验形状 → `sha256` → 查 `spec.visitorKey`** 定位会话；
   形状不符（缺失、截断、被篡改、含 `=`/`+`/`/`）一律当作"无会话"，不是错误。

已实现于 `cs/CsVisitorToken`：`issue()` 生成、`wellFormed()` 校验、`anonymousKeyOf()` / `userKeyOf()` 出键。
`anon:` / `user:` 前缀让两类身份共用一个唯一索引也不会互相撞键。

关键点：**令牌明文只存在于访客浏览器 Cookie 与服务端内存比较中**，不落库、不进 URL、不进日志。关闭会话时轮换/失效。

### 4.2 登录用户

通过 `ServerRequest.principal()` 取用户名（与 `ConsoleEndpointSupport.admin` 同一套机制），
`visitorKey = "user:" + username`，`visitorType = USER`，`displayName` 取用户显示名。

- 登录用户不需要 Cookie 也能定位会话（同一账号多设备共享同一会话，属期望行为）。
- 匿名访客之后登录 → 产生**新会话**（旧匿名会话保留至过期）。这是有意的取舍：合并会导致身份混同，风险大于便利。

### 4.3 身份区分在数据上如何体现

| 场景 | kind | username | hasEmail | 管理员看到 |
| --- | --- | --- | --- | --- |
| 匿名 + 留邮箱 | ANONYMOUS | null | true | 访客 · 有邮箱 |
| 匿名 + 不留 | ANONYMOUS | null | false | 访客 |
| 登录用户 | USER | 非空 | 可选 | 用户名 · 已登录 |

`AGENT` 消息的 `role` 由**服务端固定写入**，任何公开接口都不接受 `role` 参数——这是"仅管理员可回复"的第一道闸。

## 5. 接口设计

### 5.1 公开接口组（新增 `cs.clawbot.xhhao.com/v1alpha1`）

**独立分组是关键安全设计**：客服接口不能和 CRD 放在同一 group，否则角色模板一旦放开
`create`，语义上就逼近了对 `chatsessions` / `chatmessages` 资源的写权限。

| 方法 | 路径 | 语义 | 权限 |
| --- | --- | --- | --- |
| `POST` | `/csSessions` | 创建或恢复当前会话（下发 Cookie） | 匿名 create |
| `GET` | `/csSessions` | 读取当前会话状态（含未读数） | 匿名 get |
| `GET` | `/csMessages?afterSeq=` | 拉取当前会话游标之后的消息 | 匿名 list |
| `POST` | `/csMessages` | 发送一条消息 | 匿名 create |
| `POST` | `/csContact` | 设置/清除邮箱 | 匿名 create |
| `POST` | `/csClose` | 访客结束会话 | 匿名 create |
| `GET` | `/csAssets/{file}` | 下发前台 JS/CSS（开发与打包环境一致） | 匿名 get |

**公开接口一律不出现会话标识**：路径里没有 `{sessionName}`，服务端从 Cookie / Principal 推导。
这一条直接消灭了"改个参数看别人会话"的攻击面，也是 §10 越权防护的主体。

### 5.2 管理接口（沿用 `console.api.clawbot.xhhao.com/v1alpha1`）

| 方法 | 路径 | 语义 |
| --- | --- | --- |
| `GET` | `/cs/sessions?state=&page=&size=` | 会话列表（按最后消息时间倒序） |
| `GET` | `/cs/sessions/{name}` | 会话详情 + 完整对话 |
| `POST` | `/cs/sessions/{name}/messages` | 管理端回复（P2，可选） |
| `POST` | `/cs/sessions/{name}/close` | 关闭会话 |

全部经现有 `ConsoleEndpointSupport.admin()`（`ROLE_super-role`）过滤，与 `ClawBotEndpoint` 的 `.filter(...)` 写法一致。

### 5.3 角色模板（`src/main/resources/extensions/roleTemplate.yaml`，新文件）

```yaml
apiVersion: v1alpha1
kind: Role
metadata:
  name: plugin-clawbot-cs-anonymous-role-template
  labels:
    halo.run/hidden: "true"
    halo.run/role-template: "true"
    rbac.authorization.halo.run/aggregate-to-anonymous: "true"
  annotations:
    rbac.authorization.halo.run/module: "ClawBotCustomerServiceAnonymous"
rules:
  - apiGroups: [ "cs.clawbot.xhhao.com" ]
    resources: [ "csSessions", "csMessages", "csContact", "csClose" ]
    verbs: [ "create", "get", "list" ]
```

要点：
- `aggregate-to-anonymous: "true"` 才会真正绑定到匿名角色（照 `halo-plugin-links-submit` 的已验证写法）。
- 只授予这 4 个"动作资源"，**不授予** `chatsessions` / `chatmessages`，CRD 自动生成的 CRUD 接口因此对匿名保持不可见。
- 升级后需让 Halo 同步角色模板，否则匿名请求 403。

### 5.4 请求/响应契约

```jsonc
// POST /csMessages
{ "clientMessageId": "a3f1…(uuid)", "text": "你好，想问下主题怎么买", "sentAt": "2026-12-10T09:00:00Z" }
// →
{ "seq": 7, "role": "VISITOR", "createdAt": "…", "state": "STORED", "duplicated": false }

// GET /csMessages?afterSeq=5&limit=50
{ "session": { "code": "K-7F3A9C", "state": "AWAITING_AGENT", "hasEmail": true },
  "messages": [ { "seq": 6, "role": "AGENT", "text": "…", "createdAt": "…" } ],
  "nextSeq": 6 }
```

约束（服务端强校验，越界直接 400/413）：
- `text` 去空白后 1–2,000 Unicode 字符；
- `clientMessageId` 必须是 8–64 位 `[A-Za-z0-9_-]`；
- `afterSeq ≥ 0`、`limit` 1–100；
- 请求体不接受 `role` / `sessionName` / `state` / `seq`，出现即拒绝（不静默忽略，便于排查）。

## 6. 消息流转

### 6.1 访客 → 微信

```text
浏览器 POST /csMessages
  → 身份解析（Cookie token 或 Principal）
  → 会话校验（存在、OPEN/AWAITING_AGENT、未过期）
  → 限流（令牌维度 + 全局）
  → 分配 seq（见 §7.3）
  → 正文加密写 Secret；ChatMessage 落库（state=STORED）
  → OutboundQueue.enqueue(kind="CS_MESSAGE", source=session:message)
  → 回 200（含 seq）

OutboundDeliveryWorker（既有，1s 轮询）
  → MessageComposer.compose(kind=CS_MESSAGE)
     读会话 + 消息正文 → 渲染微信文案
  → WechatProtocolClient.send → ACCEPTED
  → ChatMessage.state = FORWARDED（由 worker 回写）
```

微信文案（含会话短码、身份、上下文，便于管理员判断）：

```text
**新客服消息 K-7F3A9C** · 访客（未登录·有邮箱）
页面：/posts/hello-halo

「你好，想问下主题怎么买」

引用本消息直接回复；发「查看 K-7F3A9C」看完整对话。
```

### 6.2 管理员 → 前台

```text
管理员在微信中引用上条通知，输入正文
  → WechatReceiver.drain → InboundCommandService.capture
  → QuotedCommentResolver.resolve：拿到 sessionName（新增分支）
  → Type.CS_REPLY，bodyRef 加密存正文
  → CsReplyExecutor：
      分配 seq → ChatMessage(role=AGENT, state=VISIBLE) 落库
      session.state = AWAITING_VISITOR，unreadForVisitor++
      若 hasEmail 且未通知过 → 发"客服已回复"邮件（异步，失败不影响落库）
  → MessageComposer 回执："已回复 K-7F3A9C（第 12 条）"
```

### 6.3 前台拉取

面板打开时轮询 `GET /csMessages?afterSeq=<nextSeq>`，间隔 3s；页面隐藏时暂停（`visibilitychange`）；
连续失败按 2s→5s→10s 退避，恢复后立即补拉一次。一次拉取返回服务端合并后的有序结果，
前端只做"按 seq 去重追加"，因此同一会话多标签页天然收敛。

## 7. 防串流与并发

这是本方案最需要说清的部分。

### 7.1 串流的四种可能来源与对应措施

| 可能来源 | 措施 |
| --- | --- |
| 访客改 URL/参数读别人会话 | 公开接口不接受会话标识，只能由 Cookie/Principal 推导（§5.1） |
| 两个访客共用同一令牌（复制 Cookie） | 令牌 32 字节随机、HttpOnly、不落库；复制等价于共享同一会话，与"同一浏览器两标签页"同构，不产生越权读取第三方的能力 |
| 管理员回复投递错会话 | 引用解析要求"引用的通知恰好对应唯一 OutboundTask"，多于一条或指纹冲突即拒绝（沿用现有 `QUOTE_UNRESOLVED` 语义） |
| 轮询把别的会话消息带回来 | 查询条件**恒定**包含 `equal("spec.sessionName", session)`，游标只在该会话内推进 |

### 7.2 会话短码与消息名的分工

- **短码 `K-xxxxxx` 只用于人眼识别与"查看 K-xxxx"**，不参与鉴权。
- **机器定位一律用资源名**（`OutboundTask.spec.sessionName`、`ChatMessage.spec.sessionName`）。
- 短码碰撞：沿用 `CommentLinkRepository` 的做法——随机 6 位、创建前查重、作用域唯一索引兜底。

### 7.3 seq 分配（同一会话内的全序）

```text
retry 3 次:
  session = fetch(sessionName)                    // 带 metadata.version
  seq = session.spec.nextSeq
  update(session, nextSeq = seq + 1)              // 版本冲突 → 409 → 重试
  create(ChatMessage(name = cs-msg-<hash>, seq))  // 名字幂等，重复创建即查回
```

为什么不是"取 max(seq)+1"：并发下会重复；为什么不是"时间戳"：毫秒会撞且时钟不可信。
同一会话并发度极低（一个访客一台设备），3 次重试足够；若仍冲突返回 503 + `RETRY_LATER`，前端退避重发（幂等键保证不产生重复消息）。

### 7.4 多人同时咨询

不同访客 = 不同 `ChatSession` = 不同 `visitorKey` = 不同 seq 空间、不同 Cookie。
唯一的共享点是 `OutboundDeliveryWorker` 的派发循环，它按任务名去重、按 `targetUserId` 校验归属，
本就是串行 `concatMap`，不存在交错写入。

## 8. 失败与重复

### 8.1 访客重复提交

- 前端按钮 pending 禁用（第一道）；
- 网络重试/双击 → `clientMessageId` 不变 → ChatMessage 同名 → 返回既有记录并带 `duplicated: true`；
- 不会二次入队，也不会二次通知微信。

### 8.2 微信转发失败

| 情形 | 处理 |
| --- | --- |
| 消息落库失败 | 整个请求失败，前端显示"发送失败，点击重试"，不产生半条记录 |
| 入队失败（存储异常） | 记录保留 `FORWARD_FAILED`，控制台可见；**不自动重投**（不变量 C） |
| 微信 HTTP 失败 | 既有 worker 置 `UNKNOWN`/`DEAD`；回写 `ChatMessage.state=FORWARD_FAILED` 与 `errorCode` |
| 缺上下文（`WAITING_CONTEXT`） | 沿用既有等待逻辑，访客侧显示"已收到，客服稍后查看" |

访客界面**不暴露**微信侧错误码，只区分"已发送 / 发送中 / 发送失败（可重试）"。

### 8.3 管理员回复的重复与未知

- 微信协议重投同一消息 → `InboundCommand` 名由 `message_id` 决定 → 幂等；
- `CsReplyExecutor` 的 `ChatMessage` 名由 `inboundCommandName` 决定 → 重复执行只会查回同一条；
- 写入前用资源版本把 `writeState` 从 READY 改 EXECUTING（沿用 `CommentReplyExecutor` 的占用模式），
  恢复时 EXECUTING → UNKNOWN，不自动重发。

## 9. 权限与隐私

### 9.1 谁能做什么

| 能力 | 匿名 | 登录用户 | 管理员 |
| --- | --- | --- | --- |
| 创建/恢复自己的会话 | ✅ | ✅ | ✅ |
| 读自己会话的消息 | ✅ | ✅ | ✅ |
| 读他人会话 | ❌ | ❌ | ✅（控制台） |
| 以 AGENT 身份回复 | ❌ | ❌ | ✅（仅微信引用 / 控制台） |
| 关闭他人会话 | ❌ | ❌ | ✅ |
| 修改邮箱 | 仅自己 | 仅自己 | ✅（控制台可清空） |

### 9.2 越权防护清单（实现时逐条对照）

1. 公开接口不接收任何会话标识；服务端只从 Cookie/Principal 推导。
2. 会话归属校验：`session.visitorKey == 当前请求推导值`，不等即 404（**不返回 403**，避免探测会话是否存在）。
3. 登录用户会话额外校验 `spec.username` 与 Principal 一致。
4. `role` 由服务端写死，请求体含 `role` 直接 400。
5. 管理端全部经 `ROLE_super-role` 过滤，与既有 `ClawBotEndpoint` 共用。
6. 会话过期/关闭后，公开接口一律 404，Cookie 失效。
7. 正文出库只走 `bodyRef` 解密；日志不打印正文、令牌、邮箱。
8. 前端渲染一律 `textContent`，绝不 `innerHTML`（沿用 links-submit 的既有规范）。
9. Cookie：`HttpOnly`、`SameSite=Lax`、`Path=/`、HTTPS 下 `Secure`；不设 `Domain`。
10. CSRF：同源 + `SameSite=Lax` 已挡住跨站写；如需更强，公开写接口加 `Origin`/`Referer` 同源校验（成本低，建议加）。

### 9.3 隐私

- 邮箱加密存储，仅管理端按需解密；列表接口只返回 `hasEmail`。
- `entryUrl` 只存 path，剥离 query（避免把访客的敏感参数带进通知）。
- 不采集 IP 到业务数据（限流用内存计数，不落库）。
- 会话正文按 `retentionDays` 清理，保留记录骨架用于审计。

## 10. 前台组件

### 10.1 注入方式

新增 `theme/CsWidgetProcessor implements TemplateFooterProcessor`：

```text
process(context, tag, handler, model)
  → 开关 customerService.enabled 为 false：直接返回
  → model.add(createText(悬浮按钮 + 面板 + CSS + JS))
```

选 `TemplateFooterProcessor` 而不是主题改造：无需主题适配，覆盖全部页面（含单页、分类页）。
沿用 links-submit 已验证的"服务端拼 HTML 注入"模式。开启 `customerService.compatibleTheme` 时改为 head 注入（应急）。

### 10.2 脚本行为（`src/main/resources/static/clawbot-cs.js`）

- 原生 JS，无框架；监听 `DOMContentLoaded` 与 `pjax:complete`，幂等 `init()`。
- 首屏不请求会话，点击按钮才 `POST /csSessions`（省一次无谓请求，也让"是否开启"可由后端随时关闭）。
- 发送：本地生成 `clientMessageId`（`crypto.randomUUID()`），乐观追加 `state=pending`，成功后用服务端 `seq` 替换。
- 轮询：`setInterval` 3s + `document.visibilityState` 暂停 + 失败退避。
- 未读：`document.title` 前缀与按钮红点（仅在标签页可见时）。
- 邮箱：首次发送成功后弹出可选"留下邮箱，回复时通知你"，可跳过；已设置则不再提示。
- 可访问性：`role="dialog"`、Esc 关闭、焦点回到触发按钮、Tab 循环。

### 10.3 控制台页面（P1）

`ui/src/views/CustomerServiceView.vue` + 路由 `/clawbot/customer-service`：
会话列表（状态、身份、最后消息时间、未读）→ 详情（对话流、只读或回复）。
全部数据走 `console.api.clawbot.xhhao.com`，复用现有 `ui/src/api/generated` 客户端（改 DTO 后需 `./gradlew generateApiClient`）。

## 11. 邮箱通知

已实现于 `cs/CsEmailNotifier` + `extensions/cs-notification.yaml`（`ReasonType` + `NotificationTemplate`），
台前入口为 `POST /csContact`（邮箱加密进 Secret，接口不回显地址），回复成功后触发，冷却由 `emailCooldownMinutes` 控制。

复用 Halo 通知体系，**不引入新依赖**（`claw-bot-notify` 当前不含 `halo-plugin-core`，需要本地实现约 40 行等价逻辑）：

1. `resources/extensions/cs-notification.yaml` 声明：
   - `ReasonType`：`clawbot-cs-reply`，属性 `sessionCode`、`excerpt`；
   - `NotificationTemplate`：`reasonSelector.reasonType=clawbot-cs-reply`，纯文本 + HTML 两版，
     HTML 用 `${...}`，纯文本用 `[(${...})]`（Thymeleaf 两套语法，别混）。
2. 发送时：

```java
var identity = UserIdentity.anonymousWithEmail(email);        // 匿名访客的身份
var subscriber = new Subscription.Subscriber(); subscriber.setName(identity.name());
var interest = new Subscription.InterestReason();
interest.setReasonType("clawbot-cs-reply");
interest.setSubject(/* 与模板一致的主题表达式 */);
notificationCenter.subscribe(subscriber, interest)            // 幂等，重复调用无副作用
    .then(notificationReasonEmitter.emit("clawbot-cs-reply", builder -> builder
        .attributes(Map.of("sessionCode", code, "excerpt", excerpt))
        .author(identity)
        .subject(subject)));
```

3. 发信能力由站点的邮件通知器提供；站点未配置 SMTP 时通知静默失败，不影响会话（记 `lastErrorCode`）。

**安全取舍**：邮件正文只放"客服已回复"与站点地址，**不放会话直达链接**——否则等于把令牌写进邮件/日志。
代价是访客需在同一浏览器回到站点查看，已在 §16 列为已知限制。

## 12. 配置项（`settings.yaml` 新增 `customerService` 组）

已落地于 `src/main/resources/extensions/settings.yaml`（group = `customerService`，label = `在线客服`，20 个字段），
契约由 `cs/CustomerServiceSettings` 承载，校验失败统一抛 `CS_SETTINGS_INVALID`。

**边框外的语义边界**：本组设置只决定"前台怎么展示、通知怎么发、限额多少"。
`agentUser` 仅用于归属与署名，**不授予任何回复权限**——回复能力仍由微信绑定主人唯一提供。

| 分组意图 | 字段 | 默认 | 说明 |
| --- | --- | --- | --- |
| 开关 | `enabled` | `false` | 关闭时不注入脚本、接口返回未开启，已有数据保留 |
| 身份 | `agentUser` | 空 | 客服管理员（用户选择器）；留空回退为微信绑定主人 |
| 身份 | `agentDisplayName` | `客服` | 前台展示名，留空用管理员名 |
| 准入 | `allowGuest` | `true` | 关闭后仅登录用户可发起 |
| 邮箱 | `allowGuestEmail` | `true` | 是否允许访客留邮箱 |
| 邮箱 | `notifyVisitorByEmail` | `true` | 管理员回复时是否发邮件（与上项取交集生效） |
| 外观 | `welcomeMessage` | 见 yaml | 空会话欢迎语 |
| 外观 | `entryPosition` | `right` | 右下 / 左下 |
| 外观 | `entryLabel` | `在线客服` | 按钮与面板标题 |
| 外观 | `accentColor` | `#07C160` | 十六进制主题色，空则用主题默认 |
| 通知 | `notifyMode` | `EVERY_MESSAGE` | 每条通知 / 按会话聚合 |
| 通知 | `aggregateSeconds` | `30` | 聚合窗口，仅聚合模式生效 |
| 限额 | `maxMessageChars` | `2000` | 单条上限（访客与客服共用） |
| 限额 | `rateLimitPerMinute` | `10` | 按会话令牌计数，**不按 IP** |
| 生命周期 | `idleCloseDays` | `7` | 闲置自动关闭 |
| 生命周期 | `retentionDays` | `90` | 正文保留天数 |
| 服务时间 | `workingHours` | 空 | `09:00-21:00` 格式，支持跨夜；空 = 7×24 |
| 服务时间 | `offlineMessage` | 见 yaml | 非服务时间提示 |
| 隐私 | `collectEntryUrl` | `true` | 通知附来源页面（仅 path，去 query） |
| 兼容 | `compatibleTheme` | `false` | 主题未输出页脚时改用页头注入 |

**只新增分组，不改动 `assistant` 组的任何字段。**

## 13. 代码落点清单

### 13.1 新增

| 文件 | 职责 |
| --- | --- |
| `model/ChatSession.java` / `model/ChatMessage.java` | CRD 模型（与既有 4 个 CRD 同包） |
| `cs/CsIdentityResolver.java` | Cookie/Principal → 访客身份 |
| `cs/CsSessionService.java` | 创建/恢复/关闭、短码分配、邮箱设置 |
| `cs/CsMessageService.java` | seq 分配、幂等落库、游标查询、状态回写 |
| `cs/CsForwardNotifier.java` | 组微信通知（`OutboundQueue.enqueue`） |
| `cs/CsReplyExecutor.java` | 管理员回复落库 + 邮件触发 |
| `cs/CsTranscript.java` | "查看 K-xxxx" 的对话渲染 |
| `cs/CsEmailNotifier.java` | ReasonType 订阅与 emit |
| `cs/CsRateLimiter.java` | 令牌维度 + 全局配额（内存，单实例） |
| `cs/CsMaintenance.java` | 过期关闭、正文清理（挂在既有 10min tick 旁） |
| `api/CsPublicEndpoint.java` | `cs.clawbot.xhhao.com` 六个动作 |
| `api/CsConsoleEndpoint.java` | 控制台列表/详情/关闭/回复 |
| `api/CsViews.java` | DTO（`SessionView`/`MessageView`/`Page`） |
| `theme/CsWidgetProcessor.java` | `TemplateFooterProcessor` 注入 |
| `resources/extensions/roleTemplate.yaml` | 匿名 + 管理角色模板 |
| `resources/extensions/cs-notification.yaml` | ReasonType + NotificationTemplate |
| `resources/static/clawbot-cs.js` / `.css` | 前台组件 |
| `ui/src/views/CustomerServiceView.vue` | 控制台页面（P1） |

### 13.2 修改（最小侵入）

| 文件 | 改动 | 风险控制 |
| --- | --- | --- |
| `ClawBotNotifyPlugin` | 注册 2 个 Scheme + 索引；启停 `CsMaintenance` | 与既有 4 个 Scheme 平行，`stop()` 对称注销 |
| `model/OutboundTask` | 增 `sessionName`、`sessionCode` + 索引 | 旧记录为 null，查询用 `isNull` 兼容 |
| `model/InboundCommand` | 增 `CS_REPLY`、`CS_VIEW` 枚举值 | 枚举追加不破坏已持久化记录 |
| `command/QuotedCommentResolver` | `Target` 增 `sessionName`；解析时先判会话分支 | **新分支前置且以 null 守卫**，comment 路径逻辑一字不改 |
| `command/InboundCommandService` | `quoted()` 优先路由会话；`process()` 增两个 case | 默认分支仍走 `replies.process` |
| `delivery/MessageComposer` | 增 `CS_MESSAGE` / `CS_REPLY` / `CS_VIEW` 分支 | 现有 kind 分支顺序与内容不动 |
| `extensions/settings.yaml` | 追加 `customerService` 组 | 不触碰 `assistant` 组 |
| `build.gradle` | 无需改动（OpenAPI 分组规则已覆盖 `/cs/**`） | 新增 DTO 后跑 `generateApiClient` |

## 14. 兼容性

| 项 | 结论 |
| --- | --- |
| Halo 版本 | 不变，仍 `>= 2.27.0`；未使用 2.27 之后的新 API |
| 既有评论通知/引用回复 | 不受影响：`QuotedCommentResolver` 新分支只在 `sessionName != null` 时命中 |
| `generation` 语义 | 不变；重绑微信后旧会话记为失效，不再接收消息 |
| 加密格式 | 复用 `encrypted-v1` 与 `master.key`，不新增密钥材料 |
| 升级路径 | 直接上传 JAR；新 CRD 自动注册；旧数据零迁移 |
| 降级风险 | 回退到 1.0.3 后新 CRD 仍在集群中但无人读写，安全；`InboundCommand` 中的 CS 类型记录会被旧代码走 `default -> replies.process`，**需在发布说明中提示**：降级前清空未完成的 CS 回复 |
| 前端契约 | 必须重新生成 `ui/src/api/generated` 并提交，否则控制台类型漂移 |
| 多副本 | 现有插件本身是单实例 worker 语义（`compatibility.md` 已声明），客服限流计数同样不跨副本；不承诺多副本部署 |

## 15. 实施阶段

| 阶段 | 内容 | 验收 |
| --- | --- | --- |
| P0-a | 数据模型 + Scheme/索引 + `CsSessionService`/`CsMessageService` + 公开接口 + 角色模板 | 匿名/登录各建会话；重复提交只落一条；他人会话 404 |
| P0-b | 前台组件注入 + 轮询 + 失败态 | 真机发送→微信收到；三条并发会话互不串流 |
| P0-c | 微信引用回复回填 + 回执 + "查看 K-xxx" | 引用回复出现在对应前台会话，且只出现在该会话 |
| P1-a | 邮箱通知（ReasonType + 订阅 + emit） | 留邮箱收到邮件；不留邮箱不产生任何发信 |
| P1-b | 控制台会话列表/详情/关闭 + 保留期清理 | 管理员可核查；过期会话正文被清、骨架保留 |
| P2 | 控制台回复、SSE 长连、工作时间与自动问候、附件 | 按需 |

每阶段结束跑 `./gradlew build`（含 spotless + 类型检查 + 全部单测），并用 `./gradlew haloServer -Pport=18091` 联调。

## 16. 已知限制与风险

1. **匿名会话不跨设备**：邮件里不放直达链接，换浏览器/清 Cookie 即视为新会话。若产品要求可恢复，需要"邮箱 + 一次性验证码换会话"流程（P2，且引入验证码与发信滥用面）。
2. **限流按 IP 不可信**：`X-Forwarded-For` 可伪造（links-submit 已实测被绕过）。因此 v1 只按**不可伪造维度**（访客令牌、邮箱、全局配额）限流，不把 IP 当唯一依据。
3. **无验证码**：匿名接口可能被脚本刷消息，靠令牌限流 + 全局配额兜底；如被滥用，再上图形验证码（P2）。
4. **单实例**：限流计数、seq 重试均在进程内，多副本部署需外部分布式协调（与现有插件定位一致，不新增承诺）。
5. **邮件依赖站点 SMTP**：未配置时静默失败，只记状态码，不影响站内会话。
6. **微信通知按条发送**：访客连发 5 条会收到 5 条通知。优先保证"引用哪条就回哪个会话"的确定性；如需降噪，P2 可做 30s 聚合（会牺牲按条精确引用）。
7. **正文进 Secret**：会话量大时 Secret 数量上升，依赖 §12 的保留期清理；清理失败会累积，需在维护日志里可见。
8. **降级不安全**：见 §14，回退版本前必须清空未完成的 CS 回复指令。

## 17. 验证清单（实现后逐条打勾）

- [ ] 匿名访客不填邮箱：发消息→微信收到→微信引用回复→前台 3s 内出现，且无任何邮件产生
- [ ] 匿名访客填邮箱：同上，且收件箱收到"客服已回复"
- [ ] 登录用户：显示用户名，且与控制台账号一致；退出登录后 Cookie 会话仍为匿名会话（不串身份）
- [ ] 三个浏览器同时咨询：各自只看到自己的消息；管理员回复 A 不会出现在 B
- [ ] 同一会话两个标签页：消息合并有序，无重复无乱序
- [ ] 双击发送：只产生一条消息、一条微信通知
- [ ] 断网重发：客户端重试后仍只有一条
- [ ] 直接 `GET /csMessages` 不带 Cookie：401/404，不泄露任何消息
- [ ] 篡改 Cookie 值：404
- [ ] 非管理员访问 `/cs/sessions`：403
- [ ] 过期会话：公开接口 404，控制台显示已关闭
- [ ] 插件禁用再启用：既有会话仍可读（不因 stop 丢数据）
