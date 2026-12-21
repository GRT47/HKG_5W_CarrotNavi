#!/system/bin/sh
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
export LD_LIBRARY_PATH=/vendor/lib:/system/lib
export ANDROID_ROOT=/system
export ANDROID_DATA=/data
export BOOTCLASSPATH=/system/framework/core.jar:/system/framework/conscrypt.jar:/system/framework/okhttp.jar:/system/framework/core-junit.jar:/system/framework/bouncycastle.jar:/system/framework/ext.jar:/system/framework/framework.jar:/system/framework/framework2.jar:/system/framework/telephony-common.jar:/system/framework/voip-common.jar:/system/framework/mms-common.jar:/system/framework/android.policy.jar:/system/framework/services.jar:/system/framework/apache-xml.jar:/system/framework/webviewchromium.jar:/system/framework/automotive.jar

if [ -d "/data/nemesis/apps/carrotnavi.bridge" ]; then
    INSTALL_DIR="/data/nemesis/apps/carrotnavi.bridge"
else
    INSTALL_DIR="/data/nemesis/packages/carrotnavi.bridge"
fi
mkdir -p /data/dalvik-cache 2>/dev/null
RAM_TMP="/dev/hkg_tmp"
mkdir -p "$RAM_TMP" 2>/dev/null && chmod 777 "$RAM_TMP" 2>/dev/null
SVC_PID_FILE="$RAM_TMP/carrotbridge_svc.pid"
JAVA_PID_FILE="$RAM_TMP/carrotbridge_java.pid"
SVC_LOG_FILE="$RAM_TMP/carrotbridge_svc.log"
UPDATER_LOG_FILE="$RAM_TMP/carrotbridge_updater.log"
OTA_RESTART_FILE="$RAM_TMP/carrotbridge_ota_restart"
CHECK_UPDATE_FILE="$RAM_TMP/carrotbridge_check_update"
HOTSPOT_PAUSE_FILE="$RAM_TMP/carrotbridge_hotspot_pause"

is_pid_matching() {
    _chk_pid="$1"
    _chk_pat="$2"
    if [ -z "$_chk_pid" ] || ! kill -0 "$_chk_pid" 2>/dev/null; then
        return 1
    fi
    _cmdline="$(/system/bin/busybox tr '\0' ' ' < "/proc/$_chk_pid/cmdline" 2>/dev/null)"
    case "$_cmdline" in
        *"$_chk_pat"*)
            return 0
            ;;
    esac
    if [ -f "/proc/$_chk_pid/maps" ] && grep -q "$_chk_pat" "/proc/$_chk_pid/maps" 2>/dev/null; then
        return 0
    fi
    return 1
}

if [ -f "$SVC_PID_FILE" ]; then
    old_svc_pid="$(cat "$SVC_PID_FILE" 2>/dev/null)"
    if [ -n "$old_svc_pid" ] && [ "$old_svc_pid" != "$$" ] && is_pid_matching "$old_svc_pid" "bridge-daemon.sh"; then
        exit 0
    fi
fi
echo "$$" > "$SVC_PID_FILE" 2>/dev/null
if [ -e /data/local/tmp/carrotbridge_status.json ] || [ -d /data/local/tmp/hkg_tbt_dump ] || [ -e /data/local/tmp/carrotbridge_svc.pid ]; then
    rm -rf /data/local/tmp/hkg_tbt_dump /data/local/tmp/carrotbridge_* 2>/dev/null
fi
ENG_PREF="/data/data/com.hkmc.system.app.engineering/shared_prefs/com.hkmc.system.app.engineering_preferences.xml"
BRIDGE_PID=""
LOOP_COUNT=0
BRIDGE_START_LOOP=0

rotate_ram_log() {
    _lf="$1"
    if [ -f "$_lf" ]; then
        _sz="$(/system/bin/busybox wc -c < "$_lf" 2>/dev/null)"
        if [ -n "$_sz" ] && [ "$_sz" -ge 262144 ] 2>/dev/null; then
            cp "$_lf" "${_lf}.old" 2>/dev/null
            : > "$_lf" 2>/dev/null
        fi
    fi
}

log_info() {
    echo "[CarrotBridge] $*"
    log -t CarrotBridge "$*" 2>/dev/null
}

