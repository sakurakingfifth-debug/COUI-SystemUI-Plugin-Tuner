#!/system/bin/sh
# FCT watch bridge: 临时 root 恢复后，在手表已连接时重新加载卡片与磁贴。
# 由模块在开启“识别国际版 OHealth 穿戴设备”时安装到 service.d；关闭时删除。
BASE=/data/local/tmp/fct_watch_recovery
PATH=/system/bin:/system/xbin:/data/adb/ksu/bin:$PATH
export PATH
umask 077
mkdir -p "$BASE" 2>/dev/null || exit 0
chmod 700 "$BASE" 2>/dev/null
MODE="${1:-auto}"
TOKEN="${2:-}"
report() {
    [ -n "$TOKEN" ] && settings put global fct_watch_refresh_status "$TOKEN:$1" >/dev/null 2>&1
}

BOOT_ID=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
[ -n "$BOOT_ID" ] || BOOT_ID=unknown
if ! mkdir "$BASE/running" 2>/dev/null; then
    OLD_BOOT=$(cat "$BASE/running/boot" 2>/dev/null)
    # 同一轮 root 里重复调用只保留一个等待者；重启后残留的旧锁可以回收。
    if [ -z "$OLD_BOOT" ] || [ "$OLD_BOOT" = "$BOOT_ID" ]; then report busy; exit 0; fi
    rm -f "$BASE/running/boot" 2>/dev/null
    rmdir "$BASE/running" 2>/dev/null
    mkdir "$BASE/running" 2>/dev/null || { report busy; exit 0; }
fi
printf '%s\n' "$BOOT_ID" > "$BASE/running/boot"

# 不让开机脚本等待：实际恢复在独立后台 shell 里串行执行。
(
    LOG="$BASE/log.txt"
    log() { printf '%s %s\n' "$(date '+%m-%d %H:%M:%S' 2>/dev/null)" "$*" >> "$LOG"; }
    cleanup() {
        rm -f "$BASE/running/boot" 2>/dev/null
        rmdir "$BASE/running" 2>/dev/null
    }
    trap cleanup EXIT
    trap 'exit 0' HUP INT TERM
    report started

    log "waiting for temporary root"
    i=0
    LSPD=""
    WAIT_ROOT=180
    [ "$MODE" = "--refresh" ] && WAIT_ROOT=8
    while [ "$i" -lt "$WAIT_ROOT" ]; do
        if [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ]; then
            LSPD=$(pidof lspd 2>/dev/null | awk '{print $1}')
            [ -n "$LSPD" ] && break
        fi
        sleep 1
        i=$((i + 1))
    done
    if [ -z "$LSPD" ]; then
        log "temporary root not ready; exit"
        report no_lspd
        exit 0
    fi
    log "root ready lspd=$LSPD; settling"
    sleep 4
    LSPD=$(pidof lspd 2>/dev/null | awk '{print $1}')
    if [ -z "$LSPD" ]; then
        log "lspd disappeared; exit"
        report no_lspd
        exit 0
    fi
    STAMP="$BOOT_ID:$LSPD"
    if [ "$MODE" != "--refresh" ] && [ "$(cat "$BASE/done" 2>/dev/null)" = "$STAMP" ]; then
        log "already handled for this root session"
        exit 0
    fi

    ENABLED=$(settings get global fct_device_space_watch_bridge 2>/dev/null)
    if [ "$ENABLED" != "1" ]; then
        log "watch bridge disabled; exit"
        report disabled
        exit 0
    fi

    # 只在系统蓝牙报告“已连接”的设备里匹配欧加系手表/手环，忽略仅配对的设备。
    found=0
    pass=0
    LIMIT=20
    [ "$MODE" = "--refresh" ] && LIMIT=2
    while [ "$pass" -lt "$LIMIT" ]; do
        CONNECTED=$(dumpsys bluetooth_manager 2>/dev/null | awk '
            /Connected count:/ {
                line=$0
                sub(/^.*Connected count:[ \t]*/, "", line)
                if (line + 0 > 0) {
                    while ((getline nextline) > 0) {
                        if (nextline ~ /^[ \t]+[^ \t]+: /) print tolower(nextline)
                        else break
                    }
                }
            }')
        if printf '%s\n' "$CONNECTED" | grep -Eiq '(oneplus|oppo|realme|一加|欧加).*(watch|band|wear|手表|手环)'; then
            found=1
            break
        fi
        sleep 2
        pass=$((pass + 1))
    done
    if [ "$found" != "1" ]; then
        log "no connected Oplus wearable; exit"
        report no_watch
        exit 0
    fi

    log "connected wearable; reloading SystemUI and MyDevices"
    report restarting
    am force-stop com.heytap.mydevices >/dev/null 2>&1
    sleep 1
    OLD_SUI=$(pidof com.android.systemui 2>/dev/null | awk '{print $1}')
    if [ -n "$OLD_SUI" ]; then
        kill -9 "$OLD_SUI" 2>/dev/null
        log "stopped SystemUI pid=$OLD_SUI"
    fi

    i=0
    NEW_SUI=""
    while [ "$i" -lt 30 ]; do
        sleep 1
        NOW=$(pidof com.android.systemui 2>/dev/null | awk '{print $1}')
        if [ -n "$NOW" ] && [ "$NOW" != "$OLD_SUI" ]; then
            NEW_SUI=$NOW
            break
        fi
        i=$((i + 1))
    done
    if [ -z "$NEW_SUI" ]; then
        log "SystemUI did not respawn; exit"
        report failed
        exit 0
    fi
    log "SystemUI reloaded pid=$NEW_SUI"

    # 通常 SystemUI 重新绑定设备空间时已拉起 MyDevices；没被拉起时只启动原厂 CoreService。
    sleep 2
    if ! pidof com.heytap.mydevices >/dev/null 2>&1; then
        am startservice -n com.heytap.mydevices/.core.service.CoreService >/dev/null 2>&1
        log "requested MyDevices core service"
    fi
    printf '%s\n' "$STAMP" > "$BASE/done"
    log "done; module will rescan only after observing the connected wearable"
    report done
) >/dev/null 2>&1 &
exit 0
