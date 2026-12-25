# zc-rag 架构与逻辑说明

私有化部署的 RAG 知识库问答系统：用户通过邮箱验证码登录，管理员上传文档入库，普通用户按每日配额提问，系统基于 pgvector 检索 + DeepSeek 生成带来源标注的答案，并支持 ChatGPT 式多会话记忆。整体带完整的认证、限流、熔断与安全防护。

---

## 1. 技术栈

| 层次 | 选型 | 版本 |
|---|---|---|
| 运行时 | JDK | 21 |
| 框架 | Spring Boot | 4.2.1 |
| AI 框架 | Spring AI | 2.1.1 |
| 聊天模型 | DeepSeek (`deepseek-chat`，OpenAI 兼容) | 云端付费 |
| Embedding | Ollama `bge-m3`（1024 维，本地） | 本地免费 |
| 向量库 | PostgreSQL 16 + pgvector（HNSW / cosine_distance） | 本地 |
| 缓存 / 会话 / 配额 / 记忆 | Redis 7 | 本地 |
| 文档解析 | Apache Tika | — |
| 熔断限流 | Sentinel 原生（无 Spring Cloud Alibaba） | 1.8.10 |
| 安全 | Spring Security | Boot 管理 |
| 前端 | 原生 HTML / CSS / JS（单页，响应式） | — |

### 核心技术方案一览

| 技术 | 实现位置 | 说明 |
|---|---|---|
| **结构感知切分** | `StructuredDocumentSplitter` | 识别标题层级 / 表格 / 列表 / 中文句子边界，表格与列表整块不拆，jtokkit 精确 token 计数 |
| **Contextual Prefixing** | `StructuredDocumentSplitter` | 每个 chunk 前置「文档 + 章节路径」前缀，提升检索命中率 |
| **Small-to-Big 检索** | `RagRetriever` | 小块精准召回后，按 `doc_id + chunk_index` 扩展相邻块再喂给模型，避免跨块语义断裂 |
| **Grounded Prompt / 来源标注** | `LlmClient` | 只依据参考资料作答、注明来源、无依据时明确拒答 |
| **多会话记忆** | `ConversationService` + `RedisChatMemory` | ChatGPT 式多会话，上下文与检索资料隔离 |
| **邮箱 OTP + Redis Session** | `AuthService` + `SessionAuthFilter` | HttpOnly Cookie，角色由服务端判定 |
| **多层防护** | `SecurityConfig` / `IpRateLimiter` / `TurnstileService` / `DailyQuotaService` / `SentinelConfig` | 鉴权、IP 限流、人机校验、每日配额、Sentinel 流控熔断 |

---

## 2. 总体架构

```
                        浏览器（自适应：桌面 / 平板 / 手机）
                                    │
                        ┌───────────┴───────────┐
                        │  Spring Security 过滤链 │
                        │  OriginCheckFilter     │  ← 跨站 Origin 校验
                        │  SessionAuthFilter     │  ← Cookie → Redis 还原身份
                        └───────────┬───────────┘
                                    │
                        ┌───────────┴───────────┐
                        │  SentinelWebInterceptor│  ← /api/** 全局 QPS 流控
                        └───────────┬───────────┘
                                    │
        ┌───────────────┬───────────┴───────────┬────────────────┐
        ▼               ▼                       ▼                ▼
  AuthController   DocumentController      RagController    (actuator)
  登录/配额/会话    文档入库/删除/重建       聊天/多会话
        │               │                       │
        ▼               ▼                       ▼
   AuthService     DocumentService         RagService
   DailyQuota      StructuredDocument      ├─ DailyQuotaService（配额）
   IpRateLimiter   Splitter                ├─ ConversationService（会话索引）
   Turnstile       ├─ TikaDocumentReader   └─ LlmClient（Sentinel 注解）
        │          └─ VectorStore.add           ├─ RagRetriever（Small-to-Big）
        │               │                       └─ RedisChatMemory（会话记忆）
        │               ▼                              │
        │        PostgreSQL(vector_store) ◄────────────┘
        │        PostgreSQL(rag_document)
        └──────► Redis（OTP / session / 配额 / IP 限流 / 会话记忆）
                                                       │
                                          DeepSeek ◄────┘（生成答案）
                                          Ollama bge-m3 ◄──（向量化）
```

