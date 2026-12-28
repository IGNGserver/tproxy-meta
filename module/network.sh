#!/system/bin/sh
# Default-network evidence from ConnectivityService. Do not equate Wi-Fi association
# with the effective route. Ignore request lists, historical agents and unrelated Wi-Fi.
network_snapshot() {
  awk '
    /Active default network:|mActiveDefaultNetwork[=:]/ {
      s=$0; sub(/^.*(Active default network:|mActiveDefaultNetwork[=:])[[:space:]]*/, "", s)
      if (s ~ /^[0-9]+/) net=s+0
      else if (s ~ /^(none|null|-1)/) offline=1
    }
    /NetworkAgentInfo/ && /Transports:|TRANSPORT_/ {
      s=$0
      if (s ~ /network\{[0-9]+\}/) sub(/^.*network\{/, "",s)
      else if (s ~ / - [0-9]+\]/) sub(/^.* - /,"",s)
      else next
      id=s+0
      if (seen[id]++) next
      if ($0 ~ /Transports: [A-Z_|]*VPN|TRANSPORT_VPN/) {
        t[id]="vpn"; iface=$0
        if (iface ~ /InterfaceName: /) {
          sub(/^.*InterfaceName: /,"",iface); sub(/[^a-zA-Z0-9_.-].*$/,"",iface)
          if (length(iface)>0 && length(iface)<16 && iface!="null") vpns[iface]=1
        }
      } else if ($0 ~ /Transports: WIFI|TRANSPORT_WIFI/) t[id]="wifi"
      else if ($0 ~ /Transports: CELLULAR|TRANSPORT_CELLULAR/) t[id]="cellular"
      else t[id]="other"
      valid[id]=($0 ~ /(^|[^A-Z_])VALIDATED([^A-Z_]|$)/ && $0 !~ /CAPTIVE_PORTAL|PARTIAL_CONNECTIVITY/)
    }
    END {
      if (net in t) printf "%s %s %d",net,t[net],valid[net]
      else if (offline) printf "none offline 0"
      else printf "unknown unknown 0"
      for (v in vpns) printf " %s",v
      print ""
    }'
}

probe_network() {
  local snapshot
  snapshot=$(dumpsys -t 3 connectivity 2>/dev/null | network_snapshot)
  read -r NET_ID TRANSPORT VALIDATED VPN_IFACES <<EOF
$snapshot
EOF
  [ -n "$TRANSPORT" ] || TRANSPORT=unknown
  SSID=""
  if [ "$TRANSPORT" = wifi ] && [ "$WIFI_AUTO_SLEEP" = 1 ]; then
    SSID=$(get_current_wifi_ssid)
  fi
}

pinned_wifi_matches() {
  local bssid pins
  [ -s "$PIN_CONF" ] || return 0
  pins=$(SSID_VALUE="$1" awk -F '\t' '$2==ENVIRON["SSID_VALUE"] {print tolower($1)}' "$PIN_CONF")
  [ -n "$pins" ] || return 0
  bssid=$(cmd wifi status 2>/dev/null | sed -n 's/.*BSSID: \([0-9a-fA-F:]*\).*/\1/p' | head -n 1 | tr A-F a-f)
  case "$bssid" in ""|02:00:00:00:00:00|00:00:00:00:00:00) return 1;; esac
  printf '%s\n' "$pins" | grep -Fxq "$bssid"
}