kill_bridge_java() {
    if [ -n "$BRIDGE_PID" ]; then
        kill "$BRIDGE_PID" >/dev/null 2>&1
        BRIDGE_PID=""
    fi
    if [ -f "$JAVA_PID_FILE" ]; then
        _old_jpid="$(cat "$JAVA_PID_FILE" 2>/dev/null)"
        if is_pid_matching "$_old_jpid" "com.hkg.carrotbridge" || is_pid_matching "$_old_jpid" "CarrotBridgeMain" || is_pid_matching "$_old_jpid" "carrotbridge.jar"; then
            kill "$_old_jpid" >/dev/null 2>&1
        fi
        rm -f "$JAVA_PID_FILE" 2>/dev/null
    fi
    /system/bin/busybox pkill -f "com.hkg.carrotbridge.CarrotBridgeMain daemon" >/dev/null 2>&1
    /system/bin/busybox pkill -f "^com\.hkg\.carrotbridge" >/dev/null 2>&1
}

disable_adb_tcp() {
    if [ "$(getprop persist.service.adb.tcp.enable)" = "1" ]; then
        setprop persist.service.adb.tcp.enable 0
        if [ "$(getprop persist.sys.usb.config)" != "adb" ]; then
            stop adbd >/dev/null 2>&1
        fi
    fi
    if [ -f "$ENG_PREF" ] && grep -q 'name="adb_tcp_setting" value="true"' "$ENG_PREF" 2>/dev/null; then
        /system/bin/busybox sed -i 's/<boolean name="adb_tcp_setting" value="true" \/>/<boolean name="adb_tcp_setting" value="false" \/>/g' "$ENG_PREF" 2>/dev/null
    fi
    if ip addr show dev eth0 2>/dev/null | grep -q "192.168.0."; then
        ip addr flush dev eth0 >/dev/null 2>&1
        ip link set eth0 down >/dev/null 2>&1
        ifconfig eth0 0.0.0.0 down >/dev/null 2>&1
    fi
}

apply_hotspot_props() {
    disable_adb_tcp
    if [ "$(getprop wifi.hotspot.subscription)" != "true" ]; then
        setprop wifi.hotspot.subscription true
    fi
    if [ "$(getprop wifi.hotspot.apn)" != "Public" ]; then
        setprop wifi.hotspot.apn Public
    fi
}

is_softap_active() {
    ap_state="$(service call wifi 30 2>/dev/null)"
    case "$ap_state" in
        *0000000d*|*0000000c*)
            return 0
            ;;
        *Parcel*)
            return 1
            ;;
    esac
    if [ "$(getprop tcc.wifi.firmware.mode)" = "softap" ] && [ "$(getprop wlan.driver.status)" = "ok" ]; then
        return 0
    fi
    return 1
}

enable_hotspot() {
    apply_hotspot_props
    wifi_state="$(service call wifi 14 2>/dev/null)"
    case "$wifi_state" in
        *00000002*|*00000003*)
            service call wifi 13 i32 0 >/dev/null 2>&1
            sleep 1
            ;;
    esac
    service call wifi 29 i32 0 i32 1 >/dev/null 2>&1
    log_info "Triggered setWifiApEnabled(null, true) [subscription=true, apn=Public]"
}

disable_hotspot() {
    service call wifi 29 i32 0 i32 0 >/dev/null 2>&1
    log_info "Triggered setWifiApEnabled(null, false)"
}

# Boot auto-WiFi(Client): config/wifi_auto.conf = 1, effective only while auto-hotspot is OFF
# (the Broadcom firmware runs either softap OR sta, so AP and STA can never be up together).
is_wifi_auto() {
    [ "$(getprop persist.sys.hotspot.auto)" = "0" ] || return 1
    [ -f "$WIFI_CONF" ] || return 1
    wifi_conf_value=""
    IFS= read -r wifi_conf_value 2>/dev/null < "$WIFI_CONF"
    case "$wifi_conf_value" in
        *1*) return 0 ;;
    esac
    return 1
}

is_sta_enabled() {
    # IWifiManager.getWifiEnabledState(): 2 = ENABLING, 3 = ENABLED
    case "$(service call wifi 14 2>/dev/null)" in
        *00000002*|*00000003*) return 0 ;;
    esac
    return 1
}

enable_wifi_client() {
    if is_softap_active; then
        service call wifi 29 i32 0 i32 0 >/dev/null 2>&1
        sleep 2
    fi
    service call wifi 13 i32 1 >/dev/null 2>&1
    log_info "Triggered setWifiEnabled(true) [boot auto-WiFi(Client)]"
}

