# 构建与签名说明（2026-12-18 整改）

## 唯一支持的 APK 构建链

- Gradle Wrapper **8.13**（`gradlew` / `gradlew.bat` / `gradle/wrapper/*` 已补入仓库根目录）。
  - `distributionUrl=https\://services.gradle.org/distributions/gradle-8.13-bin.zip`，并固定官方 `distributionSha256Sum=20f1b1176237254a6fc204d8434196fa11a4cfb387567519c61556e8710aed78`。
  - `gradle-wrapper.jar` SHA-256 `81A82AAEA5ABCC8FF68B3DFCB58B3C3C429378EFD98E7433460610FECD7AE45F`（由 Gradle 8.13 的 wrapper task 生成）。
- AGP `8.13.2`、Kotlin `2.2.20`、Compose Compiler `2.2.20`（保持原有版本）。
- JDK 17（由 `JAVA_HOME` 或 `$GRADLE_USER_HOME/gradle.properties` 的 `org.gradle.java.home` 指定，**不再写入受跟踪的 `gradle.properties`**）。
- Android SDK 由 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 或未跟踪的 `local.properties` 指定。

## D 盘隔离（所有下载/缓存/临时/日志/输出）

`D:\WorkBuddy\COUI-Takeover\build-env` 已备好：

| 变量 | 值 |
|---|---|
| `JAVA_HOME` | 本机只读 JDK 17（配置在 `build-env\env.ps1` / `gradle.cmd`） |
| `ANDROID_HOME` / `ANDROID_SDK_ROOT` | 本机只读 Android SDK（仅读取） |
| `GRADLE_USER_HOME` | `D:\WorkBuddy\COUI-Takeover\build-env\gradle-home` |
| `ANDROID_USER_HOME` | `D:\WorkBuddy\COUI-Takeover\build-env\android-user-home`（并清除继承的 `ANDROID_SDK_HOME` / `ANDROID_PREFS_ROOT`） |
| `TMP` / `TEMP` | `D:\WorkBuddy\COUI-Takeover\build-env\tmp` |
| `JAVA_TOOL_OPTIONS` | `-Djava.io.tmpdir=D:/WorkBuddy/COUI-Takeover/build-env/tmp -Dfile.encoding=UTF-8` |
| `GRADLE_OPTS` | 同上 |

统一入口（推荐，自动加载以上环境）：

```powershell
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd --version
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleDebug
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleRelease
```

交互式 PowerShell 也可以（注意本机默认执行策略可能禁止 dot-source，需要 `Set-ExecutionPolicy -Scope Process Bypass -Force`）：

```powershell
Set-ExecutionPolicy -Scope Process Bypass -Force
. D:\WorkBuddy\COUI-Takeover\build-env\env.ps1
..\work\gradlew.bat :app:assembleRelease
```

- 本机原有 `ANDROID_SDK_HOME=C:\Android` 会被 AGP 误当作 Android preferences 根目录，与 `ANDROID_USER_HOME` 冲突导致 `AndroidLocationsBuildService` 失败；`env.ps1` / `gradle.cmd` 仅在构建进程内清除它（不改系统环境变量），只保留 `ANDROID_USER_HOME`。
- `GRADLE_USER_HOME` 中已从本机只读缓存复制 Gradle 8.13 分发包与 `modules-2` 依赖缓存，并用 `build-env\prepare-deps.init.gradle` 预先解析了 debug/release 的 compile/runtime/Kotlin classpath 产物（未编译业务源码）；缺失的依赖仍会按 `settings.gradle` / `build.gradle` 的仓库配置下载到 **D 盘** 的 `gradle-home`。
- APK 产物位于 `work\app\build\outputs\apk\...`（工作树在 D 盘）。
- 未写入任何 C 盘项目缓存、临时或产物；C 盘的 JDK/SDK/原 keystore 仅被只读引用。

## Release 签名注入

签名配置全部来自仓库之外，`app/build.gradle` 中没有任何真实口令。

