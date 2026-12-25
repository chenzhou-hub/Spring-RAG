# zc-rag · 私有知识库问答系统

基于 Spring AI 的私有化 RAG 知识库：管理员上传文档，用户登录后按配额提问，系统给出**带来源标注、无依据则拒答**的答案，并支持 ChatGPT 式多会话记忆。内置邮箱验证码登录、角色权限、配额、限流、熔断与人机校验，适合团队内部知识库使用。

架构与实现细节见 [ARCHITECTURE.md](ARCHITECTURE.md)。

## 技术栈

| 层次 | 选型 |
|---|---|
| 运行时 / 框架 | JDK 21 + Spring Boot 4.2.1 + Spring AI 2.1.1 |
| 聊天模型 | DeepSeek（`deepseek-chat`，OpenAI 兼容，需自备 API Key） |
| Embedding | Ollama `bge-m3`（1024 维，本地运行） |
| 向量库 | PostgreSQL 16 + pgvector（HNSW / cosine_distance） |
| 缓存 / 会话 / 配额 / 记忆 | Redis 7 |
| 文档解析 | Apache Tika |
| 限流熔断 | Sentinel 原生 |
| 安全 | Spring Security + HttpOnly Cookie Session |
| 前端 | 原生 HTML / CSS / JS（单页，响应式） |

---

## 一、环境准备

1. **JDK 21**（构建与运行，需指向 21，不要用 17）
2. **Docker Desktop**（运行 PostgreSQL + Redis）
3. **Ollama**（本地跑 embedding 模型），安装后拉取模型：
   ```
   ollama pull bge-m3
   ```
4. **Maven**（打包或源码运行）
5. 一个 **DeepSeek API Key**，以及用于发验证码的 **SMTP 邮箱授权码**（如 QQ / 新浪邮箱）

---

## 二、配置

复制示例配置并填写真实值：

```powershell
Copy-Item .env.example .env
```

编辑 `.env`，至少填写：

| 变量 | 说明 |
|---|---|
| `DEEPSEEK_API_KEY` | DeepSeek API Key（必填） |
| `SMTP_HOST` / `SMTP_PORT` | SMTP 服务器，如 `smtp.sina.com` / `465`（SSL） |
| `SMTP_USER` / `SMTP_PASSWORD` | 发信邮箱与授权码（不是登录密码） |
| `ADMIN_EMAILS` | 管理员邮箱，逗号分隔；这些邮箱登录后可上传/删除文档且配额无限 |
| `AUTH_DEV_MODE` | 开发期可设 `true`（验证码打到日志、不发邮件）；**正式使用必须设 `false`** |
| `DAILY_CHAT_LIMIT` | 普通用户每日提问次数，默认 `10` |

公网部署时按需开启（详见第五节）：

| 变量 | 说明 |
|---|---|
| `TRUST_PROXY` | 经反代/内网穿透时设 `true`，才信任 `X-Forwarded-For` 获取真实 IP |
| `ALLOWED_ORIGINS` | 允许的来源，留空则校验同源 |
| `TURNSTILE_ENABLED` | 是否开启 Cloudflare 人机校验 |
| `TURNSTILE_SITE_KEY` / `TURNSTILE_SECRET_KEY` | Turnstile 密钥对 |

> `.env` 已被 `.gitignore` 忽略，**不会提交到 Git**。请勿把真实密钥写进任何会入库的文件。

---

## 三、启动

### 方式 A：一键启动（Windows，推荐）

双击项目根目录的 **`start.bat`**，它会自动依次完成：

1. 启动 Docker Desktop（若未运行）
2. `docker compose up -d` 拉起 PostgreSQL + Redis 并等待健康
3. 检查/启动 Ollama
4. 加载 `.env`、用 JDK 21 启动应用（默认跑已打包的 jar）

启动窗口会显示应用日志，关闭窗口即停止服务。

### 方式 B：手动分步启动

```powershell
docker compose up -d
./run.ps1              # 跑已打包的 jar（快）
./run.ps1 -Dev         # 或走 mvn spring-boot:run（改了 Java 代码时用）
```

### 方式 C：打包后运行

```powershell
mvn package -DskipTests
./run.ps1
```

> 改了 Java 代码后，若用 jar 模式需先重新 `mvn package`，或用 `./run.ps1 -Dev` 直接源码运行。

### 验证

浏览器打开 `http://localhost:8080`，或检查健康接口：

```
GET http://localhost:8080/actuator/health   → {"status":"UP"}
```

---

## 四、使用说明

