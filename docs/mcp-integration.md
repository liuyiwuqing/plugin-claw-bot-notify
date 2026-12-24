# MCP 接入

本插件通过 `com.xhhao.clawbotnotify.mcp` 包向 Halo MCP Server 暴露微信公众号通知与 AI 助手工具。

## 依赖与注册

- `build.gradle`：`ext.mcpServerApiVersion = '1.5.0'`，`compileOnly` 与 `testImplementation` 引入 `run.halo.mcpserver:api`。
- `plugin.yaml`：`spec.pluginDependencies` 追加可选依赖 `"mcp-server?": ">=1.5.0 & <2.0.0"`（与 `ai-foundation` 并存）。
- `ClawBotMcpConfiguration`：`@ConditionalOnClass(name = "run.halo.mcpserver.api.McpToolProvider")` 条件注册 `McpToolSupport` 与 `ClawBotMcpToolProvider`。

## 工具清单（11 个，只读 7 个）

| 工具 | 只读 | 说明 |
| --- | --- | --- |
| `get_clawbot_binding` | 是 | 查询公众号绑定状态、二维码会话与连接状态 |
| `list_clawbot_deliveries` | 是 | 分页查询通知投递记录 |
| `list_clawbot_commands` | 是 | 分页查询入站指令记录，支持 `type`、`result`（`NEEDS_REVIEW` 展开为 UNKNOWN/PARTIAL/EXECUTING） |
| `get_clawbot_command` | 是 | 查询指令详情，含解密后的 markdown 与草稿预览 |
| `list_clawbot_sessions` | 是 | 分页查询客服会话，可按状态过滤 |
| `get_clawbot_session` | 是 | 查询会话详情与最近消息（最多 50 条） |
| `reply_clawbot_session` | 否 | 回复客服会话，`clientMessageId` 需匹配 `[A-Za-z0-9_-]{8,64}` |
| `close_clawbot_session` | 否 | 关闭会话，幂等 |
| `get_clawbot_assistant_runtime` | 是 | 查询 AI 助手运行时：模型与 CLI 可用性、保留与清理状态 |
| `retry_clawbot_cli_setup` | 否 | 重试托管 CLI 运行环境安装 |
| `test_clawbot_delivery` | 否 | 发送测试通知，需绑定已启用 |

## 约定

- 所有操作以 MCP 身份执行：读取类工具使用 `mcp` 用户名查询指令详情，回复会话时 `actor` 记为 `mcp`。
- 输出经 `McpViews` 白名单投影，隐藏 token、游标、原始上游 ID 与 Secret 名称；时间字段保留 ISO 字符串，空值不输出。
- 失败沿用 `McpToolSupport` 错误映射：400/422 → `INVALID_ARGUMENT`，404 → `NOT_FOUND`，409 → `CONFLICT`，403 → `FORBIDDEN`，超时 → `TOOL_TIMEOUT`，其他 → `INTERNAL`（不泄漏异常正文）。
- 权限由 MCP Server 统一控制，插件内使用 `Mono.just(true)` 占位。

## 验证

```bash
./gradlew test --tests 'com.xhhao.clawbotnotify.mcp.*' -q \
  -x processResources -x processUiResources -x processManagedCliResources
```

`classes` 依赖前端与托管 CLI 资源任务，本地只跑 Java 测试时需跳过。
