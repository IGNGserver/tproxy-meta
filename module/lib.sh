#!/system/bin/sh
# Shared library for TProxy Meta Root module (KernelSU / Magisk / APatch)
MODDIR="/data/adb/modules/tproxy_meta"
DATADIR="/data/adb/tproxy_meta"
APP_PKG="io.github.igngserver.tproxymeta"
umask 077
RUNDIR="$DATADIR/run"
WIFI_OVERRIDE="$RUNDIR/wifi.once"
BIN="$MODDIR/bin/mihomo"

detect_busybox() {
  for bb in \
    /data/adb/ksu/bin/busybox \
    /data/adb/magisk/busybox \
    /data/adb/ap/bin/busybox \
    /system/bin/busybox \
    /system/xbin/busybox; do
    if [ -x "$bb" ]; then
      printf '%s' "$bb"
      return 0
    fi
  done
  command -v busybox 2>/dev/null || true
}

BUSYBOX=$(detect_busybox)
IP="/system/bin/ip"
IPT="/system/bin/iptables"
IP6T="/system/bin/ip6tables"
SS="/system/bin/ss"

STATE_CONF="$DATADIR/state.conf"
SECRET_FILE="$DATADIR/secret"
WHITELIST_CONF="$DATADIR/whitelist.conf"
BLACKLIST_CONF="$DATADIR/blacklist.conf"
WIFI_BYPASS_CONF="$DATADIR/wifi_bypass.conf"
PROFILES_DIR="$DATADIR/profiles"
GEO_DIR="$DATADIR/geo"

DAEMON_PIDFILE="$RUNDIR/daemon.pid"
MIHOMO_PIDFILE="$RUNDIR/mihomo.pid"
RUNTIME_STATEFILE="$RUNDIR/runtime.state"
LAST_ERRFILE="$RUNDIR/last_error"
LOGFILE="$RUNDIR/daemon.log"
MIHOMO_LOG="$RUNDIR/mihomo.log"
LOCKFILE="$RUNDIR/op.lock"
ACTIVE_HASHFILE="$RUNDIR/rules.hash"
VPN_CACHE_FILE="$RUNDIR/vpn_uids.cache"
PHASE_FILE="$RUNDIR/phase"

TPROXY_PORT=7893
MIXED_PORT=7890
DNS_PORT=1053
API_PORT=19093
TPROXY6_PORT=7894
DNS6_PORT=7895
# One masked bit, subject to a runtime rule collision check on each ROM.
FWMARK="0x200000"
# Run mihomo under uid=0, gid=23333 (CAP_NET_ADMIN for TPROXY + clean gid-owner loop bypass without altering fwmark)
MIHOMO_GID=23333
TABLE_ID=19860
# After AOSP secure VPN and prohibit-non-VPN, before implicit network selection.
RULE_PREF=14500
. "$MODDIR/apps.sh"
. "$MODDIR/network.sh"
. "$MODDIR/policy.sh"
. "$MODDIR/lifecycle.sh"

mkdir -p "$RUNDIR" "$DATADIR" "$PROFILES_DIR" "$GEO_DIR"

log_msg() {
  ts=$(date "+%m-%d %H:%M:%S")
  echo "[$ts] $1" >> "$LOGFILE"
  lines=$(wc -l < "$LOGFILE" 2>/dev/null || echo 0)
  if [ "$lines" -gt 400 ]; then
    tail -n 200 "$LOGFILE" > "${LOGFILE}.tmp" && mv "${LOGFILE}.tmp" "$LOGFILE"
  fi
}

lock_acquire() {
  local boot_id tries
  exec 9>>"$LOCKFILE" || return 1
  tries=0
  until /system/bin/flock -n 0 <&9; do
    tries=$((tries+1))
    if [ "$tries" -ge 120 ]; then
      echo "Backend busy" >&2
      exec 9>&-
      return 1
    fi
    sleep 0.1
  done
  # The run directory persists across boots, kernel routes and marks do not.
  boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
  if [ -n "$boot_id" ] && [ "$boot_id" != "$(cat "$RUNDIR/boot.id" 2>/dev/null)" ]; then
    rm -f "$RUNDIR"/chain.[46].TPMETA_* "$RUNDIR/owned.4" "$RUNDIR/owned.6" "$RUNDIR/blocked" "$RUNDIR/packages.time" \
      "$RUNDIR/wifi.stable" "$RUNDIR/wifi.pending" "$WIFI_OVERRIDE" "$ACTIVE_HASHFILE" "$PHASE_FILE" \
      "$RUNDIR/network" "$RUNDIR/resolver.net" "$RUNDIR/core.at" "$RUNDIR/reload.at" "$RUNDIR/rules.at" "$LAST_ERRFILE"
    echo "$boot_id" > "$RUNDIR/boot.id" || return 1
  fi
}