start_bridge_java() {
    if [ -n "$BRIDGE_PID" ] && kill -0 "$BRIDGE_PID" 2>/dev/null; then
        return 0
    fi
    if [ -f "$JAVA_PID_FILE" ]; then
        saved_jpid="$(cat "$JAVA_PID_FILE" 2>/dev/null)"
        if is_pid_matching "$saved_jpid" "com.hkg.carrotbridge" || is_pid_matching "$saved_jpid" "CarrotBridgeMain" || is_pid_matching "$saved_jpid" "carrotbridge.jar"; then
            BRIDGE_PID="$saved_jpid"
            return 0
        fi
    fi
    kill_bridge_java
    CLASSPATH="$INSTALL_DIR/bin/carrotbridge.jar" /system/bin/app_process /system/bin com.hkg.carrotbridge.CarrotBridgeMain daemon "$INSTALL_DIR" 2>&1 &
    BRIDGE_PID="$!"
    echo "$BRIDGE_PID" > "$JAVA_PID_FILE" 2>/dev/null
    BRIDGE_START_LOOP="$LOOP_COUNT"
    log_info "Started CarrotBridgeMain daemon (pid=$BRIDGE_PID, dir=$INSTALL_DIR)"
}

# Recover before starting an unconfirmed generation, including after a power loss.
OTA_DIR="$INSTALL_DIR/.ota-active"
recover_ota() {
    (cd "$OTA_DIR" && /system/bin/busybox sha256sum -c recovery.sha256) >/dev/null 2>&1 || return 1
    CLASSPATH="$OTA_DIR/recovery.jar" /system/bin/app_process /system/bin com.hkg.carrotbridge.CarrotBridgeMain recover "$INSTALL_DIR"
    recovery_rc=$?
    case "$recovery_rc" in
        0|12)
            rm -f "$OTA_RESTART_FILE" "/data/local/tmp/carrotbridge_ota_restart" 2>/dev/null
            # Re-read the selected watchdog instead of continuing the old shell image.
            exec /system/bin/sh "$INSTALL_DIR/svc/bridge-daemon.sh" --ota-resume
            ;;
    esac
    return 1
}

check_bridge_java_watchdog() {
    if [ -z "$BRIDGE_PID" ] || ! kill -0 "$BRIDGE_PID" 2>/dev/null; then
        if [ -f "$OTA_DIR/state" ]; then
            recover_ota || return 1
        fi
        elapsed_loops=$((LOOP_COUNT - ${BRIDGE_START_LOOP:-0}))
        if [ -f "$OTA_RESTART_FILE" ] || [ -f "/data/local/tmp/carrotbridge_ota_restart" ]; then
            rm -f "$OTA_RESTART_FILE" "/data/local/tmp/carrotbridge_ota_restart" 2>/dev/null
        elif [ "$elapsed_loops" -ge 0 ] && [ "$elapsed_loops" -le 3 ] && [ -f "$INSTALL_DIR/.ota-confirmed/state" ]; then
            saved="$INSTALL_DIR/.ota-confirmed"
            if (cd "$saved" && /system/bin/busybox sha256sum -c recovery.sha256) >/dev/null 2>&1; then
                CLASSPATH="$saved/recovery.jar" /system/bin/app_process /system/bin com.hkg.carrotbridge.CarrotBridgeMain repair "$INSTALL_DIR"
                if [ -f "$OTA_DIR/state" ]; then
                    recover_ota || return 1
                fi
            fi
        fi
        start_bridge_java
    fi
}

run_github_update_check() {
    log_info "Triggering GitHub Auto-Update check (GRT47/HKG_5W_CarrotNavi)..."
    if [ -n "$BRIDGE_PID" ] && kill -0 "$BRIDGE_PID" 2>/dev/null; then
        echo 1 > "$CHECK_UPDATE_FILE" 2>/dev/null
    elif [ ! -f "$OTA_DIR/state" ]; then
        CLASSPATH="$INSTALL_DIR/bin/carrotbridge.jar" /system/bin/app_process /system/bin com.hkg.carrotbridge.CarrotBridgeMain update GRT47 HKG_5W_CarrotNavi main "$INSTALL_DIR" >>"$UPDATER_LOG_FILE" 2>&1
    fi
}

