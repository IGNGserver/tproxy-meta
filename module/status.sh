#!/system/bin/sh

json_escape() {
  printf '%s' "$1" | LC_ALL=C tr '\000-\037' ' ' | sed 's/\\/\\\\/g; s/"/\\"/g'
}

bool() {
  if [ "$1" = 1 ]; then printf true; else printf false; fi
}

count_entries() {
  awk '!/^[[:space:]]*(#|$)/ {c++} END {print c+0}' "$1"
}

inspect_runtime() {
  load_state
  phase=$(cat "$PHASE_FILE" 2>/dev/null || echo stopped)
  alive=false ready=false intact=false daemon=false takeover=false
  mpid=""
  if is_mihomo_running; then
    alive=true
    ports_ready && ready=true
  else
    mpid=""
  fi
  daemon_running && daemon=true
  rules_intact && intact=true
  lerr=$(cat "$LAST_ERRFILE" 2>/dev/null)
  if [ "$phase" = active ] || [ "$phase" = bypass ]; then
    if [ "$ready" != true ] || [ "$intact" != true ] || [ -f "$RUNDIR/blocked" ]; then
      phase=degraded
      lerr="监听端口或路由失效，等待守护进程恢复"
    elif [ "$phase" = active ]; then
      # An empty whitelist is the core-only diagnostic baseline.
      if [ "$APP_MODE" != whitelist ] || grep -Eq '^whitelist[|][0-9]' "$ACTIVE_HASHFILE"; then
        takeover=true
      fi
    fi
  fi
  if [ "$ENABLED" = 1 ] && [ "$daemon" != true ]; then
    phase=error
    lerr="守护进程未运行，请重载"
  fi
  case "$phase" in
    active|stopped) legacy=$phase;;
    suspended|bypass) legacy=sleep_wifi;;
    *) legacy=error;;
  esac
  transport=unknown validated=0
  if [ -f "$RUNDIR/network" ] && [ "$ENABLED" = 1 ]; then
    read -r _ transport validated < "$RUNDIR/network"
  fi
}

# status is a private controller RPC. Never use its contents as a support bundle.
cmd_status() {
  local cur_ssid onbypass vpncnt
  inspect_runtime
  cur_ssid=$(get_current_wifi_ssid)
  onbypass=false
  if [ "$phase" = suspended ] || [ "$phase" = bypass ]; then
    onbypass=true
  elif [ -n "$cur_ssid" ] && [ "$(cat "$WIFI_OVERRIDE" 2>/dev/null)" = "$cur_ssid" ] &&
       is_ssid_in_bypass_list "$cur_ssid" && pinned_wifi_matches "$cur_ssid"; then
    onbypass=true
  fi
  vpncnt=0
  if [ "$BYPASS_VPN_APPS" = 1 ] && [ -s "$APP_MAP" ] && [ -f "$VPN_CACHE_FILE" ]; then
    vpncnt=$(read_pkg_uids "$VPN_CACHE_FILE" | awk '{print NF+0}')
  fi
  printf '{"protocol":2,"enabled":%s,"runtimeState":"%s","phase":"%s","mihomoRunning":%s,"mihomoPid":"%s","daemonRunning":%s,"rulesIntact":%s,' \
    "$(bool "$ENABLED")" "$legacy" "$phase" "$alive" "$mpid" "$daemon" "$intact"
  printf '"listenersReady":%s,"takeoverActive":%s,"transport":"%s","validated":%s,"ipv6Mode":"%s","dnsMode":"%s","failurePolicy":"%s","wifiSleepMode":"%s",' \
    "$ready" "$takeover" "$transport" "$(bool "$validated")" "$IPV6_MODE" "$DNS_MODE" "$FAILURE_POLICY" "$WIFI_SLEEP_MODE"
  printf '"activeProfile":"%s","proxyMode":"%s","appMode":"%s","wifiAutoSleep":%s,"currentWifiSsid":"%s","onBypassWifi":%s,"wifiBypassCount":%d,' \
    "$ACTIVE_PROFILE" "$PROXY_MODE" "$APP_MODE" "$(bool "$WIFI_AUTO_SLEEP")" "$(json_escape "$cur_ssid")" "$onbypass" "$(count_entries "$WIFI_BYPASS_CONF")"
  printf '"restoreOnBoot":%s,"bypassVpnApps":%s,"vpnBypassCount":%d,"whitelistCount":%d,"blacklistCount":%d,"nativeCount":%d,' \
    "$(bool "$RESTORE_ON_BOOT")" "$(bool "$BYPASS_VPN_APPS")" "$vpncnt" "$(count_entries "$WHITELIST_CONF")" "$(count_entries "$BLACKLIST_CONF")" "$(count_entries "$NATIVE_CONF")"
  printf '"secret":"%s","apiPort":%d,"mixedPort":%d,"tproxyPort":%d,"lastError":"%s"}\n' \
    "$(json_escape "$(cat "$SECRET_FILE")")" "$API_PORT" "$MIXED_PORT" "$TPROXY_PORT" "$(json_escape "$lerr")"
}

