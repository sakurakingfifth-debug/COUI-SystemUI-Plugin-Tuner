#!/usr/bin/env bash
# 把系统壁纸复制到应用私有目录，供预览卡片当背景用。
# 壁纸换过之后重新跑一次即可。
set -e

ADB="${ADB:-/c/Users/sakur/AppData/Local/Android/Sdk/platform-tools/adb.exe}"
PKG=com.panl.hook.plugin.tuner

UID_APP=$("$ADB" shell "su -c 'stat -c %u /data/data/$PKG'" | tr -d '\r')
echo "uid=$UID_APP"

"$ADB" shell "su -c 'mkdir -p /data/data/$PKG/files; \
  cp /data/system/users/0/wallpaper /data/data/$PKG/files/wallpaper; \
  chown $UID_APP:$UID_APP /data/data/$PKG/files/wallpaper; \
  chmod 600 /data/data/$PKG/files/wallpaper; \
  ls -l /data/data/$PKG/files/wallpaper'"

"$ADB" shell "am force-stop $PKG"
echo "done"
