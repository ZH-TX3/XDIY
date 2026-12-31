# XDIY 改造记录（基于 AVBox / TVBoxOS 系）

这份文件记录本仓库相对上游 AVBox 的改动与已知限制，方便以后接手。

## 改动清单

### 1. 品牌化
- `applicationId` → `com.x.diy.tv`（namespace 仍为 `com.github.avbox.osc`，避免大范围改包）
- 应用名 → `X影视`（三套 strings.xml）
- 图标：`mipmap-*` 五档 PNG 重画（深色渐变底 + 青紫渐变播放三角），`ic_launcher_foreground.xml` 换成矢量三角，`ic_launcher_background` → `#0B1020`
- 签名：`signing/diy.jks`（`gradle.properties` 里 `RELEASE_*` 四项；debug 与 release 都签它）

### 2. 内置推荐源
- `app/src/main/assets/builtin_sources.json`：实测可用的 TVBox 配置源，由 `tools/probe_sources.py` 生成/刷新
- `app/src/main/kotlin/com/github/avbox/osc/api/BuiltinSources.kt`：读 assets，字段容错（可选字段缺省 null）
- 首启灌入：`AppBootstrap.seedBuiltinSourcesIfNeeded()`（`KVKeys.SUBSCRIBE_LIST` 为空时写入，`builtin_sources_seeded` 标记一次；不碰 `API_URL`）
- `ConfigManagePage` 顶部「推荐源」区块：类型标签、站数、加固标签、添加/一键导入、测活状态

