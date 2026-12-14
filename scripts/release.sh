#!/usr/bin/env bash
#
# 发版脚本：编译 APK → 打 tag → 通过 GitHub CLI 发 Release 并上传 APK。
#
# 前置：
#   1. 已装 GitHub CLI（gh）并登录：gh auth login
#   2. 已在 UpdateChecker.kt 填好 REPO_OWNER / REPO_NAME
#   3. build.gradle.kts 里 versionCode / versionName 已往上调
#
# 用法：
#   ./scripts/release.sh                 # 按当前版本发版
#   ./scripts/release.sh "修复暂停后自动播放"   # 附带更新说明
#
set -euo pipefail
cd "$(dirname "$0")/.."

NOTES="${1:-"看一会儿新版本"}"

# 从 build.gradle.kts 读版本号
VERSION=$(grep -E 'versionName' app/build.gradle.kts | sed -E 's/.*"([^"]+)".*/\1/')
CODE=$(grep -E 'versionCode' app/build.gradle.kts | sed -E 's/.*= *([0-9]+).*/\1/')
TAG="v${CODE}"   # App 取 tag 里第一个数字当 versionCode 比对

echo "==> 编译 debug APK（当前先用 debug 签名跑通更新链路）"
./gradlew assembleDebug
APK="app/build/outputs/apk/debug/app-debug.apk"
[ -f "$APK" ] || { echo "找不到 $APK"; exit 1; }

echo "==> 提交代码"
git add -A
git commit -m "release ${VERSION}" || echo "（没有需要提交的改动）"

echo "==> 打 tag ${TAG} 并推送"
git tag -a "$TAG" -m "看一会儿 ${VERSION} (${CODE})" || echo "tag ${TAG} 已存在，跳过"
git push origin HEAD
git push origin "$TAG" || echo "tag 已在远端，跳过推送"

echo "==> 发布 GitHub Release 并上传 APK"
gh release create "$TAG" "$APK" \
  --title "看一会儿 ${VERSION}" \
  --notes "${NOTES}" \
  --latest

echo "==> 完成。App 内「设置 → 检查更新」会拉取这个 Release。"
