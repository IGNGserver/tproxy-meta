#!/system/bin/sh
# The root service owns network events even after the controller is killed.
MODDIR=${0%/*}
. "$MODDIR/lib.sh"

exec 8>>"$RUNDIR/daemon.lock" || exit 1
/system/bin/flock -n 0 <&8 || exit 0
if [ "$1" != manual ]; then
  while [ "$(getprop sys.boot_completed)" != 1 ]; do sleep 2; done
fi
monitor=""
cleanup() {
  trap - TERM INT HUP
  if [ -n "$monitor" ] && [ "$(readlink "/proc/$monitor/exe")" = "$IP" ]; then
    kill "$monitor" 2>/dev/null
    wait "$monitor" 2>/dev/null
  fi
  lock_release
  lock_acquire || exit 1
  if teardown_rules; then
    stop_mihomo
    set_phase stopped
  else
    set_phase error
  fi
  rm -f "$DAEMON_PIDFILE" "$RUNDIR/net.events"
  lock_release
  exit 0
}
trap cleanup TERM INT HUP
echo $$ > "$DAEMON_PIDFILE"

lock_acquire || exit 1
load_state
if [ "$1" != manual ]; then
  rm -f "$WIFI_OVERRIDE" "$RUNDIR/wifi.stable" "$RUNDIR/wifi.pending" "$RUNDIR/packages.time"
  if [ "$RESTORE_ON_BOOT" != 1 ]; then
    ENABLED=0
    save_state || exit 1
  fi
fi
log_msg "daemon started enabled=$ENABLED"
# A manual launch follows a completed ctl transaction. Do not bounce its new core.
reconcile 0
lock_release

# A timeout provides both health checks and a fallback for ROMs without netlink
# monitoring. Coalesce bursts without postponing a check indefinitely.
fifo="$RUNDIR/net.events"
rm -f "$fifo"
if mkfifo "$fifo"; then
  exec 7<>"$fifo"
  "$IP" monitor link address route >&7 7>&- 8>&- 2>/dev/null &
  monitor=$!
fi
pause=3
retry_at=0
while true; do
  if [ -p "$fifo" ]; then
    if IFS= read -r -t "$pause" _ <&7; then
      sleep 1
      count=0
      while [ "$count" -lt 128 ] && IFS= read -r -t 0.05 _ <&7; do count=$((count+1)); done
    fi
  else
    sleep "$pause"
  fi
  # Installing and removing a failed route also emits netlink events. Those
  # events must not defeat retry backoff. An explicit ctl operation still runs
  # synchronously and can recover the service at any time.
  if [ "$retry_at" -gt 0 ]; then
    now=$(uptime_seconds)
    if [ "$now" -lt "$retry_at" ]; then
      case "$(cat "$PHASE_FILE" 2>/dev/null)" in
        degraded|error) pause=$((retry_at-now)); continue;;
      esac
    fi
  fi
  if lock_acquire; then
    if reconcile 0; then
      retry_at=0
      pause=15
      [ "$ENABLED" = 1 ] || pause=60
      [ ! -f "$RUNDIR/wifi.pending" ] || pause=3
    else
      pause=$((pause * 2))
      [ "$pause" -le 60 ] || pause=60
      retry_at=$(($(uptime_seconds)+pause))
    fi
    if [ -f "$MIHOMO_LOG" ] && [ "$(stat -c %s "$MIHOMO_LOG" 2>/dev/null || echo 0)" -gt 1048576 ]; then
      tail -n 200 "$MIHOMO_LOG" > "$MIHOMO_LOG.last" && : > "$MIHOMO_LOG"
    fi
    lock_release
  fi
done