lock_release() {
  exec 9>&-
}

daemon_running() {
  read -r dpid < "$DAEMON_PIDFILE" || return 1
  case "$dpid" in ''|*[!0-9]*) return 1;; esac
  tr '\000' '\n' < "/proc/$dpid/cmdline" | grep -Fxq "$MODDIR/service.sh"
} 2>/dev/null

valid_id() {
  case "$1" in ''|*[!a-zA-Z0-9_-]*) return 1;; esac
}

ensure_defaults() {
  if [ ! -s "$SECRET_FILE" ]; then
    if [ -r /proc/sys/kernel/random/uuid ]; then
      tr -d '-' < /proc/sys/kernel/random/uuid > "$SECRET_FILE"
    else
      od -An -N16 -tx1 /dev/urandom | tr -d ' \n' > "$SECRET_FILE"
    fi
    chmod 600 "$SECRET_FILE"
  fi
  if [ ! -f "$STATE_CONF" ]; then
    cat > "$STATE_CONF" <<'EOF'
ENABLED=0
ACTIVE_PROFILE=
PROXY_MODE=rule
APP_MODE=all
WIFI_AUTO_SLEEP=0
RESTORE_ON_BOOT=1
BYPASS_VPN_APPS=1
WIFI_SLEEP_MODE=fast
DNS_MODE=auto
FAILURE_POLICY=direct
EOF
    chmod 600 "$STATE_CONF"
  fi
  [ -f "$NATIVE_CONF" ] || touch "$NATIVE_CONF"
  [ -f "$PIN_CONF" ] || touch "$PIN_CONF"
  if [ ! -f "$WHITELIST_CONF" ]; then
    touch "$WHITELIST_CONF"
  fi
  if [ ! -f "$BLACKLIST_CONF" ]; then
    touch "$BLACKLIST_CONF"
  fi
  if [ ! -f "$WIFI_BYPASS_CONF" ]; then
    touch "$WIFI_BYPASS_CONF"
  fi
}

load_state() {
  ensure_defaults
  ENABLED=0
  ACTIVE_PROFILE=""
  PROXY_MODE="rule"
  APP_MODE="all"
  WIFI_AUTO_SLEEP=0
  RESTORE_ON_BOOT=1
  BYPASS_VPN_APPS=1
  # Preserve deep sleep for existing v2 configurations.
  WIFI_SLEEP_MODE=deep
  DNS_MODE=auto
  FAILURE_POLICY=direct
  while IFS='=' read -r k v; do
    case "$k" in
      ''|'#'*) continue ;;
      ENABLED) ENABLED="$v" ;;
      ACTIVE_PROFILE) ACTIVE_PROFILE="$v" ;;
      PROXY_MODE) PROXY_MODE="$v" ;;
      APP_MODE) APP_MODE="$v" ;;
      WIFI_AUTO_SLEEP) WIFI_AUTO_SLEEP="$v" ;;
      RESTORE_ON_BOOT) RESTORE_ON_BOOT="$v" ;;
      BYPASS_VPN_APPS) BYPASS_VPN_APPS="$v" ;;
      WIFI_SLEEP_MODE) case "$v" in fast|deep) WIFI_SLEEP_MODE=$v;; esac ;;
      DNS_MODE) case "$v" in auto|system) DNS_MODE=$v;; esac ;;
      FAILURE_POLICY) case "$v" in direct|block) FAILURE_POLICY=$v;; esac ;;
    esac
  done < "$STATE_CONF"
  valid_id "$ACTIVE_PROFILE" || ACTIVE_PROFILE=""
  case "$PROXY_MODE" in rule|global|direct) ;; *) PROXY_MODE=rule;; esac
  case "$APP_MODE" in all|whitelist|blacklist) ;; *) APP_MODE=whitelist;; esac
  IPV6_MODE=$(profile_ipv6 "$PROFILES_DIR/$ACTIVE_PROFILE/runtime.yaml")
}

