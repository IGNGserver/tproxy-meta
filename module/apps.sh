#!/system/bin/sh
# Called with the operation lock held. Never infer a work profile UID by arithmetic.
PACKAGES=/data/system/packages.list
APP_MAP="$RUNDIR/packages.map"
NATIVE_CONF="$DATADIR/native.conf"
PIN_CONF="$DATADIR/wifi_bssid.conf"

# Unqualified legacy entries refer to the owner. package@10 opts in user 10.
# One bulk PackageManager call per user, only on changes or the periodic refresh.
refresh_packages() {
  local stamp now last users user rows services pkg
  stamp=$(stat -c '%i:%Y:%s' "$PACKAGES" /data/system/users/*/package-restrictions.xml 2>/dev/null)
  now=$(uptime_seconds)
  last=$(cat "$RUNDIR/packages.time" 2>/dev/null)
  if [ -s "$APP_MAP" ] && [ -n "$stamp" ] && [ "$stamp" = "$(cat "$RUNDIR/packages.stamp" 2>/dev/null)" ] &&
     [ -n "$last" ] && [ "$now" -ge "$last" ] && [ $((now-last)) -lt 300 ]; then
    return 0
  fi
  users=$(pm list users 2>/dev/null | sed -n 's/.*UserInfo{\([0-9][0-9]*\):.*/\1/p')
  if [ -z "$users" ] && grep -Eq '@[1-9][0-9]*[[:space:]]*$' "$WHITELIST_CONF" "$BLACKLIST_CONF" "$NATIVE_CONF"; then
    # A temporarily unavailable UserManager must not quietly drop profile rules.
    return 1
  fi
  users=$(printf '0\n%s\n' "$users" | awk 'NF && !seen[$1]++')
  : > "$APP_MAP.tmp" || return 1
  : > "$VPN_CACHE_FILE.tmp" || return 1
  : > "$RUNDIR/portal.tmp" || return 1
  for user in $users; do
    rows=$(cmd package list packages -U --user "$user" 2>/dev/null | awk -v user="$user" '
      /^package:/ && $2 ~ /^uid:[0-9]+$/ {
        sub(/^package:/,"",$1); sub(/^uid:/,"",$2)
        if ($1 ~ /^[a-zA-Z0-9_.]+$/ && int($2/100000)==user) print $1,user,$2
      }')
    if [ -z "$rows" ]; then
      [ "$user" = 0 ] || return 1
      rows=$(awk '$2 ~ /^[0-9]+$/ && $2<100000 {print $1,0,$2}' "$PACKAGES" 2>/dev/null)
      [ -n "$rows" ] || return 1
    fi
    printf '%s\n' "$rows" >> "$APP_MAP.tmp" || return 1
    # Limit the exception to the OS-installed captive portal login component.
    cmd package list packages -s -U --user "$user" 2>/dev/null | awk -v user="$user" '
      $1 ~ /^package:com[.](android|google[.]android)[.]captiveportallogin$/ && $2 ~ /^uid:[0-9]+$/ {
        sub(/^uid:/,"",$2); if (int($2/100000)==user) print $2
      }' >> "$RUNDIR/portal.tmp"
    services=$(cmd package query-services --brief --components --user "$user" -a android.net.VpnService 2>/dev/null |
      awk -F/ 'NF==2 && $1 ~ /^[a-zA-Z0-9_.]+$/ {print $1}')
    for pkg in $services com.tailscale.ipn com.wireguard.android net.openvpn.openvpn de.blinkt.openvpn \
      com.github.metacubex.clash.meta com.follow.clash io.nekohasekai.sfa com.v2ray.ang com.v2ray.v2rayng com.surfboard.android; do
      printf '%s@%s\n' "$pkg" "$user" >> "$VPN_CACHE_FILE.tmp"
    done
  done
  mv "$APP_MAP.tmp" "$APP_MAP" && mv "$VPN_CACHE_FILE.tmp" "$VPN_CACHE_FILE" || return 1
  printf '%s' "$stamp" > "$RUNDIR/packages.stamp"
  mv "$RUNDIR/portal.tmp" "$RUNDIR/portal.uids" || return 1
  echo "$now" > "$RUNDIR/packages.time"
}

read_pkg_uids() {
  awk 'FILENAME == ARGV[1] {
    sub(/#.*/, ""); gsub(/[[:space:]]/, "")
    if (length) want[$0 (index($0,"@") ? "" : "@0")]=1
    next
  }
  ($1 "@" $2) in want && $3 ~ /^[0-9]+$/ { print $3 }' "$1" "$APP_MAP" |
    sort -nu | awk '{out=out sep $1; sep=" "} END {print out}'
}

load_policy() {
  refresh_packages || return 1
  WL_UIDS="" BL_UIDS="" VPN_UIDS=""
  case "$APP_MODE" in
    whitelist) WL_UIDS=$(read_pkg_uids "$WHITELIST_CONF");;
    blacklist) BL_UIDS=$(read_pkg_uids "$BLACKLIST_CONF");;
  esac
  NATIVE_UIDS=$(read_pkg_uids "$NATIVE_CONF")
  if [ "$BYPASS_VPN_APPS" = 1 ]; then VPN_UIDS=$(read_pkg_uids "$VPN_CACHE_FILE"); fi
  PORTAL_UIDS=$(tr '\n' ' ' < "$RUNDIR/portal.uids")
  OWN_UIDS=$(awk -v app="$APP_PKG" '$1==app && $3 ~ /^[0-9]+$/ {print $3}' "$APP_MAP" | tr '\n' ' ')
  CUR_HASH="$APP_MODE|$WL_UIDS|$BL_UIDS|$NATIVE_UIDS|$VPN_UIDS|$OWN_UIDS|$PORTAL_UIDS|$DNS_MODE|$IPV6_MODE|$TARGET|$VPN_IFACES|$FAILURE_POLICY"
}

list_app_uids() {
  # Private interactive lookup. Do not include names in the diagnostic export.
  awk -v pkg="$1" '{names[$3]=names[$3] sep[$3] $1; sep[$3]=","; if ($1==pkg) user[$3]=$2}
    END {for (u in user) print user[u],u,names[u]}' "$APP_MAP"
}
