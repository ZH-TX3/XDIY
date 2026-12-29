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

## 待办
- [x] 落地页 HTML 解析接入 ConfigLoader（摸鱼儿/肥猫/王二小/菜妮丝 等 HTML 源）
- [x] 镜像回退：github raw 不通自动走 `gh-proxy.org` / `gh-proxy.com`
- [x] 源加载失败自动切换下一个可用源（最多 3 条，会话级去重）
- [x] 加固 jar 跳过 + 明确提示
- [x] 弹幕开关（播放器设置面板）+ 默认关闭
- [x] 加密源：`;pk;` 算法与 10 家实现比对一致（真源密文全 404 无法实测，合成样本端到端通过）；纯 base64 / `**` 标记 / 递归解包均有用例
- [x] release 构建（R8）：CI release job 自动跑（tag 触发），diy.jks 签名
- [ ] guard jar 的 native 包名校验（白名单逆向 / 伪包名实验）
- [ ] 冷启动直接进 ConfigManageActivity 时，订阅列表可能读到空（AppBootstrap seed 在 IO 协程）
- [ ] `ConfigParser.configUrl` 的既有坑：`file://` 全局替换、`;pk;` 不判位置/不限 limit、`#` 被吞进 key、大小写敏感、`clan://host` 越界
- [x] release 构建（R8）：CI release job 自动跑（tag 触发），diy.jks 签名
- [ ] Robolectric 全量单测：需先预下载 `android-all-instrumented`（SDK 34）到 `~/.m2`，否则卡死
