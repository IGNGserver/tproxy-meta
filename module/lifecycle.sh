#!/system/bin/sh

uptime_seconds() {
  local elapsed rest
  read -r elapsed rest < /proc/uptime
  echo "${elapsed%%.*}"
}

profile_ipv6() {
  if [ -f "$1" ] && head -n 1 "$1" | grep -Fxq '# tproxy-meta dual'; then
    echo dual
  else
    echo fallback
  fi
}

set_phase() {
  local legacy
  case "$1" in
    bypass|suspended) legacy=sleep_wifi;;
    degraded|error) legacy=error;;
    starting|switching) legacy=stopped;;
    *) legacy=$1;;
  esac
  [ "$1" != "$(cat "$PHASE_FILE" 2>/dev/null)" ] || return 0
  echo "$1" > "$PHASE_FILE.tmp" && mv "$PHASE_FILE.tmp" "$PHASE_FILE" || return 1
  echo "$legacy" > "$RUNTIME_STATEFILE.tmp" && mv "$RUNTIME_STATEFILE.tmp" "$RUNTIME_STATEFILE" || return 1
  log_msg "phase=$1"
}

# The credential travels only over stdin to the PID-verified loopback controller.
core_request() {
  local method path body code
  method=$1 path=$2 body=$3
  is_mihomo_running && ports_ready || return 1
  code=$({
    printf '%s %s HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n' "$method" "$path"
    printf 'Authorization: Bearer %s\r\nContent-Type: application/json\r\nContent-Length: %s\r\n\r\n%s' \
      "$(cat "$SECRET_FILE")" "${#body}" "$body"
  } | "$BUSYBOX" nc -w 2 127.0.0.1 "$API_PORT" 2>/dev/null | awk 'NR==1 {print $2}')
  case "$code" in 2[0-9][0-9]) return 0;; *) return 1;; esac
}

validate_profile() {
  local cfg work
  cfg=$1 work=$2
  [ -s "$cfg" ] && [ -x "$BIN" ] && [ -x "$BUSYBOX" ] || return 1
  # Only accept compiled real-address DNS. Never give synthetic addresses to
  # native, system or VPN flows. Do not copy validator output into public logs.
  awk -v mode="$PROXY_MODE" '
    FILENAME==ARGV[1] {secret=$0; next}
    /^[^[:space:]#]/ {dns=0}
    /^dns:[[:space:]]*$/ {dns=1; sections++}
    dns && /^  enhanced-mode:/ {
      if ($0 !~ /^  enhanced-mode: redir-host[[:space:]]*$/) exit 1
      real++
    }
    /^secret:/ {if (secret !~ /^[a-zA-Z0-9_-]+$/) exit 1; $0="secret: \047" secret "\047"; ns++}
    /^mode:/ {$0="mode: " mode; nm++}
    {print}
    END {if (ns!=1 || nm!=1 || real!=1 || sections!=1) exit 1}' "$SECRET_FILE" "$cfg" > "$cfg.checked" || {
      rm -f "$cfg.checked"
      return 1
    }
  if ! "$BIN" -t -d "$work" -f "$cfg.checked" > "$RUNDIR/test.out" 2>&1; then
    rm -f "$cfg.checked"
    return 1
  fi
  mv "$cfg.checked" "$cfg"
}

# An in-place profile edit keeps the same working directory and listeners.
# Put the checked copy inside Mihomo's allowed home for the controller request.
# A profile switch or port-family change requires a validated cold start.
reload_profile() {
  local home candidate result
  home=$1
  [ "$(cat "$RUNDIR/core.profile" 2>/dev/null)" = "$ACTIVE_PROFILE" ] || return 1
  [ "$(profile_ipv6 "$home/runtime.previous")" = "$IPV6_MODE" ] || return 1
  rules_intact && is_mihomo_running && ports_ready || return 1
  candidate=$(mktemp "$home/workdir/.tproxy-reload.XXXXXXXX") || return 1
  result=1
  if cat "$home/runtime.yaml" > "$candidate" &&
     core_request PUT /configs "{\"path\":\"$candidate\"}" &&
     is_mihomo_running && ports_ready; then
    date +%s > "$RUNDIR/reload.at"
    log_msg "core config reloaded"
    result=0
  fi
  rm -f "$candidate"
  return "$result"
}

prepare_core() {
  if ! valid_id "$ACTIVE_PROFILE"; then
    echo "尚未选择配置文件" > "$LAST_ERRFILE"
    return 1
  fi
  ensure_profile_workdir "$ACTIVE_PROFILE" || return 1
  if ! validate_profile "$PROFILES_DIR/$ACTIVE_PROFILE/runtime.yaml" "$PROFILES_DIR/$ACTIVE_PROFILE/workdir"; then
    echo "运行配置、DNS 模式或核心校验失败" > "$LAST_ERRFILE"
    log_msg "config validation failed"
    return 1
  fi
}

