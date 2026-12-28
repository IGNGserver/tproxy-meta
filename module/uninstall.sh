#!/system/bin/sh
MODDIR=${0%/*}
. "$MODDIR/lib.sh"
if daemon_running; then kill "$dpid" 2>/dev/null; fi
lock_acquire || exit 1
teardown_rules || exit 1
stop_mihomo
set_phase stopped
lock_release