### 一次提问的完整链路

1. 浏览器带 `ZCRAG_SESSION` Cookie 请求 `POST /api/v1/chat`
2. `OriginCheckFilter` 校验来源同源 → `SessionAuthFilter` 读 Cookie 查 Redis 还原 `Authentication`
3. 未登录在 Security 层直接返回 401（不进入 Controller）
4. `SentinelWebInterceptor` 做全局 QPS 流控（`POST:/api/v1/chat` 20 QPS）
5. `RagController` → `ConversationService.resolveForChat()` 确定/创建 `sessionId`
6. `RagService.chat()`（`@SentinelResource("chatByUser")` 每用户 15 次/分钟）→ `DailyQuotaService.consume()` 扣每日配额
7. `LlmClient.generate()`（`@SentinelResource("llmCall")` 带降级）：
   - `RagRetriever.retrieve()`：向量召回 → Small-to-Big 邻居扩展 → 拼带来源标注的上下文
   - 从 `RedisChatMemory` 取该会话历史消息
   - 组装 `SystemMessage + 历史 + 带上下文的用户问题` 调 DeepSeek
   - 把干净的「用户问题 + 助手回答」写回 `RedisChatMemory`
8. 更新会话标题（首条问题截断）、刷新会话活跃时间、更新前端配额条

---

## 3. 模块详解

### 3.1 认证与授权（`com.zcrag.auth`）

**邮箱 OTP 登录（Redis 驱动）**

- `send-code`：IP 限流（3/分钟、30/天）→ Turnstile 人机校验（可选）→ 60 秒冷却 → 生成 6 位码存 Redis（5 分钟有效）→ 发邮件或开发模式打日志
- `verify-code`：IP 限流（10/分钟）→ 校验验证码（最多错 5 次）→ 签发随机 token 存 Redis（`auth:session:{token}` = `email|role`，7 天）→ 设 `HttpOnly` Cookie `ZCRAG_SESSION`（生产 `Secure`、开发非 `Secure`）
- `logout`：删 Redis session + 清 Cookie
- `me`：解析 session，返回角色与配额信息；未登录返回 HTTP 401

**角色与权限**

- 管理员：`ADMIN_EMAILS` 逗号分隔，登录时判定并写入 session role 为 `ROLE_ADMIN`，可上传/删除/重建文档，且**每日配额无限**
- 普通用户：`ROLE_USER`，仅可查看文档列表与提问
- `SecurityConfig` 权限矩阵：

| 路径 | 权限 |
|---|---|
| `/`, `/index.html`, `/assets/**`, `/api/auth/**`, `/actuator/health` | 放行 |
| `GET /api/v1/documents` | authenticated |
| `POST /api/v1/documents/upload` | `ROLE_ADMIN` |
| `DELETE /api/v1/documents/**` | `ROLE_ADMIN` |
| `/api/v1/chat`, `/api/v1/conversations/**` | authenticated |

**多层安全防护**

| 组件 | 作用 |
|---|---|
| `OriginCheckFilter` | 有 `Origin` 头时校验与 `Host` 同源或命中 `ALLOWED_ORIGINS`，拒绝返回 403，防 CSRF |
| `IpRateLimiter` | Redis 固定窗口按 IP 限流；默认只读 `getRemoteAddr()`，`TRUST_PROXY=true` 才信 `X-Forwarded-For` |
| `TurnstileService` | 可插拔 Cloudflare Turnstile，`TURNSTILE_ENABLED` 控制，未开启直接放行 |
| `DailyQuotaService` | 按邮箱按天计数 `auth:quota:{email}:{date}`；普通用户 10 次/天，管理员无限；TTL 到次日零点 |
| `SessionAuthFilter` | 从 Cookie 读 token，查 Redis 还原身份，注入 `SecurityContextHolder` |

