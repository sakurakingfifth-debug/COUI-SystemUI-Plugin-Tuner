#!/usr/bin/env bash
# ============================================================================
#  DEPRECATED / DISABLED — DO NOT RUN OR RE-ENABLE THE OLD PIPELINE
#  旧 APK 手工脚本已废弃并硬停用（不会执行任何构建/删除操作）
# ============================================================================
# 原脚本是历史 javac/aapt2/d8 流水线：
#   * 指向另一棵旧源码树，写并 rm -rf C:/fct_build（违反“全部缓存/临时/产物在 D 盘”）；
#   * 只编译 *.java，完全忽略 33 个 Kotlin/Compose 源与 Gradle/AndroidX 依赖，
#     无法产出当前版本等价的 APK；
#   * 明文硬编码发布签名 keystore 路径与口令（凭据曾入库，应视为已暴露）。
#
# 原内容只保留在本工作区之外未改动的证据树 repo/ 与 from-zip/，不在交付历史中；不要运行它们。
# 当前唯一支持的 APK 构建入口是 Gradle 8.13 wrapper + AGP 8.13.2：
#   D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleDebug
#   D:\WorkBuddy\COUI-Takeover\build-env\gradle.cmd :app:assembleRelease
# 详见 buildsupport/README-build.md。
# ============================================================================
set -euo pipefail

printf '%s\n' \
  "ERROR: buildsupport/build_apk.sh is DEPRECATED and DISABLED (exit 1, nothing was run)." \
  "  The legacy javac pipeline wrote to C:, used a different source tree, skipped" \
  "  Kotlin/Compose, and hardcoded signing secrets." \
  "  Use the Gradle 8.13 wrapper via D:\\WorkBuddy\\COUI-Takeover\\build-env\\gradle.cmd." \
  "  See buildsupport/README-build.md." >&2
exit 1
