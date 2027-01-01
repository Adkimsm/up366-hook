# up366-hook

面向天学网 Android 客户端（`com.up366.mobile`）的 **LSPosed 运行时模块**：在目标 App 进程内做只读观察
（桥调用、WebView 页面、网络、题包解析、答案索引），并通过注入到目标进程的只读面板查看结果。
在只读能力之上，模块还提供默认关闭的可选自动化（一键填答、听力快进并交卷、速度档位）。

> 仅供学习与研究使用，严禁商用。本仓库不包含、不分发天学网 APK；集成版客户端由使用者通过
> GitHub Actions 按需生成，生成产物仅保存在其 Actions Artifact 中。

---

## 1. 功能

| 能力 | 说明 | 默认 |
|---|---|---|
| Activity / 进程观察 | Hook `Instrumentation#callActivityOnCreate`、`Application#onCreate` | 开 |
| 注入式只读面板 | 悬浮按钮 + 固定尺寸面板（DecorView 兄弟 View）：常驻热操作行（填答 / 快进 / 停止 / 单词 PK）+ 答案 / 自动化 / 开关 / 诊断 / 工具 标签页，随系统深浅色 | 开 |
| WebView 与 JS 桥观察 | 页面加载、`addJavascriptInterface`、桥调用与同步/异步结果关联、原生→页面音频回调 | 关 |
| 只读 WebView 探针 | `file://` 页面 DOM 结构、真实组件选择器、渲染完成重试、iframe | 关 |
| 网络观察 | OkHttp 动态代理拦截，记录请求/响应元数据与截断正文 | 关 |
| 题包解析（只读） | 翻页题包 `questionData.js`（含 `.u3enc` / `encr` 解密与 `page1.js`），以及通用作答的 `paper.xml` / `correctAnswer.xml`（单选、多选、判断、填空、七选五、整句翻译/改写/默写/问答等常见题型，含 `.u3enc` 透明解密） | 关 |
| 本地答案索引（只读） | 从题包提取答案，建立 SQLite 索引（目标 App 私有目录） | 关 |
| 开发者工具（只读） | 对当前页面执行 DOM 概要 / 计算样式 / 门控概览；原生音频回调列表 | 面板内按钮 |
| 一键填答 | 用本地答案索引在答题层点击选项（程序化点击绕过页面 CSS 禁用），支持控分（按目标错题数随机选错）；快进运行中的填答会并入快进并先于自动交卷 | 关 |
| 听力快进并交卷 | 加速播放 + 压缩页面等待 + 重试「听完」回调，全部解锁后自动提交；运行中可重复点击重启，可随时停止 | 关 |
| 单词 PK 跳过（独立） | 不依赖题包解析与答案索引，直接读取 PK 页面 Vue 2 组件状态完成选择题（`.u3-pk-core`）与拼写（`.u3-spell`）自动作答，支持安全压缩动画、正确率/间隔调节及提交用时伪装 | 关 |
| 百舸争流跳过（独立） | 不依赖题包解析与答案索引，直读百舸争流 Cocos Creator 3.8 场景 `AnswerArea._answerIndex` 自动作答与切题，支持安全压缩动画、正确率与间隔调节 | 关 |
| 速度档位 | 关闭 / 标准 / 快速 / 极限，统一控制播放倍速、页面时钟倍速、等待压缩与重试间隔 | 快速 |

详细的设计、边界与真机证据见仓库本地文档（不随仓库分发）。

---

## 2. 构建

```bash
./gradlew :module:testDebugUnitTest :module:assembleDebug
```

产物：`module/build/outputs/apk/debug/module-debug.apk`（纯 LSPosed 模块，无独立 App UI、无 Provider、无 `exported` 组件）。

发布构建需要本地 `keystore.properties`（指向签名 keystore，不入库；缺省时 release 包不签名）：

```bash
./gradlew :module:assembleRelease
```

产物：`module/build/outputs/apk/release/module-release.apk`，发布到 LSPosed 模块仓库的是这个包。

| 项 | 值 |
|---|---|
| 模块包名 | `io.github.adkimsm.up366.hook` |
| 目标 App | `com.up366.mobile` |
| compileSdk / targetSdk | 36 |
| minSdk | 26 |
| 目标 ABI | `arm64-v8a` |
| Xposed API | `de.robv.android.xposed:api:82`（`compileOnly`） |

安装后在 LSPosed 中启用模块，**作用域只勾选 `com.up366.mobile`**。

### 手动构建集成客户端

在 **Actions → Build integrated client → Run workflow** 选择分支和参数后运行：

- `module_source`：
  - `release`（默认）：直接从 `Adkimsm/up366-hook` 最新 Release（或由 `module_tag` 指定的 tag，如 `v0.5.0`）拉取已签名的 `module-release.apk`，跳过模块测试与编译，**无需配置发布签名 Secrets**（Fork 仓库也可直接运行）；
  - `build`：对当前分支运行模块测试、编译并使用第 6 节的发布签名 Secrets 签名独立模块。