# Kernel counters, not a deduction from requested settings. A missing counter
# (including whitelist default return) cannot establish an application's path.
return_hits() {
  local uid
  uid=$4
  if [ -z "$uid" ]; then echo null; return; fi
  "$1" -w 3 -t "$2" -nvxL "$3" 2>/dev/null | awk -v uid="$uid" '
    $3=="RETURN" && $1 ~ /^[0-9]+$/ {
      for (i=4;i<=NF;i++) if ($i=="UID" && $(i+1)=="match" && $(i+2)==uid) {hits+=$1; seen=1}
    }
    END {if (seen) print hits+0; else print "null"}'
}

cmd_diagnostics() {
  local uid v6 guard vpn tracking
  uid=$1
  case "$uid" in *[!0-9]*) return 2;; esac
  inspect_runtime
  guard=false vpn=false tracking=false
  if [ -f "$RUNDIR/blocked" ] && "$IPT" -w 3 -t filter -C OUTPUT -j TPMETA_FAIL 2>/dev/null &&
     "$IP6T" -w 3 -t filter -C OUTPUT -j TPMETA_FAIL 2>/dev/null; then guard=true; fi
  probe_network
  if [ "$TRANSPORT" = vpn ] || [ -n "$VPN_IFACES" ]; then vpn=true; fi
  if [ "$intact" = true ] && [ "$(cat "$RUNDIR/tracking" 2>/dev/null)" = 1 ]; then tracking=true; fi
  if [ "$IPV6_MODE" = dual ]; then
    v6=$(return_hits "$IP6T" mangle TPMETA_OUT "$uid")
  else
    v6=$(return_hits "$IP6T" filter TPMETA_OUT6 "$uid")
  fi
  printf '{"phase":"%s","coreAlive":%s,"listenersReady":%s,"rulesIntact":%s,"takeoverActive":%s,"guardAttached":%s,"flowTracking":%s,' \
    "$phase" "$alive" "$ready" "$intact" "$takeover" "$guard" "$tracking"
  printf '"transport":"%s","validated":%s,"vpnObserved":%s,"dnsMode":"%s","ipv6Mode":"%s","fwmark":"%s","priority":%d,"table":%d,' \
    "$TRANSPORT" "$(bool "$VALIDATED")" "$vpn" "$DNS_MODE" "$IPV6_MODE" "$MARK_MASK" "$RULE_PREF" "$TABLE_ID"
  printf '"ipv4Route":"%s","ipv6Route":"%s","iptablesBackend":"%s",' \
    "$(route_status 4)" "$(route_status 6)" "$(json_escape "$("$IPT" --version 2>/dev/null || echo unknown)")"
  printf '"coreAt":%d,"reloadAt":%d,"networkAt":%d,"rulesAt":%d,"ipv4ReturnHits":%s,"natReturnHits":%s,"ipv6ReturnHits":%s}\n' \
    "$(cat "$RUNDIR/core.at" 2>/dev/null || echo 0)" "$(cat "$RUNDIR/reload.at" 2>/dev/null || echo 0)" "$(cat "$RUNDIR/network.at" 2>/dev/null || echo 0)" "$(cat "$RUNDIR/rules.at" 2>/dev/null || echo 0)" \
    "$(return_hits "$IPT" mangle TPMETA_OUT "$uid")" "$(return_hits "$IPT" nat TPMETA_DNS "$uid")" "$v6"
}