> 关键设计：身份完全由服务端 session 判定，`ChatRequest` 不再信任客户端传来的 `userId`，避免越权与配额绕过。

### 3.2 文档入库（`com.zcrag.document`）

**幂等与事务**

- 内容 SHA-256 作为 `doc_id` 与唯一键；相同文件重复上传直接返回 `dedup: true`，不重复向量化
- `ingest()` / `delete()` 均 `@Transactional(rollbackFor = Exception.class)`，包住 `vectorStore.add()` 与元数据写库，避免中途失败留下部分块
- 删除用 `vectorStore.delete(eq("doc_id", docId))` + 删除元数据行

**结构化切分（`StructuredDocumentSplitter implements DocumentTransformer`）**

结构感知切分 + Contextual Prefixing，以纯 Java 实现，不依赖 GPU/重模型（与检索端 Small-to-Big 配合，见 3.3）：

1. **结构解析**：识别标题层级（`第X章` / `1.1` / `一、` / Markdown `#`）、表格块、列表项、中文句子边界，维护标题路径栈
2. **语义单元**：表格整块、列表项作为原子单元不拦腰拆；正文按中文标点 `。！？；` 断句
3. **token 预算组装**：jtokkit（`CL100K_BASE`）精确计数，`chunkSize=600` / `overlap=120`，超长单元按 token 硬切兜底
4. **元数据丰富**：每块前置「文档 + 章节路径」前缀（Contextual Prefixing），并写 `section` / `chunk_index` / `total_chunks` / `parent_document_id`

> 切分规则升级后，删除旧文档并重新上传即可按新规则重建向量（SHA-256 去重基于文件内容，重传同名但内容变化的文件会视为新文档；若内容完全不变需先删除再上传）。

### 3.3 RAG 检索与问答（`com.zcrag.rag`）

**Small-to-Big 检索（`RagRetriever`）**

核心思想：**小块用于精准召回，大块（相邻块合并）用于喂给模型生成**——既保留细粒度检索精度，又避免答案跨块时被拦腰截断。实现分四步：

1. **小块精准召回**：向量检索 `topK*4`（至少 20）个候选，按相似度降序（pgvector `score` 越大越相关）
2. **选种子块**：取前 `topK=5` 个高相关块作为种子
3. **按 `doc_id + chunk_index` 扩展相邻块**：对每个种子块，取其同一文档内前后各 `neighborExpand=1` 个相邻块（优先从已召回集合取，缺失则带 `doc_id` 过滤条件补查该文档全部块），从而把被切分器拆开的上下文重新拼回去，保证跨块语义完整
4. **组装大上下文**：按 `doc_id / chunk_index` 排序去重，按 `maxContextTokens=3000` 预算裁剪，每块拼上「来源：文件名 / 章节」标注，作为最终喂给 LLM 的参考资料

> 与 3.2 的「结构感知切分 + Contextual Prefixing」配合：切分时记录 `doc_id` / `chunk_index` / `section`，检索时才能精确按 `doc_id + chunk_index` 找回相邻块——两者是一套 Small-to-Big 方案的两半。

**生成（`LlmClient`）**

- Grounded System Prompt：只依据参考资料作答、关键结论注明来源、无依据时明确说「知识库中未找到相关内容」、结合对话历史理解指代
- 历史消息与检索上下文分离：上下文只进入本次调用，不写入记忆；记忆只存干净的「用户问题 + 助手回答」，避免上下文污染

**多会话记忆（ChatGPT 式）**

| 组件 | 职责 |
|---|---|
| `ConversationService` | 会话索引（ZSET 按活跃时间排序）、每用户最多保留最近 10 个会话、标题取首条问题、归属校验 |
| `RedisChatMemory` | 实现 Spring AI `ChatMemory`，单会话保留最近 20 条消息（10 轮），Base64 行格式存 Redis List |

- 一个对话 = 一个会话；新建对话时旧对话保留在列表可切换继续；超过 10 个才淘汰最旧
- 所有会话 key 带 `email` 前缀，接口校验 ZSET 归属，跨用户访问返回 400
- 会话记忆 TTL 7 天，与登录态同寿

