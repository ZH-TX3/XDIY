# 项目规则（X影视 / AVBox 二次开发）

## 版本号：每次构建前必 +1
每次 `./gradlew :app:assembleDebug` 或 `assembleRelease` 之前，先把版本号加一，否则 vivo 不认是升级、覆盖安装会被拦。

**用脚本，别手改**：
```
uv run tools/bump_version.py           # versionCode+1、avboxVersion 的 patch+1
uv run tools/bump_version.py --dry-run # 只看会变成什么
uv run tools/bump_version.py --build   # bump 完直接跑 assembleDebug
```
（脚本改 `app/build.gradle.kts` 的 `versionCode = N` 和 `gradle.properties` 的 `avboxVersion=1.4.X-diy`。）

例：46 / 1.4.2-diy → 47 / 1.4.3-diy。

## 构建命令
**⛔ 本地禁止跑 gradle 构建/测试（会把机器卡死）。一切编译验证和 APK 产出走 GitHub CI：push 后 `gh run watch`，APK 用 `gh run download` / `gh release download` 拿。**
唯一例外：单模块 Kotlin 编译检查（`:shared:ui:compileDebugKotlinAndroid` 或 `:app:compileDebugKotlin`）可以本地跑，内存占用小。
```
./gradlew :app:assembleDebug ...   # ← 不要在本地跑
```
- 必须带上 `-PbuildPython`（`:pyramid` 模块 chaquopy 要 Python 3.10，用 uv 装的那个）。
- **签名**：`gradle.properties` 不含签名（要公开）；本地构建必须让 gradle 读到签名，否则 APK 掉回 debug key、装机报 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`。两种方式：
  - `gradle.properties.local`（已 gitignore）里有 RELEASE_* 四项，但 gradle **不会自动读它**——要么手动合并回 `gradle.properties` 再构建，要么每次加参数：
    `-PRELEASE_STORE_FILE=D:/AI/apptest/signing/diy.jks -PRELEASE_STORE_PASSWORD=diy123456 -PRELEASE_KEY_ALIAS=diy -PRELEASE_KEY_PASSWORD=diy123456`
- **gradle 同一时间只能跑一个**：另一个 gradle 进程在跑时会报 `Timeout waiting to lock Configuration Cache`，先确认没有别的构建在跑再起新的。
- 产物：`app/build/outputs/apk/debug/AVBox_debug.apk`

## 设备 / 安装
- vivo V2055A（Android 11 / API 30）：serial `1542046144009X6`
- MI 6（Android 7.1.1 / API 25）：serial `3d1db1b`
- adb：`/d/Android/Sdk/platform-tools/adb.exe`
- **vivo 每次 `adb install` 都会弹系统确认框**（`INSTALL_FAILED_ABORTED: User rejected permissions`）。只试一次，别循环重试（会连续弹多个框烦到用户）；报 aborted 就等用户在手机上点「继续安装」。
- 必带 `-s <serial>`（两台同时连着）。

## 测试
- 只跑定向类，别跑全量：`--tests "*ConfigContentDecoderTest"` 之类。
- **Robolectric 全量 `:app:testDebugUnitTest` 会卡死在下载 `android-all-instrumented`（SDK 34，100MB+）**，除非先预热 `~/.m2` 再用。
- 仓库自带门禁脚本：`python .tools/udf_gate.py`、`.tools/ui_layer_gate.py`、`.tools/null_assert_gate.py`（改 UI/状态后跑一下，应 PASS；i18n_gate 有存量 FAIL）。

## 代码约束
- 看 `AGENTS.md`（UDF：MutableStateFlow 私有、Composable 不 import api/base/data/sourcedata/net）。
- 包名 `com.x.diy.tv`，namespace 还是 `com.github.avbox.osc`（别改 namespace）。
- 签名 `D:/AI/apptest/signing/diy.jks`（gradle.properties 里 `RELEASE_*`），debug 也签它。

## 已知限制（详见 XDIY.md）
- 加固（Guard）spider jar 会被 `JarLoader.isGuardJar()` 跳过（不跳会被 guard 的 native 校验 SIGKILL）。
- 弹幕默认关闭（`DanmuSettingsStore.open=false`），播放器「弹幕设置」面板顶部有开关。

## 测试纪律（2026-12-29 事故后立）
「换源必崩」事故（hasActiveMediaSession 匿名对象递归）溜进主干的原因：播放保护/guard/换源链路零测试。
**规矩：动以下链路的改动，必须带对应单测才许提交：**
- `PlaybackService` / `PlaybackPorts`（接线改动 → PlaybackPortsTest 同步）
- `JarLoader` guard 检测（→ JarLoaderGuardTest）
- `SpiderLoader` 播放保护/换源（→ SpiderLoaderProtectTest）
- `AppBootstrap` 回退逻辑（→ AppBootstrapFallbackTest）
写不动测试就说明改动没想清楚。CI 会跑全部定向单测（--tests 列表在 ci.yml）。