- `module_tag`（可选）：`module_source=release` 时指定要拉取的 Release tag，留空默认拉取最新正式 Release。

工作流会在一次任务中：

1. 获取并校验独立模块 APK（`release` 模式校验 Release 资产摘要、APK 签名、包名且非 debuggable；`build` 模式跑单测并签名构建）；
2. 优先从 GitHub Actions 缓存恢复 [固定版本客户端](config/up366.json)，未命中或校验失败时从官网 CDN 下载并存入缓存；**即使命中缓存，每次仍会完整校验**大小、SHA-256、签名证书、包名和版本；
3. 优先从 GitHub Actions 缓存恢复 [固定版本 NPatch CLI](config/npatch.json)（命中后同样校验 SHA-256，未命中则下载并缓存），将模块内置到客户端：集成模式、NPatch 默认签名、Extreme 签名校验，保持包名 / 应用名称 / 版本号 / targetSdk 不变；
4. 校验集成 APK 的签名、NPatch 配置、嵌入模块哈希和嵌入原包哈希；
5. 只上传集成产物到 Artifact（原版客户端与 NPatch CLI 仅保存在仓库私有 Actions Cache 中，按配置版本与 SHA-256 精确匹配，不随代码仓库或 Artifact 分发）。

Artifact 包含：

```text
up366-<客户端版本>-module-<模块版本>-npatch.apk
up366-<客户端版本>-module-<模块版本>-npatch.apk.sha256
build-info.json
```

`build-info.json` 记录模块来源（`release` / `build`）、版本、提交与 SHA-256（`release` 模式还包含 Release 仓库、tag 与链接），以及客户端和 NPatch 的固定配置。Artifact 保留 7 天。

集成版的使用限制：

- 签名已变为 NPatch 默认证书，**不能覆盖安装官方客户端**，必须先卸载官方版；卸载会清除应用数据。
- 之后不能直接接收官方渠道的覆盖更新，客户端版本需通过更新 `config/up366.json` 后重新构建。
- NPatch `1.1.0` 会把集成版 `minSdk` 提升到 28，因此仅支持 Android 9 及以上。
- NPatch 默认证书是公开的，只适合个人 sideload；如需分发，应改用自建证书。
- 输出框架日志保持 NPatch CLI 的默认开启状态（`1.1.0` 没有关闭参数）。
- CI 只校验包结构、签名、配置和嵌入内容，不代表真机运行验证。仅当 `module_source=build` 时才需要配置第 6 节的发布签名 Secrets。

独立模块 APK 继续由 Release 工作流生成。如需更新客户端基线，先核实新版本和签名证书，再更新 `config/up366.json`；更新 NPatch 时同步更新 `config/npatch.json` 的版本、下载地址、JAR SHA-256 和签名证书 SHA-256。

---

## 3. 测试用的题包样本

部分单元测试（`QuestionDataParserTest`、`AnswerIndexerTest`）依赖一份**运行时题包样本**，它属于第三方内容，
**不随本仓库分发**。默认情况下这两个测试会因为找不到样本而失败，其余测试正常。

如需完整跑通测试：从设备的题包目录把一份题包复制到仓库根目录的 `flipbook/` 下，保持结构：

```text
flipbook/
└── <bookId>/
    ├── <chapterId>/<pageId>/1.html
    ├── <chapterId>/<pageId>/questions/<questionId>/questionData.js
    └── resources/...                       # 页面脚本与样式（供离线分析）
```

测试通过向上查找 `flipbook/` 来定位样本，因此放在仓库根目录即可，不需要额外配置。
`flipbook/`、`data/`、`docs/` 与日志均已加入 `.gitignore`，不会被提交。

通用作答填答的 Vue / DOM 集成测试需要 Node.js 22。在 Gradle 单元测试生成脚本后执行：

```bash
npm ci --prefix module/src/test/js --ignore-scripts --no-audit --no-fund
node --test module/src/test/js/common-answer.test.cjs
```

可在运行 Gradle 测试时设置 `UP366_XML_SAMPLE` 指向本地 XML 题包；运行 Node 测试时设置
`UP366_COMMON_SCRIPTS` 指向通用作答资源的 `assets/scripts/`，额外验证样本整卷和真实选项组件。

---

## 4. 使用

如使用集成版客户端，则无需单独安装模块或启用 LSPosed；卸载官方客户端后直接安装集成 APK 即可，以下功能说明同样适用。

1. 安装 `module-debug.apk`，LSPosed 中启用并只勾选 `com.up366.mobile`。
2. 打开天学网，DecorView 上会出现悬浮「答」按钮（可拖动、位置持久化）；点按展开面板：顶部是常驻热操作行
   （一键填答 / 快进听音 / 停止快进），下方按「答案 / 自动化 / 开关 / 诊断 / 工具」标签页切换，标签选择会记住；
   面板颜色跟随系统深浅色。
