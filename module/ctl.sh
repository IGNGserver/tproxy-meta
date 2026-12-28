#!/system/bin/sh
# Synchronous control CLI for TProxy Meta (invoked by Android App via su -c)
MODDIR=${0%/*}
. "$MODDIR/lib.sh"
. "$MODDIR/status.sh"

ensure_daemon_alive() {
  if daemon_running; then
    [ ! -f "$RUNDIR/wifi.pending" ] || wake_daemon
    return 0
  fi
  nohup /system/bin/sh "$MODDIR/service.sh" manual </dev/null >/dev/null 2>&1 &
  for _ in 1 2 3 4 5 6 7 8 9 10; do
    sleep 0.1
    daemon_running && return 0
  done
  return 1
}

finish() {
  local rc
  rc=$1
  lock_release
  if [ "$ENABLED" = 1 ]; then
    ensure_daemon_alive || rc=1
    if [ "$cmd" = start ] || [ "$cmd" = toggle ] || [ "$cmd" = force-start ]; then wake_daemon; fi
  fi
  lock_acquire || exit 1
  cmd_status
  exit "$rc"
}

apply_state() {
  local restart
  restart=$1
  cp "$STATE_CONF" "$RUNDIR/state.previous" || exit 1
  save_state || exit 1
  if reconcile "$restart" "$2"; then finish 0; fi
  # Restore desired state too. A still-healthy old core needs no second restart.
  mv "$RUNDIR/state.previous" "$STATE_CONF" || exit 1
  load_state
  if is_mihomo_running && [ "$(cat "$RUNDIR/core.profile" 2>/dev/null)" != "$ACTIVE_PROFILE" ]; then
    reconcile 1
  else
    reconcile 0
  fi
  echo "策略应用失败，已回退设置，请检查运行状态" >&2
  finish 1
}

replace_list() {
  local file tmp
  file=$1
  tmp="$file.tmp.$$"
  cat > "$tmp" || exit 1
  case "$file" in
    "$WIFI_BYPASS_CONF") ;;
    "$PIN_CONF")
      awk -F '\t' 'NF!=2 || length($1)!=17 || $1 !~ /^[0-9a-fA-F:]+$/ || !length($2) {exit 1}' "$tmp" || exit 2;;
    *)
      awk '{sub(/#.*/, ""); gsub(/^[[:space:]]+|[[:space:]]+$/, "")}
           length && $0 !~ /^[a-zA-Z0-9_.]+(@[0-9]+)?$/ {exit 1}' "$tmp" || exit 2;;
  esac
  cp "$file" "$RUNDIR/list.previous" && mv "$tmp" "$file" || exit 1
  if reconcile 0; then finish 0; fi
  mv "$RUNDIR/list.previous" "$file" || exit 1
  reconcile 0
  echo "新名单未生效，已恢复原名单" >&2
  finish 1
}

commit_profile() {
  local pid token stage dest changed kind
  pid=$1 token=$2
  valid_id "$pid" && valid_id "$token" && [ "$pid" != "$token" ] || return 2
  case "$token" in stage_*) ;; *) return 2;; esac
  [ "$token" != "$ACTIVE_PROFILE" ] || return 2
  stage="$PROFILES_DIR/$token"
  dest="$PROFILES_DIR/$pid"
  [ -s "$stage/raw.yaml" ] && [ -s "$stage/runtime.yaml" ] || return 1
  if [ -f "$stage/expected.yaml" ] && ! cmp -s "$stage/expected.yaml" "$dest/raw.yaml"; then
    echo "原配置已变化，请复制草稿后重新读取" >&2
    return 1
  fi
  ensure_profile_workdir "$pid" || return 1
  validate_profile "$stage/runtime.yaml" "$dest/workdir" || { echo "运行配置校验失败" >&2; return 1; }
  changed=1
  cmp -s "$dest/runtime.yaml" "$stage/runtime.yaml" && changed=0
  for kind in raw runtime; do
    if [ -f "$dest/$kind.yaml" ]; then
      cp "$dest/$kind.yaml" "$dest/$kind.previous" || return 1
    fi
  done
  mv "$stage/raw.yaml" "$dest/raw.yaml" || return 1
  if ! mv "$stage/runtime.yaml" "$dest/runtime.yaml"; then
    if [ -f "$dest/raw.previous" ]; then mv "$dest/raw.previous" "$dest/raw.yaml"; else rm -f "$dest/raw.yaml"; fi
    return 1
  fi
  if [ "$pid" = "$ACTIVE_PROFILE" ] && [ "$ENABLED" = 1 ] && [ "$changed" = 1 ]; then
    IPV6_MODE=$(profile_ipv6 "$dest/runtime.yaml")
    if ! reload_profile "$dest" && ! reconcile 1 validated; then
      mv "$dest/runtime.previous" "$dest/runtime.yaml" && mv "$dest/raw.previous" "$dest/raw.yaml" || return 1
      if reconcile 1; then
        echo "新配置未就绪，已恢复原服务" >&2
      else
        echo "已回退配置，原服务恢复失败" >&2
      fi
      return 1
    fi
  fi
  rm -rf "$stage"
  echo OK
}