### 3. 配置解析增强
- `ConfigContentDecoder`：图片化配置（JPEG/PNG 尾部 base64）、`//` `/* */` 注释、尾逗号
- `ConfigContentDecoder.decode2423`（纯函数）：`2423` 开头 hex 格式，AES-CBC，key 取 `$#..#$`、iv 取末 13 字符，右补 0 到 16 位；真源验证：南风 `yoursmile66/TVBox XC.json`（key=241 iv=1798098677070）真机解出站点
- 图片尾 `8位+**` 标记 + base64（饭太硬真源验证：UA 要 okhttp/*，浏览器 UA 给 HTML 落地页）
- 纯 base64（`eyJ…`）配置
- `ConfigLoader.fetchConfigAsync`：Content-Type 或魔数命中图片时按 bytes 解码
- `ConfigParser.parseApiCollection`：多仓兼容 `urls` 混字符串/对象、`storeHouse`、顶层数组
- `ConfigLandingPage.extractConfigLinks`：HTML 落地页里提取配置链接
- `ConfigLoader`：HTML 落地页自动跟 1 层跳转；`raw.githubusercontent.com` 失败自动走 `gh-proxy.org` / `gh-proxy.com` 镜像（缓存键/日志仍用原 URL）

### 4. 测活
- `tools/probe_sources.py`：并发探测配置源，判 kind / 站点数 / 延迟 / 加固标记，回写 assets
- `sourcedata/SourceProbe.kt` + ConfigManage UI：app 内「全部测活」、单源测活、状态展示

### 5. 兼容性修复（Android 7~11）
- 去掉 `READ/WRITE_EXTERNAL_STORAGE` 的 `android:maxSdkVersion="32"`（XXPermissions 校验要求）
- 加 `<meta-data android:name="ScopedStorage" android:value="true"/>`（XXPermissions 28.3 + targetSdk 37 要求）
- `PermissionHelper`：legacy 分支（SDK<30）用 `ContextCompat` 判断 + `XXPermissions...unchecked()` 绕过库的 targetSdk 合规检查
- `ConfigManageActivity.inForeignTask()`：API < 29 直接返回 false（`RecentTaskInfo.taskId` 是 API 29+ 才有的字段，反射会炸）

### 6. 源加载失败兜底（AppBootstrap）
- `startInit` 改成 while 回退循环：配置失败 → 从订阅列表挑下一个没试过的源（按 builtin_sources 排序、排除 BootGuard 停用项）→ 切源重试，一轮最多 3 次；toast「当前源加载失败，已切换到 XXX」；全失败才进 `Boot.Error`
- `BootErrorDialog` 加「换一个源」按钮（进配置管理）
- 防死循环：会话级 `triedFallbackUrls`（LinkedHashSet，只在 initMutex 内读写）+ 每轮 switches 上限 + bootGeneration 校验
- guard jar 跳过不算加载失败（`SpiderLoader.GUARD_SKIPPED_MSG`），不会误触发换源；`retryLoad` 遇 guardSkipped 一遍就出提示（不再白下载两遍）

### 7. 弹幕
- 默认关闭（`DanmuSettingsStore.open=false`），`DanmuSettingSheet` 顶部新增「弹幕开关」行
- 设置从关→开会清掉顶部「弹幕」按钮的临时关闭态（`DanmuLoadController`），不然重新打开也不恢复

## 已知限制（重要）

### 加固（Guard）spider jar 不支持
部分 TVBox 配置的 `spider` 指向的 jar 是加固过的：

```
spider.jar
 ├── classes.dex            36 KB   一堆 *Guard 类
 ├── assets/ftyshinidie.guard 858 KB 加密载荷
 ├── assets/ftyguard_v7.so
 └── assets/ftyguard_v8.so
```

这类 guard 会在运行时校验宿主包名，不匹配就直接 `Process.sendSignal(SIG 9)` 自杀：

```
D SpiderLog: 包名不匹配，当前包名: com.x.diy.tv
I Process : Sending signal. PID: 17178 SIG: 9
  at com.github.catvod.spider.BaseSpiderGuard.searchContent
```

**当前处理**：`JarLoader.isGuardJar()` 扫 jar（`*.guard` 条目 / dex 里 `BaseSpiderGuard` / `Lcom/github/catvod/spider/DexNative;`）→ 命中就跳过加载不调 `Init.init()`，SpiderLoader 提示「该源使用加固爬虫（Guard），已跳过加载（仅直连站点可用）」。**不会再闪退**。

**后果**：加固配置里 `type == 3` 的站点（走 spider）不可用，只剩 `type 0/1` 的直连 maccms 站点。例如 qist·jsm 154 站里只有 17 站是直连。`probe_sources.py` 用 `direct_sites` / `usable_sites` 区分，推荐源按可用站数排序。

**为什么不做绕过**：参考 Kototoro 的 `TVBoxProtectedInitDetector`：对「`Init.init()` 里带 killProcess」的 guard，可以跳过 Init、反射塞 context 进 `Init.get()` 字段、调 `exeLibStub()`。但我们这个 fty guard 的 `Init.init()` 只是设字段 + 调 `DexNative.getLoader(ctx)`，杀人的是 native 里 `BaseSpiderGuard.searchContent`，不在 Java 层；也试过 Kototoro 的 AES 白名单解密（key `1234123412341234`，CBC/IV=key）扫 `.guard`/`.so`/dex 的所有 base64 串，0 命中。故现阶段只能跳过。

### spider jar 自弹的 toast（无法屏蔽）
切到某些源后会弹「温馨提示：此接口免费」之类的 toast —— **不是 App 发的**，也不在配置 JSON 里（查过 qist / 小马 / 南风解密文 / builtin 34 条缓存，均无此文本）。它是第三方 spider jar 在运行时自己 `Toast.makeText(context, …)` 弹的声明/广告，App 只是把 context 递给了 jar。系统级 Toast 无法通过 context 包装拦截，只能无视（一次性、无害）。

**想要继续做的方向**：
1. 找 whitelist 里的包名（native 里加密，需要逆向 .so）
2. 改 applicationId 到白名单包名（会跟官方包冲突）
3. 在独立进程 / 独立包名里跑 guard spider（未验证）

## CI/CD（GitHub Actions）

仓库：`https://github.com/ZH-TX3/XDIY`（public，AGPL-3.0）。上游 AVBox 挂在 `upstream` remote。

workflow：`.github/workflows/ci.yml`，三个 job：

| job | 触发 | 内容 |
|---|---|---|
| test | push/PR/dispatch | 定向单测（ConfigContentDecoder/SourceProbe/DanmuSettingsStore/BootGuard） |
| build-debug | test 绿后 | assembleDebug → artifact `XDIY-debug-<vc>`（保留 30 天） |
| release | **仅 `v*` tag** | R8 assembleRelease（diy.jks 签名，Secrets）→ GitHub Release 挂 `XDIY-<ver>-vc<N>.apk` |

发版流程（三步）：
```
uv run tools/bump_version.py        # versionCode/Name +1
git add -A && git commit && git push
git tag -a v1.4.X-diy -m "..." && git push origin v1.4.X-diy
```

注意：
- `gradle.properties`（公开）不含签名；本地构建要签名时把 `gradle.properties.local` 的 RELEASE_* 四项临时合并进去，或加 `-PRELEASE_*` 参数。CI 用 Secrets：`SIGNING_KEY_BASE64` / `RELEASE_STORE_PASSWORD` / `RELEASE_KEY_ALIAS` / `RELEASE_KEY_PASSWORD`
- workflow 有 `concurrency: cancel-in-progress`——同分支连续 push 会掐掉前一个 run，别只盯第一个 run
- `gradlew` 必须保留可执行位（git update-index --chmod=+x），否则 CI 126
- shallow clone 推大仓会报 `did not receive expected object`——先 `git fetch --unshallow upstream`

## 路线图（按优先级，2026-12-31 立）

### P0 — 值得立刻做
- [ ] **guard jar 白名单逆向 / 伪包名实验**（唯一能让 137 站/49 站复活的事）
  - [ ] a. 伪包名实验（代码已就绪，待真机验证）：`KVKeys.GUARD_FAKE_PACKAGE`（默认关）打开后，
    `JarLoader.initContext()` 传 `Application` 替身（`GuardFakePackage.wrap`，包名伪装成
    `com.fongmi.android.tv`）给 `Init.init(Context)`，且 `load()` 里 guard 检测在开关打开时放行。
    **实测前置发现（反汇编 `work/cspx/classes.dex`）**：`Init.init(Context)` 首条实质指令是
    `check-cast v1, Landroid/app/Application;`（dex 006096），即入参被直接当 `Application` 存进字段。
    所以原计划的 `ContextWrapper` 会在这一行抛 `ClassCastException` 直接失败 —— 替身必须继承
    `Application`。另外 dex 里**没有任何 `getPackageName` 调用**，包名判据只在 native
    （`.mytext` 段的 OLLVM `.datadiv_decode` 加密串，运行时解码，静态不可见），
    因此「替换 java 层包名是否能骗过」仍需真机实证。
  - [ ] b. Frida 动态调试 `ftyguard_v8.so`：hook `Process.sendSignal`/`getPackageName`，模拟器里跑 jar 抓调用栈和比较常量
  - [ ] c. 独立进程隔离（兜底）：`Init.init()` 放 `:spider` 进程，被杀只死子进程（需 IPC 回传，工程量大）
- [ ] **每日自动探活 Action**：`probe_sources.py` 挂 GitHub Actions 定时（每天一次）→ 自动 commit 回 `builtin_sources.json`，63 条源自保持新鲜

### P1 — 稳定性债
- [ ] 冷启动直接进 `ConfigManageActivity` 时订阅列表读到空（`AppBootstrap` seed 在 IO 协程）
- [ ] `ConfigParser.configUrl` 五个老坑：`file://` 全局替换 / `;pk;` 不判位置、不限 limit / `#` 被吞进 key / 大小写敏感 / `clan://host` 越界
- [ ] `isGuardJar` 特征名单 → 结构性检测（有 native `.so` + `System.load`/`loadLibrary` → 判定风险），别每来一个新加固壳就补特征
- [ ] Robolectric 全量单测：预下载 `android-all-instrumented`（SDK 34）到 `~/.m2`，CI 从 8 类白名单扩到全量 800+

### P2 — 源生态治理
- [ ] `;pk;` 端到端真密文验证：自造 `;pk;` 样本挂 GitHub Pages，验 App 端到端能解
- [ ] maccms 裸接口资产化：把 TVBox 配置里 type 0/1 直连站抽出来单独登记（跨壳通用资产）

### P3 — 体验
- [ ] 拖动排序（`sh.calvin.reorderable`）真机手感验证
- [ ] `mergedSources` lazy → remember 缓存（每次 state 重建都重算 63 条 merge）
- [ ] probe 批量刷新：63 源测活完成 63 次整页重组 → `awaitAll` 后批量写一次
- [ ] `PlaybackProgressSampler` 每 5 秒 `KV.put` 写盘 → 内存态 + 退出时落盘

### 已完成（存档）
- [x] 落地页 HTML 解析接入 ConfigLoader；镜像回退 gh-proxy
- [x] 源加载失败自动切换下一个可用源（≤3 条，会话级去重）
- [x] 加固 jar 跳过 + 明确提示；guard 检测抽 `GuardJarDetector`（JarLoader/JsLoader 共享 + 缓存）
- [x] **爬虫调用统一兜底**：`SpiderReaper.track(default){...}` 吞第三方异常，18 处调用点全迁移
- [x] 弹幕开关 + 默认关闭
- [x] 加密源：2423/`8~16位**`/纯 base64/`base64://`/GBK/JSON5/递归解包/头尾垃圾，71 单测；`;pk;` 算法测过（真源 404）
- [x] release 构建（R8）CI release job，diy.jks 签名
- [x] 拖动排序 KV 持久化 + 三态开关控件 + 单列表合并