on_stop() {
    log_info "Service stopped via NEMESIS Manager"
    rm -f "$SVC_PID_FILE" "$JAVA_PID_FILE" 2>/dev/null
    kill_bridge_java
    exit 0
}
trap 'on_stop' TERM INT

log_info "Service started (pid=$$)"

HOTSPOT_CONF="$INSTALL_DIR/config/hotspot_auto.conf"
WIFI_CONF="$INSTALL_DIR/config/wifi_auto.conf"
if [ "$1" != "--ota-resume" ] && [ -f "$OTA_DIR/state" ]; then
    recover_ota || { log_info "OTA recovery blocked, retaining backup"; exit 1; }
fi
# Created by the dashboard "WiFi(Client) 설정" button to pause auto-hotspot maintenance until the next boot
[ "$1" = "--ota-resume" ] || rm -f "$HOTSPOT_PAUSE_FILE" "/data/local/tmp/carrotbridge_hotspot_pause" 2>/dev/null
if [ -f "$HOTSPOT_CONF" ]; then
    raw_conf=""
    IFS= read -r raw_conf 2>/dev/null < "$HOTSPOT_CONF"
    case "$raw_conf" in
        *0*) setprop persist.sys.hotspot.auto 0 ;;
        *1*) setprop persist.sys.hotspot.auto 1 ;;
    esac
elif [ -z "$(getprop persist.sys.hotspot.auto)" ]; then
    setprop persist.sys.hotspot.auto 1
    mkdir -p "$INSTALL_DIR/config" 2>/dev/null
    echo "1" > "$HOTSPOT_CONF" 2>/dev/null
fi

if [ "$(getprop persist.sys.hotspot.auto)" != "0" ]; then
    apply_hotspot_props
fi

while [ "$(getprop sys.boot_completed)" != "1" ]; do
    if [ "$(getprop persist.sys.hotspot.auto)" != "0" ]; then
        apply_hotspot_props
    fi
    sleep 2 &
    wait $!
done

sleep 2 &
wait $!

if [ "$1" = "--ota-resume" ]; then
    : # retain the current radio session
elif [ "$(getprop persist.sys.hotspot.auto)" != "0" ]; then
    apply_hotspot_props
    if ! is_softap_active; then
        log_info "Boot completed: auto-enabling Wi-Fi Hotspot"
        enable_hotspot
    fi
elif is_wifi_auto; then
    if ! is_sta_enabled; then
        log_info "Boot completed: auto-enabling Wi-Fi (Client)"
        enable_wifi_client
    fi
fi

# Wake up com.mnsoft.navi [Cluster] plain-text TBT logger
am broadcast -a com.android.Eng.LogSetting --eia intArray 0,0,0,0,0,0,0,0,0,0,0,0,0,0,0 >/dev/null 2>&1

# Start the 7706 Java Bridge Daemon & MAP 3-Press UI Overlay once Android system services are up
start_bridge_java

LOOP_COUNT=0
USB_DUMPED_SESSION=0
NAVI_STARTUP_UPDATED=0
[ "$1" = "--ota-resume" ] && NAVI_STARTUP_UPDATED=1
WAS_SLEEP_OR_OFF=0
# Re-check auto-WiFi(Client) for ~60 s (12 loops x 5 s) after boot / ACC wakeup, in case HKMC services turn STA off
WIFI_RECHECK_UNTIL=12
[ "$1" = "--ota-resume" ] && WIFI_RECHECK_UNTIL=0