### 3.4 限流与熔断

**Sentinel（`config/SentinelConfig`）**

- `SentinelWebInterceptor` 拦截 `/api/**`，资源名 = `HTTP方法:BEST_MATCHING_PATTERN`（支持 `{sessionId}` 路径变量模板）；超限返回 HTTP 429 JSON
- `@SentinelResource` 注解保护 `chatByUser`（每用户 15 次/分钟）、`llmCall`（慢调用比例降级 + blockHandler/fallback 兜底文案）
- 规则集中在 `application.yml` 的 `app.sentinel`：

| 资源 | 类型 | 阈值 |
|---|---|---|
| `POST:/api/v1/chat` | 全局 QPS | 20 |
| `POST:/api/v1/documents/upload` | 全局 QPS | 3 |
| `GET:/api/v1/conversations` | 全局 QPS | 30 |
| `POST:/api/v1/conversations` | 全局 QPS | 10 |
| `GET:/api/v1/conversations/{sessionId}/messages` | 全局 QPS | 30 |
| `DELETE:/api/v1/conversations/{sessionId}` | 全局 QPS | 10 |
| `chatByUser` | 参数流控（paramIdx=0 用户邮箱） | 15 次/60 秒 |
| `llmCall` | 慢调用比例降级 | 30s 超时、慢比例 0.5、窗口 30s |

### 3.5 前端（`static/`）

单页应用，`app.js` 原生 JS 实现：

- **登录页**：邮箱 → 验证码两步，倒计时重发，Turnstile 人机组件按需加载
- **主界面**：侧栏（用户信息、配额条、＋新对话、最近对话列表、管理员文档管理、退出）+ 聊天区（Markdown 轻量渲染、加载态）
- **上传进度条**：`XMLHttpRequest.upload.onprogress` 分「上传中 N%」「上传完成，正在解析入库…」两阶段
- **响应式**：桌面固定侧栏；≤900px 抽屉侧栏 + 遮罩；≤600px 手机紧凑布局、输入框 16px 防 iOS 缩放、safe-area 适配

---

## 4. 数据存储设计

### PostgreSQL（`zcrag` 库）

| 表 | 用途 | 关键字段 |
|---|---|---|
| `vector_store` | pgvector 向量表（Spring AI 自动建表） | `embedding vector(1024)`、HNSW 索引、`metadata jsonb`（含 `doc_id`/`filename`/`section`/`chunk_index`/`total_chunks`） |
| `rag_document` | 文档元数据（`schema.sql` 启动执行 `mode: always`） | `doc_id` PK、`sha256` UNIQUE、`filename`、`description`、`chunk_count`、`created_at` |

### Redis（端口 6380）

| Key 模式 | 类型 | TTL | 用途 |
|---|---|---|---|
| `auth:otp:{email}` | String | 300s | 登录验证码 |
| `auth:attempts:{email}` | String | 300s | 验证码错误次数 |
| `auth:cooldown:{email}` | String | 60s | 重发冷却 |
| `auth:session:{token}` | String | 7d | 登录态 `email\|role` |
| `auth:user-sessions:{email}` | Set | 7d | 用户所有 token |
| `auth:quota:{email}:{date}` | String | 至次日零点 | 每日提问计数 |
| `auth:ip:{scope}:{ip}:{window}` | String | 窗口时长 | IP 限流计数 |
| `chat:idx:{email}` | ZSET | 7d | 会话索引，score=活跃时间，最多 10 个 |
| `chat:title:{email}:{sessionId}` | String | 7d | 会话标题 |
| `chat:conv:{email}:{sessionId}` | List | 7d | 会话消息（Base64 行格式，最多 20 条） |

---

## 5. API 清单