cmd="$1"
[ "$#" -gt 0 ] || exit 2
shift
lock_acquire || exit 1
load_state

case "$cmd" in
  status) cmd_status ;;
  diagnostics) cmd_diagnostics "$1" ;;
  uid-info)
    case "$1" in ''|*[!a-zA-Z0-9_.]*) exit 2;; esac
    refresh_packages && list_app_uids "$1"
    ;;
  start|force-start|stop|toggle)
    case "$cmd" in
      start) ENABLED=1;;
      force-start)
        ENABLED=1
        cur_ssid=$(get_current_wifi_ssid)
        if is_ssid_in_bypass_list "$cur_ssid"; then
          printf '%s' "$cur_ssid" > "$WIFI_OVERRIDE" || exit 1
        fi
        ;;
      stop) ENABLED=0;;
      toggle) if [ "$ENABLED" = 1 ]; then ENABLED=0; else ENABLED=1; fi;;
    esac
    save_state || exit 1
    reconcile 0
    finish "$?"
    ;;
  resume-wifi)
    rm -f "$WIFI_OVERRIDE"
    reconcile 0
    finish "$?"
    ;;
  reload)
    reconcile 1
    finish "$?"
    ;;
  set|switch-profile)
    key=$1 val=$2
    if [ "$cmd" = switch-profile ]; then key=ACTIVE_PROFILE val=$1; fi
    restart=0
    case "$key:$val" in
      ACTIVE_PROFILE:*)
        valid_id "$val" && [ -f "$PROFILES_DIR/$val/runtime.yaml" ] || exit 2
        if [ "$val" != "$ACTIVE_PROFILE" ]; then
          ACTIVE_PROFILE=$val
          prepare_core || exit 1
          restart=1
        fi
        ;;
      PROXY_MODE:rule|PROXY_MODE:global|PROXY_MODE:direct)
        old=$PROXY_MODE
        if is_mihomo_running; then
          core_request PATCH /configs "{\"mode\":\"$val\"}" || { echo "内核拒绝切换模式" >&2; exit 1; }
        fi
        PROXY_MODE=$val
        if ! save_state; then
          core_request PATCH /configs "{\"mode\":\"$old\"}"
          exit 1
        fi
        finish 0
        ;;
      APP_MODE:all|APP_MODE:whitelist|APP_MODE:blacklist) APP_MODE=$val;;
      WIFI_AUTO_SLEEP:[01]) WIFI_AUTO_SLEEP=$val; rm -f "$WIFI_OVERRIDE";;
      RESTORE_ON_BOOT:[01]) RESTORE_ON_BOOT=$val;;
      BYPASS_VPN_APPS:[01]) BYPASS_VPN_APPS=$val;;
      ENABLED:[01]) ENABLED=$val;;
      WIFI_SLEEP_MODE:deep|WIFI_SLEEP_MODE:fast) WIFI_SLEEP_MODE=$val;;
      DNS_MODE:system|DNS_MODE:auto) DNS_MODE=$val;;
      FAILURE_POLICY:direct|FAILURE_POLICY:block) FAILURE_POLICY=$val;;
      *) exit 2;;
    esac
    if [ "$restart" = 1 ]; then apply_state 1 validated; else apply_state 0; fi
    ;;
  get-wifi-bypass) cat "$WIFI_BYPASS_CONF" ;;
  set-wifi-bypass) replace_list "$WIFI_BYPASS_CONF" ;;
  get-wifi-pins) cat "$PIN_CONF" ;;
  set-wifi-pins) replace_list "$PIN_CONF" ;;
  list-saved-wifi) list_saved_wifi ;;
  profile-ipv6)
    valid_id "$1" || exit 2
    profile_ipv6 "$PROFILES_DIR/$1/runtime.yaml"
    ;;
  get-profiles)
    if [ -f "$PROFILES_DIR/index.json" ]; then cat "$PROFILES_DIR/index.json"; else echo "[]"; fi
    ;;
  save-profiles)
    tmp="$PROFILES_DIR/index.json.tmp.$$"
    cat > "$tmp" && mv "$tmp" "$PROFILES_DIR/index.json" || exit 1
    echo OK
    ;;
  commit-profile) commit_profile "$1" "$2" ;;
  write-profile)
    pid=$1 kind=$2
    valid_id "$pid" && [ "$pid" != "$ACTIVE_PROFILE" ] || exit 2
    case "$kind:$pid" in raw:*|runtime:*|expected:stage_*) ;; *) exit 2;; esac
    mkdir -p "$PROFILES_DIR/$pid" || exit 1
    tmp="$PROFILES_DIR/$pid/$kind.yaml.tmp.$$"
    cat > "$tmp" && mv "$tmp" "$PROFILES_DIR/$pid/$kind.yaml" || exit 1
    echo OK
    ;;
  read-profile)
    valid_id "$1" || exit 2
    kind=${2:-raw}
    case "$kind" in raw|runtime) ;; *) exit 2;; esac
    cat "$PROFILES_DIR/$1/$kind.yaml"
    ;;
  delete-profile)
    valid_id "$1" || exit 2
    [ "$1" != "$ACTIVE_PROFILE" ] || { echo "不可删除使用中的配置" >&2; exit 1; }
    rm -rf "${PROFILES_DIR:?}/${1:?}" || exit 1
    echo OK
    ;;
  test-config)
    valid_id "$1" || exit 2
    ensure_profile_workdir "$1" || exit 1
    "$BIN" -t -d "$PROFILES_DIR/$1/workdir" -f "$PROFILES_DIR/$1/runtime.yaml" > "$RUNDIR/test.out" 2>&1 || { echo "配置校验失败" >&2; exit 1; }
    echo OK
    ;;
  get-packages|set-packages)
    case "$1" in
      whitelist) file=$WHITELIST_CONF;;
      blacklist) file=$BLACKLIST_CONF;;
      native) file=$NATIVE_CONF;;
      *) exit 2;;
    esac
    if [ "$cmd" = get-packages ]; then cat "$file"; else replace_list "$file"; fi
    ;;
  logs)
    # Do not export the raw core log, validation output or legacy SSID/UID messages.
    grep -E '^\[[^]]+\] (phase=|network transport=|rules target=|core ready |core config reloaded|health |dns cache |daemon started enabled=|config validation failed|rules install |failure guard )' "$LOGFILE" 2>/dev/null | tail -n 80
    ;;
  list-cmfa)
    base="/data/user/0/com.github.metacubex.clash.meta/files/imported"
    if [ -d "$base" ]; then
      for d in "$base"/*; do [ -f "$d/config.yaml" ] && basename "$d"; done
    fi
    ;;
  read-cmfa)
    valid_id "$1" || exit 2
    cat "/data/user/0/com.github.metacubex.clash.meta/files/imported/$1/config.yaml"
    ;;
  *) echo "Unsupported ctl command" >&2; exit 2;;
esac