while true; do
    LOOP_COUNT=$((LOOP_COUNT + 1))

    # 1. Auto-Hotspot maintenance (respects dashboard checkbox config/hotspot_auto.conf and persist.sys.hotspot.auto)
    auto_mode="$(getprop persist.sys.hotspot.auto)"
    if [ -f "$HOTSPOT_CONF" ]; then
        # These files contain a single 0/1. Use the shell builtin on the 5-second path.
        raw_conf=""
        IFS= read -r raw_conf 2>/dev/null < "$HOTSPOT_CONF"
        conf_val=""
        case "$raw_conf" in
            *0*) conf_val="0" ;;
            *1*) conf_val="1" ;;
        esac
        if [ -n "$conf_val" ] && [ "$auto_mode" != "$conf_val" ]; then
            setprop persist.sys.hotspot.auto "$conf_val"
            auto_mode="$(getprop persist.sys.hotspot.auto)"
        fi
    else
        sub_prop="$(getprop wifi.hotspot.subscription)"
        if [ "$auto_mode" != "0" ] && [ "$sub_prop" = "false" ]; then
            log_info "Hotspot Activation turned OFF in WiFi Test -> disabling auto-hotspot"
            setprop persist.sys.hotspot.auto 0
            echo "0" > "$HOTSPOT_CONF" 2>/dev/null
            disable_hotspot
            auto_mode="0"
        elif [ "$auto_mode" = "0" ] && [ "$sub_prop" = "true" ]; then
            log_info "Hotspot Activation turned ON in WiFi Test -> enabling auto-hotspot"
            setprop persist.sys.hotspot.auto 1
            echo "1" > "$HOTSPOT_CONF" 2>/dev/null
            setprop wifi.hotspot.apn Public
            enable_hotspot
            auto_mode="1"
        fi
    fi

    if [ "$auto_mode" != "0" ]; then
        apply_hotspot_props
        if [ -f "$HOTSPOT_PAUSE_FILE" ]; then
            : # paused by dashboard "WiFi(Client) 설정" until next boot
        elif ! is_softap_active; then
            enable_hotspot
        fi
    elif [ "$LOOP_COUNT" -le "$WIFI_RECHECK_UNTIL" ] && is_wifi_auto; then
        # Never tear down an AP in this re-check: on Niro EV / EV6 the same wlan0 AP is shared with wireless
        # phone projection (WirelessPhoneProjectionService, setWifiApEnabledForConnectivity), so an AP that shows
        # up after boot is most likely wireless CarPlay / Android Auto. Only re-enable STA when the radio is idle.
        if ! is_sta_enabled && ! is_softap_active; then
            enable_wifi_client
        fi
    fi

    # 2. Supervise Java 7706 Bridge Daemon & enforce RAM log size cap (256 KB + .old)
    check_bridge_java_watchdog
    if [ $((LOOP_COUNT % 12)) -eq 0 ]; then
        rotate_ram_log "$SVC_LOG_FILE"
        rotate_ram_log "$UPDATER_LOG_FILE"
    fi

    # 3. Automatic USB TBT Dump when USB stick is mounted
    if grep -qE "/storage/usb0|/mnt/media_rw/usb0" /proc/mounts 2>/dev/null; then
        if [ "$USB_DUMPED_SESSION" = "0" ] || [ $((LOOP_COUNT % 12)) -eq 0 ]; then
            /system/bin/sh "$INSTALL_DIR/scripts/tbt-dump.sh" >/dev/null 2>&1 &
            USB_DUMPED_SESSION=1
        fi
    else
        USB_DUMPED_SESSION=0
    fi

    # 4. GitHub Auto-Update ONLY once when Navigation turns ON (supports both Cold Boot & Warm Boot / ACC ON)
    navi_status="$(getprop sys.hkmc.navistatus)"
    lcd_disable="$(getprop tcc.hwc.lcd.disable)"
    show_screen="$(getprop sys.boot.show_screen)"

    if [ "$lcd_disable" = "1" ] || [ "$show_screen" = "false" ] || { [ -n "$navi_status" ] && [ "$navi_status" != "3" ] && [ "$NAVI_STARTUP_UPDATED" = "1" ]; }; then
        WAS_SLEEP_OR_OFF=1
    fi

    if [ "$lcd_disable" != "1" ] && [ "$show_screen" != "false" ]; then
        if [ "$NAVI_STARTUP_UPDATED" = "0" ]; then
            if [ "$navi_status" = "3" ] || [ "$LOOP_COUNT" -ge 7 ]; then
                NAVI_STARTUP_UPDATED=1
                WAS_SLEEP_OR_OFF=0
                log_info "Navigation ON (Cold Boot, navistatus=${navi_status}) -> running one-time GitHub Auto-Update"
                run_github_update_check &
            fi
        elif [ "$WAS_SLEEP_OR_OFF" = "1" ] && [ "$navi_status" = "3" ]; then
            WAS_SLEEP_OR_OFF=0
            WIFI_RECHECK_UNTIL=$((LOOP_COUNT + 12))
            log_info "Navigation ON (Warm Wakeup / ACC ON, navistatus=${navi_status}) -> running one-time GitHub Auto-Update"
            run_github_update_check &
        fi
    fi

    sleep 5 &
    wait $!
done