protect_failure() {
  if [ "$FAILURE_POLICY" = block ]; then
    block_selected || {
      log_msg "failure guard unavailable"
      echo "阻断规则无法安装，不能保证故障阻断" > "$LAST_ERRFILE"
      return 1
    }
  else
    drop_guards
  fi
}

degrade() {
  local next
  next=degraded
  protect_failure || next=error
  teardown_rules keep_guard || next=error
  set_phase "$next"
  return 1
}

reconcile() {
  local restart previous live desired previous_hash healthy
  restart=${1:-0}
  load_state
  previous=$(cat "$PHASE_FILE" 2>/dev/null)
  if [ "$ENABLED" != 1 ] || [ -f "$MODDIR/disable" ] || [ -f "$MODDIR/remove" ]; then
    if [ "$previous" != stopped ] || [ -f "$MIHOMO_PIDFILE" ] || [ -f "$ACTIVE_HASHFILE" ] || [ -f "$RUNDIR/blocked" ]; then
      teardown_rules || { set_phase error; return 1; }
      stop_mihomo
      rm -f "$WIFI_OVERRIDE" "$RUNDIR/wifi.stable" "$RUNDIR/wifi.pending"
      : > "$LAST_ERRFILE"
      set_phase stopped
    fi
    return 0
  fi

  # Restore ordinary connectivity before slow network/PackageManager probes
  # after a confirmed crash. Privacy mode has to install the UID guard first.
  if [ "$FAILURE_POLICY" = direct ] && [ -f "$ACTIVE_HASHFILE" ] && ! is_mihomo_running; then
    teardown_rules || { set_phase error; return 1; }
    set_phase degraded
  fi
  probe_network
  wifi_target
  record_network
  if [ "$TARGET" = deep ]; then
    if [ "$previous" != suspended ] || [ -f "$MIHOMO_PIDFILE" ] || [ -f "$ACTIVE_HASHFILE" ]; then
      teardown_rules || { set_phase error; return 1; }
      stop_mihomo
      : > "$LAST_ERRFILE"
      set_phase suspended
    fi
    return 0
  fi

  if ! load_policy; then
    echo "应用 UID 映射不可用，等待系统就绪" > "$LAST_ERRFILE"
    if [ -f "$ACTIVE_HASHFILE" ] && is_mihomo_running && ports_ready; then return 1; fi
    teardown_rules keep_guard
    set_phase error
    return 1
  fi
  live=0
  if is_mihomo_running && ports_ready; then live=1; fi
  if [ "$live" = 0 ] || [ "$restart" = 1 ]; then
    # A dead listener must be detached before a potentially slow config test.
    if [ "$live" = 0 ]; then
      if [ "$previous" = active ] || [ "$previous" = bypass ]; then
        log_msg "health listener lost"
      fi
      if ! protect_failure; then
        teardown_rules keep_guard
        set_phase error
        return 1
      fi
      if [ -f "$ACTIVE_HASHFILE" ] || [ -f "$RUNDIR/owned.4" ]; then
        teardown_rules keep_guard || { set_phase error; return 1; }
      fi
      set_phase starting
    fi
    if [ "$2" != validated ] && ! prepare_core; then
      if [ "$live" = 0 ]; then set_phase degraded; fi
      return 1
    fi
    if [ "$live" = 1 ]; then
      protect_failure || return 1
      set_phase switching
      teardown_rules keep_guard || { set_phase error; return 1; }
    fi
    stop_mihomo
    if ! start_mihomo; then degrade; return 1; fi
  fi

  desired=active
  [ "$TARGET" = fast ] && desired=bypass
  previous_hash=$(cat "$ACTIVE_HASHFILE" 2>/dev/null)
  healthy=0
  rules_intact && healthy=1
  if [ "$CUR_HASH" != "$previous_hash" ] || [ "$healthy" != 1 ]; then
    set_phase switching
    if ! install_rules; then
      echo "接管失败，请检查标记、路由冲突和内核扩展" > "$LAST_ERRFILE"
      log_msg "rules install or verification failed"
      # A rejected hot update can leave the old tables fully intact. Keep them
      # while the caller rolls back the setting under the same lock.
      if [ "$healthy" = 1 ] && rules_intact; then
        set_phase "$previous"
        return 1
      fi
      degrade
      return 1
    fi
  fi
  drop_guards || { set_phase error; return 1; }
  [ ! -s "$LAST_ERRFILE" ] || : > "$LAST_ERRFILE"
  set_phase "$desired"
}