统一响应格式 `ApiResponse<T>`：`{ "code": 0, "message": "ok", "data": ... }`；异常由 `GlobalExceptionHandler` 映射为 400 / 401 / 403 / 429 / 500。

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/auth/config` | 公开 | 返回 `turnstileEnabled` / `turnstileSiteKey` / `devMode` |
| POST | `/api/auth/send-code` | 公开 | 发送邮箱验证码 |
| POST | `/api/auth/verify-code` | 公开 | 校验验证码并设 Cookie |
| POST | `/api/auth/logout` | 任意 | 退出登录 |
| GET | `/api/auth/me` | 登录 | 当前用户角色与配额，未登录 401 |
| POST | `/api/v1/chat` | 登录 | 提问，body `{question, sessionId?}`，返回 `{answer, userId, sessionId}` |
| GET | `/api/v1/conversations` | 登录 | 最近 10 个会话 |
| POST | `/api/v1/conversations` | 登录 | 新建会话 |
| GET | `/api/v1/conversations/{id}/messages` | 登录 | 会话历史消息 |
| DELETE | `/api/v1/conversations/{id}` | 登录 | 删除会话 |
| GET | `/api/v1/documents` | 登录 | 文档列表 |
| POST | `/api/v1/documents/upload` | 管理员 | multipart 上传（≤20MB） |
| DELETE | `/api/v1/documents/{docId}` | 管理员 | 删除文档及向量 |
| GET | `/actuator/health` | 公开 | 健康检查（mail 已禁用） |

---

## 6. 配置项说明

`application.yml` + `.env`（`run.ps1` 启动时加载 `.env` 到进程环境变量，`.env` 已被 `.gitignore` 忽略）：

| 配置 | 默认 | 说明 |
|---|---|---|
| `DEEPSEEK_API_KEY` | 必填 | DeepSeek API Key |
| `OLLAMA_BASE_URL` | `http://localhost:11434` | Ollama 地址（bge-m3 embedding） |
| `DB_URL` / `DB_USER` / `DB_PASSWORD` | `localhost:5432/zcrag` | PostgreSQL |
| `REDIS_HOST` / `REDIS_PORT` | `localhost:6380` | Redis |
| `SMTP_HOST` / `PORT` / `USER` / `PASSWORD` | — | 新浪邮箱 465 SSL 隐式加密；需显式设置 From |
| `AUTH_DEV_MODE` | `true` | true=验证码打日志不发邮件；生产设 `false` |
| `ADMIN_EMAILS` | `admin@example.com` | 管理员邮箱，逗号分隔 |
| `DAILY_CHAT_LIMIT` | `10` | 普通用户每日提问上限 |
| `TRUST_PROXY` | `false` | 经 Nginx 反代时设 true 才读 `X-Forwarded-For` |
| `ALLOWED_ORIGINS` | 空 | 逗号分隔允许来源，空则同源校验 |
| `TURNSTILE_ENABLED` / `SITE_KEY` / `SECRET_KEY` | `false` | Cloudflare 人机校验 |
| `app.rag.chunk-size` / `chunk-overlap` | `600` / `120` | 切分 token 预算 |
| `app.rag.top-k` / `similarity-threshold` | `5` / `0.45` | 召回种子数与相似度阈值 |
| `app.rag.contextual-prefix` / `neighbor-expand` / `max-context-tokens` | `true` / `1` / `3000` | 上下文前缀 / 邻居扩展 / 上下文预算 |
| `app.chat.max-conversations` / `max-messages-per-conversation` / `session-ttl-days` | `10` / `20` / `7` | 多会话记忆 |
| `app.auth.session-ttl-days` | `7` | 登录态有效期（Cookie 同为 7 天，不自动续期） |

---

## 7. 启动与部署

- **本地依赖**：`docker compose up -d`（PostgreSQL pgvector + Redis，见 `docker-compose.yml`）
- **启动**：`./run.ps1`（加载 `.env`，JDK21 + `mvn spring-boot:run`）
- **打包运行**：`mvn package -DskipTests` 后用 `D:\software\jdk21\bin\java.exe -jar target/zc-rag-0.1.0-SNAPSHOT.jar`
- **公网加固清单**：`AUTH_DEV_MODE=false`、`TRUST_PROXY=true`、`ALLOWED_ORIGINS` 配域名、`TURNSTILE_ENABLED=true` 并配 sitekey/secretkey、Nginx + HTTPS