save_state() {
  local tmp
  tmp="${STATE_CONF}.tmp.$$"
  cat > "$tmp" <<EOF || return 1
ENABLED=$ENABLED
ACTIVE_PROFILE=$ACTIVE_PROFILE
PROXY_MODE=$PROXY_MODE
APP_MODE=$APP_MODE
WIFI_AUTO_SLEEP=$WIFI_AUTO_SLEEP
RESTORE_ON_BOOT=$RESTORE_ON_BOOT
BYPASS_VPN_APPS=$BYPASS_VPN_APPS
WIFI_SLEEP_MODE=$WIFI_SLEEP_MODE
DNS_MODE=$DNS_MODE
FAILURE_POLICY=$FAILURE_POLICY
EOF
  chmod 600 "$tmp" || return 1
  mv "$tmp" "$STATE_CONF"
}

get_current_wifi_ssid() {
  local ssid
  ssid=""
  # 1. Android 11+ cmd wifi status (returns raw UTF-8 SSID without location permission)
  if command -v cmd >/dev/null 2>&1; then
    ssid=$(cmd wifi status 2>/dev/null | sed -n 's/^Wifi is connected to "\(.*\)"$/\1/p; s/^WifiInfo: SSID: "\(.*\)", BSSID:.*/\1/p' | head -n 1)
  fi
  # 2. Fallback: dumpsys wifi
  if [ -z "$ssid" ] || [ "$ssid" = "<unknown ssid>" ]; then
    ssid=$(dumpsys -t 3 wifi 2>/dev/null | sed -n 's/.*mWifiInfo SSID: "\([^"]*\)".*Supplicant state: COMPLETED.*/\1/p' | head -n 1)
  fi
  # 3. Fallback: iw dev wlan0 link
  if [ -z "$ssid" ] || [ "$ssid" = "<unknown ssid>" ]; then
    if [ -x /system/bin/iw ]; then
      ssid=$(/system/bin/iw dev wlan0 link 2>/dev/null | sed -n 's/^[[:space:]]*SSID: //p' | head -n 1)
    fi
  fi
  case "$ssid" in
    ""|"<unknown ssid>"|"<none>") printf '' ;;
    *) printf '%s' "$ssid" ;;
  esac
}

is_ssid_in_bypass_list() {
  [ -n "$1" ] || return 1
  [ -r "$WIFI_BYPASS_CONF" ] || return 1
  SSID_VALUE="$1" awk '
    /^[[:space:]]*#/ { next }
    {
      sub(/\r$/, "")
      if ($0 != "" && $0 == ENVIRON["SSID_VALUE"]) { found=1; exit 0 }
    }
    END { exit !found }
  ' "$WIFI_BYPASS_CONF"
}

list_saved_wifi() {
  cmd wifi list-networks 2>/dev/null | awk '
    NR == 1 { next }
    {
      sub(/\r$/, "")
      sub(/^[[:space:]]*[0-9]+[[:space:]]+/, "")
      sub(/[[:space:]]+[^[:space:]]+[[:space:]]*$/, "")
      if ($0 != "" && !seen[$0]++) print $0
    }
  '
}

ensure_profile_workdir() {
  local pid pdir wdir gf
  pid="$1"
  pdir="$PROFILES_DIR/$pid"
  wdir="$pdir/workdir"
  mkdir -p "$wdir" || return 1
  for gf in geoip.metadb geosite.dat ASN.mmdb Country.mmdb; do
    if [ -f "$GEO_DIR/$gf" ] && [ ! -e "$wdir/$gf" ]; then
      ln -sf "$GEO_DIR/$gf" "$wdir/$gf"
    fi
  done
}

is_mihomo_running() {
  read -r mpid < "$MIHOMO_PIDFILE" || return 1
  case "$mpid" in ''|*[!0-9]*) return 1;; esac
  [ "$(readlink "/proc/$mpid/exe")" = "$BIN" ]
} 2>/dev/null

stop_mihomo() {
  rm -f "$RUNDIR/core.ready"
  if is_mihomo_running; then
    kill "$mpid" 2>/dev/null
    i=0
    while [ "$i" -lt 15 ] && is_mihomo_running; do
      sleep 0.1
      i=$((i + 1))
    done
    if is_mihomo_running; then kill -9 "$mpid" 2>/dev/null; fi
  fi
  rm -f "$MIHOMO_PIDFILE"
}