优先级（高 → 低）：

1. 环境变量：`FCT_KEYSTORE_FILE`、`FCT_KEYSTORE_PASSWORD`、`FCT_KEY_ALIAS`、`FCT_KEY_PASSWORD`
2. `FCT_SIGNING_PROPERTIES` 指向的未跟踪 `.properties` 文件（键名：`storeFile`、`storePassword`、`keyAlias`、`keyPassword`）
3. 仓库根未跟踪的 `keystore.properties`（已加入 `.gitignore`）

模板见 `buildsupport/keystore.properties.example`（只有占位符）。`storeFile` 使用绝对路径或相对仓库根的路径；**keystore 原地只读引用，不复制进仓库**。

- 只提供部分签名字段 → 配置阶段直接报错，列出缺失项。
- 完全不提供签名配置 → `assembleRelease` / `bundleRelease` 在任务执行前失败，并给出清晰修复提示；`compileReleaseKotlin` 等纯编译任务仍可用。
- 显式 `-Pfct.allowUnsignedRelease=true` 时，可在无签名配置情况下打出未签名 release APK（仅用于验证编译，不用于分发）。
- **debug 使用 AGP 独立 debug key**（`ANDROID_USER_HOME/debug.keystore`，已预生成在 D 盘 `build-env\android-user-home\debug.keystore`），不再复用 release key。

### 示例（不在此写任何口令）

```powershell
$env:FCT_KEYSTORE_FILE      = 'C:/path/to/release.keystore'
$env:FCT_KEYSTORE_PASSWORD  = '<from your secret store>'
$env:FCT_KEY_ALIAS          = 'fct'
$env:FCT_KEY_PASSWORD       = '<from your secret store>'
& D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleRelease
```

本机的实际签名文件放在未受 Git 跟踪的 `build-env\signing\fct-signing.properties`，由 `env.ps1` / `gradle.cmd` 自动设置 `FCT_SIGNING_PROPERTIES`。该文件与其中的口令不得进入仓库、不得贴进报告。

注意：`gradle.cmd` 会自动指向本机签名文件；如需人为验证“缺签名配置”时报错/未签名编译，请在 PowerShell 中加载 `env.ps1` 后 `Remove-Item Env:FCT_SIGNING_PROPERTIES`，再直接调用 `work\gradlew.bat`（并确保未设置 `FCT_KEYSTORE_*` 环境变量）。

## 旧 `buildsupport` 脚本（已停用）

- `buildsupport/build_apk.sh`：**已废弃并硬停用**，运行会立即 `exit 1`，不会删除或写入任何目录。
- `buildsupport/build_zygisk.sh`：**已废弃并硬停用**，运行会立即 `exit 1`。
- `buildsupport/push_wallpaper.sh`：与构建无关，未改动。
- 旧脚本原始内容（含明文口令）只保留在本工作区之外未改动的 `repo/`、`from-zip/` 证据树中；交付仓库采用单一清理后的新历史，不包含旧凭据或日志。**不要直接运行旧证据树**；曾在旧公开仓库出现过的口令应按已泄露处理并轮换。
- 需要 Zygisk 双格式包时，应另建参数化、全 D 盘、从 Gradle 已签名 APK 出发的新流水线并评审。

## 常用命令

```powershell
# 看 wrapper/工具链
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd --version

# 只做配置/签名信息检查（不编译、不打包）
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:signingReport

# debug 构建（独立 debug key）
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleDebug

# release 构建（需要签名配置）
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleRelease

# 无签名配置时仅验证 release 编译
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:compileReleaseKotlin :app:compileReleaseJavaWithJavac

# 无签名配置时显式打未签名包（只做编译验证）
D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleRelease -Pfct.allowUnsignedRelease=true
```

预期产物：`work\app\build\outputs\apk\debug\app-debug.apk`、`work\app\build\outputs\apk\release\app-release.apk`（签名配置完整时；无签名配置且允许时通常为 `app-release-unsigned.apk`）。