3. 在「开关」页按需开启：网络、WebView、桥、探针、题包解析、本地答案索引。
   对通用作答试卷，开启「题包结构解析」后重新进入练习，即可在「答案」页查看本地 XML 中的答案（支持单选、多选、判断、填空、七选五及常见结构化题型）。
   开启「自动填答」后，可用「一键填答」填写通用作答的单选、多选、判断、填空、七选五（M 选 N）与整句翻译/改写/默写/问答题；按题目与空位/选项 ID 匹配，并核对页面保存的答案。
   结果中的 `verified` 为页面已保存的题数；`missing` / `blocked` / `failed` 表示未匹配、不可填写或保存失败。
4. 「工具」页对当前页面执行 DOM 概要 / 计算样式 / 门控概览（只读，不点击、不改 DOM）。
5. 自动化（需先在「开关」页打开对应开关）：
   - 「一键填答」：按本地答案索引在答题层点击选项；快进运行中的填答请求会并入快进、先于自动交卷执行；
   - 「快进听音并交卷」：加速听音、压缩页面等待并自动交卷；运行中可再次点击重启，也可用「停止快进」提前结束；
   - 「单词 PK」：独立功能，无需开启题包解析或答案索引；打开「单词 PK 跳过」开关后，可在 PK 准备页提前启动或在答题页一键启停，在「自动化」页可调节跳过动画、作答间隔、正确率与 PK 伪装用时（跟随「提交时间伪装」开关）；
   - 「百舸争流」：独立功能，无需开启题包解析或答案索引；打开「百舸争流跳过」开关后，进入 `regatta.up366.cn` 游戏页并在「自动化」页点击「开始百舸」，可调节跳过动画、作答/切题间隔与正确率；
   - 「填答控分」：在「自动化」页可设置常规题一键填答的目标错题数（默认全对，可选随机错 1 / 2 / 3 / 5 题）；
   - 「速度档：…」：切换速度档位（关闭 / 标准 / 快速 / 极限）。

日志默认输出 Logcat，标签 `UP366-P0`。可在「开关」页开启「写日志文件」把同样已脱敏的 NDJSON 事件写入
目标 App 私有目录 `files/up366/logs/`；`log_raw_bridge`（默认关，仅调试）会额外写入无法解析的原始回调/状态载荷，
**含业务数据，用完请删除**。超过 Logcat 单行限制的事件会分片输出为 `P0CHUNK id=N part=X/Y ...`。

---

## 5. 隐私边界

- 模块代码只运行在 `com.up366.mobile` 进程内，不声明 `exported` 组件，不监听外部广播，不提供 IPC。
- 答案、题干与凭据不写入默认 Logcat；`uId`/`clientId` 等标识使用不可逆短哈希，Cookie/Token 等字段默认脱敏。
- 面板与开发者工具中的页面结构、题干与选项只存在于目标进程内，不落盘、不写 Logcat。
- 可选的文件日志与原始载荷仅写目标 App 私有目录，清除天学网数据会一并清除。

---

## 6. 发版（维护者）

打 tag 推送后，GitHub Actions（`.github/workflows/release.yml`）会跑测试、构建签名 APK，并同时发布两个 release：

- **主仓库**：tag 为推送的 `v*` tag；
- **LSPosed 镜像仓库** `Xposed-Modules-Repo/io.github.adkimsm.up366.hook`：tag 规范为 `{versionCode}-{versionName}`（如 `1-0.1.0`）。

```bash
git tag -a v0.2.0 -m "changelog（作为 release 正文）"
git push origin v0.2.0
```

- 发版前先改 `module/build.gradle.kts` 里的 `versionCode` / `versionName`；
- release 正文优先取 tag 附注，未写时自动用提交标题生成；
- 顺序上先发主仓库、再发镜像仓库；`MIRROR_TOKEN` 只影响镜像仓库这一步；
- 工作流也支持在 Actions → Release → Run workflow 手动触发，`publish` 不勾选则只构建不发布。

仓库 Secrets（Settings → Secrets and variables → Actions）：

| Secret | 内容 |
|---|---|
| `KEYSTORE_BASE64` | 发布 keystore 的 base64（`base64 -w0 up366-release.jks`） |
| `KEYSTORE_STORE_PASSWORD` | keystore 口令 |
| `KEY_ALIAS` | `up366` |
| `KEY_PASSWORD` | 密钥口令 |
| `MIRROR_TOKEN` | 对镜像仓库有 `Contents: Read and write` 权限的 fine-grained PAT |

---

## 7. 许可证

本项目以 **GNU General Public License v3.0（GPL-3.0）** 发布，完整条款见 [`LICENSE`](LICENSE)。

```
up366-hook — LSPosed module for the Tianxuewang Android client
Copyright (C) 2026  up366-hook contributors

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <https://www.gnu.org/licenses/>.
```