1. **登录**：输入邮箱 → 获取验证码（开发模式看应用日志，正式模式收邮件）→ 输入验证码登录。登录态有效期 7 天。
2. **提问**：在输入框输入问题发送；答案带「来源：文件名 / 章节」标注，知识库中无依据时会明确回答「知识库中未找到相关内容」。
3. **多会话**：点「＋ 新对话」开启新会话，旧对话保留在「最近对话」列表，可随时切换回来继续聊；每人最多保留最近 10 个会话。
4. **管理员上传文档**（仅 `ADMIN_EMAILS` 中的邮箱）：切到「知识库」标签 → 上传 PDF / Word / TXT / MD（≤20MB）。系统按内容 SHA-256 去重，同一文件不会重复入库。
5. **删除文档**：在「知识库」标签的文档列表点删除，会同时删除向量与元数据。

> 切分规则升级后，删除旧文档并重新上传即可按新规则重建向量。

---

## 五、公网访问（可选）

本地服务默认只能本机访问。要发给别人用，可用内网穿透（以 cpolar 为例）：

1. 在 [cpolar](https://www.cpolar.com) 注册并安装 Windows 客户端，配置 authtoken：
   ```
   ./run-cpolar.ps1 <你的-authtoken>
   ```
2. cpolar 以 Windows 服务运行，自动建立指向 `8080` 的 HTTPS 隧道；打开 `http://127.0.0.1:9200` 登录查看公网域名（形如 `https://xxxx.cpolar.top`）。
3. 若开启了 Turnstile，把该域名加入 widget 的 Allowed Hostnames。
4. 把公网链接发给使用者。

**公网发布务必检查**：
- `AUTH_DEV_MODE=false`（否则验证码会打进日志，任何人都能拿码登录）
- `TRUST_PROXY=true`（否则 IP 限流会把所有访客当成 `127.0.0.1`）
- 开启 Turnstile 人机校验，防机器人刷验证码
- `ADMIN_EMAILS` 只保留可信管理员邮箱

> 免费版隧道域名重启后可能变化，需要同步更新 Turnstile 白名单并重新发链接；正式对外建议改用固定域名 + 云服务器。

---

## 六、数据与持久化

- PostgreSQL 与 Redis 数据均存在 Docker 命名卷（`zc-rag_zcrag-pgdata`、`zc-rag_zcrag-redisdata`），重启电脑或重复运行 `start.bat` 数据都保留。
- Redis 默认 RDB 快照；其中存的是登录态、验证码、配额、会话记忆等带 TTL 的临时数据，丢失最多需重新登录，不影响知识库文档。
- **切勿执行 `docker compose down -v`**（`-v` 会删除数据卷，清空全部数据）。日常用 `docker compose down`（不带 `-v`）或 `start.bat` 都是安全的。

---

## 七、主要 API

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| GET | `/api/auth/config` | 公开 | 前端人机校验配置 |
| POST | `/api/auth/send-code` | 公开 | 发送邮箱验证码 |
| POST | `/api/auth/verify-code` | 公开 | 校验并登录（设 Cookie） |
| POST | `/api/auth/logout` | 任意 | 退出登录 |
| GET | `/api/auth/me` | 登录 | 当前用户与配额 |
| POST | `/api/v1/chat` | 登录 | 提问 `{question, sessionId?}` |
| GET / POST | `/api/v1/conversations` | 登录 | 会话列表 / 新建会话 |
| GET / DELETE | `/api/v1/conversations/{id}` | 登录 | 会话消息 / 删除会话 |
| GET | `/api/v1/documents` | 登录 | 文档列表 |
| POST | `/api/v1/documents/upload` | 管理员 | 上传文档 |
| DELETE | `/api/v1/documents/{docId}` | 管理员 | 删除文档 |
| GET | `/actuator/health` | 公开 | 健康检查 |

---

## 八、常见问题

- **启动报 `UnsupportedClassVersionError`**：JDK 版本不对，需 JDK 21。
- **收不到验证码**：检查 SMTP 配置与授权码；开发期可设 `AUTH_DEV_MODE=true` 让验证码打到日志。
- **登录成功但马上掉线**：公网 HTTPS 下 Cookie `Secure` 生效，确认通过 HTTPS 访问，且 `TRUST_PROXY=true`。
- **问答说「知识库中未找到相关内容」**：检索阈值 `similarity-threshold` 默认为 `0.45`，或文档尚未入库/切分效果不佳，可先确认文档列表存在该文档。
- **改了代码不生效**：jar 模式需重新 `mvn package`，或用 `./run.ps1 -Dev`。
- **开机后如何一键启动**：双击 `start.bat`（cpolar 隧道会随 Windows 服务自启）。

---

## 许可证

[MIT](LICENSE)
