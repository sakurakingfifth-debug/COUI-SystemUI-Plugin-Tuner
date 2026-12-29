#!/usr/bin/env bash
# ============================================================================
#  DEPRECATED / DISABLED — DO NOT RUN OR RE-ENABLE THE OLD PIPELINE
#  旧 Zygisk 手工脚本已废弃并硬停用（不会执行任何构建/删除/重签操作）
# ============================================================================
# 原脚本是历史实验流水线：
#   * 指向另一棵旧源码树与 C:/fct_zyg_build，并会写入/重签旧源码树下的 APK；
 #   * 依赖不存在的 FluidCloudTuner-2.09.apk 旧底座，版本与当前 52.41/731 不一致；
#   * 明文硬编码发布签名 keystore 路径与口令（凭据曾入库，应视为已暴露）。
#
# 原内容只保留在本工作区之外未改动的证据树 repo/ 与 from-zip/，不在交付历史中；不要运行它们。
# 本仓库当前只支持 Gradle APK 主链；Zygisk 双格式包构建需另行设计 D 盘-only
# 参数化流水线并评审，不能直接复用旧脚本。详见 buildsupport/README-build.md。
# ============================================================================
set -euo pipefail

printf '%s\n' \
  "ERROR: buildsupport/build_zygisk.sh is DEPRECATED and DISABLED (exit 1, nothing was run)." \
  "  The legacy script wrote to C:/fct_zyg_build, targeted an old source tree/missing base" \
  "  APK, re-signed outputs in place, and hardcoded signing secrets." \
  "  Only the Gradle APK pipeline is supported; see buildsupport/README-build.md." >&2
exit 1