ports_ready() {
  "$SS" -H -ltnup 2>/dev/null | awk -v dual="$IPV6_MODE" -v t6="$TPROXY6_PORT" -v d6="$DNS6_PORT" -v owner="pid=$mpid," -v t="$TPROXY_PORT" -v d="$DNS_PORT" -v a="$API_PORT" -v m="$MIXED_PORT" '
    index($0,owner) { n=split($5,p,":"); seen[$1,p[n]]=1 }
    END { if (dual=="dual" && !(seen["tcp",t6] && seen["udp",t6] && seen["tcp",d6] && seen["udp",d6])) exit 1
          exit !(seen["tcp",t] && seen["udp",t] && seen["tcp",d] && seen["udp",d] && seen["tcp",a] && seen["tcp",m]) }'
}

# Open read/write to avoid waiting for a reader during daemon startup/shutdown.
wake_daemon() {
  if [ -p "$RUNDIR/net.events" ]; then
    printf 'reevaluate\n' 7<>"$RUNDIR/net.events" >&7
  fi
}

start_mihomo() {
  local pid cfg wdir i
  pid=$ACTIVE_PROFILE
  cfg="$PROFILES_DIR/$pid/runtime.yaml"
  wdir="$PROFILES_DIR/$pid/workdir"
  # Rotate mihomo log if too big
  if [ -f "$MIHOMO_LOG" ]; then
    mlines=$(wc -l < "$MIHOMO_LOG" 2>/dev/null || echo 0)
    [ "$mlines" -gt 500 ] && tail -n 200 "$MIHOMO_LOG" > "${MIHOMO_LOG}.tmp" && mv "${MIHOMO_LOG}.tmp" "$MIHOMO_LOG"
  fi

  # Launch mihomo with uid=0, gid=$MIHOMO_GID so it has CAP_NET_ADMIN for TPROXY
  # while iptables --gid-owner $MIHOMO_GID cleanly exempts 100% of mihomo sockets
  # The waiter owns no locks. It wakes the service on exit, including SIGKILL.
  # Publish the child PID, never the waiter's PID, for listener ownership checks.
  rm -f "$MIHOMO_PIDFILE"
  (
    trap '' HUP
    "$BUSYBOX" setuidgid 0:"$MIHOMO_GID" "$BIN" -d "$wdir" -f "$cfg" &
    child=$!
    echo "$child" > "$MIHOMO_PIDFILE.tmp" && mv "$MIHOMO_PIDFILE.tmp" "$MIHOMO_PIDFILE" || {
      kill "$child" 2>/dev/null
      exit 1
    }
    wait "$child"
    if [ "$(cat "$RUNDIR/core.ready" 2>/dev/null)" = "$child" ]; then wake_daemon; fi
  ) 7>&- 8>&- 9>&- </dev/null >> "$MIHOMO_LOG" 2>&1 &
  i=0
  while [ ! -s "$MIHOMO_PIDFILE" ] && [ "$i" -lt 20 ]; do
    sleep 0.05
    i=$((i + 1))
  done
  if ! read -r mpid < "$MIHOMO_PIDFILE"; then
    echo "Mihomo 启动失败，未收到 PID" > "$LAST_ERRFILE"
    return 1
  fi

  i=0
  while [ "$i" -lt 25 ]; do
    if ! kill -0 "$mpid" 2>/dev/null; then
      echo "Mihomo 提前退出，请检查配置或端口冲突" > "$LAST_ERRFILE"
      log_msg "core exited early"
      rm -f "$MIHOMO_PIDFILE"
      return 1
    fi
    if is_mihomo_running && ports_ready; then
      echo "$mpid" > "$RUNDIR/core.ready"
      date +%s > "$RUNDIR/core.at"
      echo "$pid" > "$RUNDIR/core.profile"
      log_msg "core ready pid=$mpid mode=$PROXY_MODE ipv6=$IPV6_MODE"
      return 0
    fi
    sleep 0.2
    i=$((i + 1))
  done
  echo "Mihomo 未能监听全部代理、DNS 和控制端口，请检查端口冲突" > "$LAST_ERRFILE"
  log_msg "ERROR: required listeners missing for pid=$mpid"
  stop_mihomo
  return 1
}
