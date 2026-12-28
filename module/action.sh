#!/system/bin/sh
# Root Manager quick check. Never print SSIDs, controller credentials or raw logs.
MODDIR=${0%/*}
. "$MODDIR/lib.sh"
. "$MODDIR/status.sh"
lock_acquire || exit 1
inspect_runtime
echo "=== TProxy Meta ==="
echo "Enabled: $ENABLED  State: $phase  Daemon: $daemon"
echo "Core: $alive  Listeners: $ready  Rules: $intact  Takeover: $takeover"
echo "Mode: $PROXY_MODE  Apps: $APP_MODE  DNS: $DNS_MODE  IPv6: $IPV6_MODE"
echo "Network: $transport  Auto-sleep: $WIFI_AUTO_SLEEP ($WIFI_SLEEP_MODE)"
echo "Restore on boot: $RESTORE_ON_BOOT"
[ -z "$lerr" ] || printf '%s\n' "$lerr"
exit 0