# A transient unknown reading never creates trust or clears a manual override.
# Only a second stable observation can enter bypass. Confirmed departure resumes now.
wifi_target() {
  local previous once candidate since now lost
  TARGET=active
  if [ "$WIFI_AUTO_SLEEP" != 1 ]; then
    if [ -f "$WIFI_OVERRIDE" ] || [ -f "$RUNDIR/wifi.stable" ] || [ -f "$RUNDIR/wifi.pending" ]; then
      rm -f "$WIFI_OVERRIDE" "$RUNDIR/wifi.stable" "$RUNDIR/wifi.pending" "$RUNDIR/wifi.lost"
    fi
    return 0
  fi
  previous=$(cat "$RUNDIR/wifi.stable" 2>/dev/null)
  if [ "$TRANSPORT" = unknown ] || [ "$TRANSPORT" = offline ] ||
     { [ "$TRANSPORT" = wifi ] && [ "$VALIDATED" = 1 ] && [ -z "$SSID" ]; }; then
    rm -f "$RUNDIR/wifi.pending"
    now=$(uptime_seconds)
    lost=$(cat "$RUNDIR/wifi.lost" 2>/dev/null)
    if [ -z "$lost" ] || [ "$lost" -gt "$now" ]; then
      lost=$now
      echo "$lost" > "$RUNDIR/wifi.lost"
    fi
    # Loss of all default-network evidence must not authorize indefinite bypass.
    if [ $((now-lost)) -gt 30 ]; then
      rm -f "$RUNDIR/wifi.stable"
      return 0
    fi
    if [ -n "$previous" ] && is_ssid_in_bypass_list "$previous" &&
       { [ "$NET_ID" = unknown ] || [ "$TRANSPORT" = offline ] || [ "$NET_ID" = "$(cat "$RUNDIR/wifi.net" 2>/dev/null)" ]; }; then
      TARGET=$WIFI_SLEEP_MODE
    fi
    return 0
  fi
  [ ! -f "$RUNDIR/wifi.lost" ] || rm -f "$RUNDIR/wifi.lost"
  once=$(cat "$WIFI_OVERRIDE" 2>/dev/null)
  if [ "$TRANSPORT" != wifi ] || [ "$VALIDATED" != 1 ] ||
     ! is_ssid_in_bypass_list "$SSID" || ! pinned_wifi_matches "$SSID"; then
    rm -f "$RUNDIR/wifi.pending" "$RUNDIR/wifi.stable" "$WIFI_OVERRIDE"
    return
  fi
  if [ "$once" = "$SSID" ]; then
    rm -f "$RUNDIR/wifi.pending" "$RUNDIR/wifi.stable"
    return
  fi
  rm -f "$WIFI_OVERRIDE"
  if [ "$previous" != "$SSID" ]; then
    rm -f "$RUNDIR/wifi.stable"
    candidate=$(cat "$RUNDIR/wifi.pending" 2>/dev/null)
    now=$(uptime_seconds)
    since=$(cat "$RUNDIR/wifi.since" 2>/dev/null)
    if [ "$candidate" != "$SSID" ] || [ -z "$since" ] || [ "$now" -lt "$since" ]; then
      printf '%s' "$SSID" > "$RUNDIR/wifi.pending"
      echo "$now" > "$RUNDIR/wifi.since"
      return
    fi
    [ $((now-since)) -ge 3 ] || return 0
    printf '%s' "$SSID" > "$RUNDIR/wifi.stable"
    rm -f "$RUNDIR/wifi.pending"
  fi
  if [ "$NET_ID" != "$(cat "$RUNDIR/wifi.net" 2>/dev/null)" ]; then echo "$NET_ID" > "$RUNDIR/wifi.net"; fi
  TARGET=$WIFI_SLEEP_MODE
}

record_network() {
  local old
  old=$(cat "$RUNDIR/network" 2>/dev/null)
  if [ "$old" != "$NET_ID $TRANSPORT $VALIDATED" ]; then
    echo "$NET_ID $TRANSPORT $VALIDATED" > "$RUNDIR/network.tmp" && mv "$RUNDIR/network.tmp" "$RUNDIR/network"
    date +%s > "$RUNDIR/network.at"
    log_msg "network transport=$TRANSPORT validated=$VALIDATED"
  fi
  if [ "$VALIDATED" = 1 ] && [ "$NET_ID" != "$(cat "$RUNDIR/resolver.net" 2>/dev/null)" ]; then
    if is_mihomo_running && ! core_request POST /cache/dns/flush ''; then
      log_msg "dns cache flush unavailable"
    fi
    echo "$NET_ID" > "$RUNDIR/resolver.net"
  fi
}
