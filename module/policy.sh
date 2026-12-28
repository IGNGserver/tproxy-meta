#!/system/bin/sh
# Generate the same exclusions for every local path. No UID test in PREROUTING:
# only packets routed back through lo with our mark can reach the core.
MARK_MASK="$FWMARK/$FWMARK"
LAN4="0.0.0.0/8 10.0.0.0/8 100.64.0.0/10 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.168.0.0/16 224.0.0.0/4 240.0.0.0/4"
LAN6="::/128 ::1/128 fe80::/10 fc00::/7 ff00::/8"

emit_exclusions() {
  local chain family kind u iface cidr ranges
  chain=$1 family=$2 kind=$3
  if [ "$kind" = mangle ]; then
    # tcp_fwmark_accept can copy the incoming mark onto the core's reply.
    echo "-A $chain -m owner --gid-owner $MIHOMO_GID -j MARK --set-xmark 0x0/$FWMARK"
    echo "-A $chain -m owner --uid-owner 0-1999 -m mark --mark $MARK_MASK -j MARK --set-xmark 0x0/$FWMARK"
  fi
  echo "-A $chain -m owner --gid-owner $MIHOMO_GID -j RETURN"
  echo "-A $chain -m owner --uid-owner 0-1999 -j RETURN"
  # Respect Android explicit network selection, protect() and VPN devices.
  echo "-A $chain -m mark ! --mark 0x0/0x30000 -j RETURN"
  for iface in tun+ wg+ ppp+ ipsec+ $VPN_IFACES; do
    echo "-A $chain -o $iface -j RETURN"
  done
  for u in $OWN_UIDS $PORTAL_UIDS $VPN_UIDS $NATIVE_UIDS $BL_UIDS; do
    echo "-A $chain -m owner --uid-owner $u -j RETURN"
  done
  ranges=$LAN4
  [ "$family" = 6 ] && ranges=$LAN6
  for cidr in $ranges; do echo "-A $chain -d $cidr -j RETURN"; done
}

emit_selected() {
  local chain match action u
  chain=$1 match=$2 action=$3
  if [ "$APP_MODE" = whitelist ]; then
    for u in $WL_UIDS; do
      echo "-A $chain $match -m owner --uid-owner $u -j $action"
    done
  else
    echo "-A $chain $match -j $action"
  fi
}

emit_mangle() {
  local family addr port proto
  family=$1 addr=127.0.0.1 port=$TPROXY_PORT
  if [ "$family" = 6 ]; then addr=::1 port=$TPROXY6_PORT; fi
  echo '*mangle'
  echo ':TPMETA_PRE - [0:0]'
  echo ':TPMETA_OUT - [0:0]'
  for proto in tcp udp; do
    if [ "$family" = 6 ] && [ "$DNS_MODE" = auto ]; then
      echo "-A TPMETA_PRE -p $proto --dport 53 -m mark --mark $MARK_MASK -j TPROXY --on-port $DNS6_PORT --on-ip ::1 --tproxy-mark $MARK_MASK"
    fi
    echo "-A TPMETA_PRE -p $proto -m mark --mark $MARK_MASK -j TPROXY --on-port $port --on-ip $addr --tproxy-mark $MARK_MASK"
  done
  emit_exclusions TPMETA_OUT "$family" mangle
  if [ "$family" = 4 ] || [ "$DNS_MODE" = system ]; then
    for proto in tcp udp; do echo "-A TPMETA_OUT -p $proto --dport 53 -j RETURN"; done
  fi
  if [ "$TRACK" = 1 ]; then
    # Keep only our bit on the original direction. Never import netd or VPN bits.
    # An established native flow must not be seized when leaving a trusted Wi-Fi.
    echo "-A TPMETA_OUT -m conntrack --ctdir REPLY -j RETURN"
    echo "-A TPMETA_OUT -m connmark --mark $MARK_MASK -j MARK --set-xmark $MARK_MASK"
    echo "-A TPMETA_OUT -m conntrack --ctstate ESTABLISHED,RELATED -j RETURN"
  fi
  if [ "$TARGET" = active ]; then
    for proto in tcp udp; do
      emit_selected TPMETA_OUT "-p $proto" "MARK --set-xmark $MARK_MASK"
    done
    if [ "$TRACK" = 1 ]; then
      echo "-A TPMETA_OUT -m mark --mark $MARK_MASK -j CONNMARK --set-xmark $MARK_MASK"
    fi
  fi
}

emit_dns() {
  local proto
  echo '*nat'
  echo ':TPMETA_DNS - [0:0]'
  for proto in tcp udp; do echo "-A TPMETA_DNS -p $proto ! --dport 53 -j RETURN"; done
  emit_exclusions TPMETA_DNS 4 nat
  if [ "$TARGET" = active ] && [ "$DNS_MODE" = auto ]; then
    for proto in tcp udp; do
      emit_selected TPMETA_DNS "-p $proto --dport 53" "REDIRECT --to-ports $DNS_PORT"
    done
  fi
}

emit_filter() {
  local family chain purpose reject proto
  family=$1 chain=$2 purpose=$3
  echo '*filter'
  echo ":$chain - [0:0]"
  emit_exclusions "$chain" "$family" filter
  reject=REJECT
  [ "$family" = 6 ] && reject="REJECT --reject-with icmp6-adm-prohibited"
  if [ "$purpose" = block ] || { [ "$TARGET" = active ] && [ "$IPV6_MODE" = fallback ]; }; then
    for proto in tcp udp; do
      if [ "$DNS_MODE" = system ]; then echo "-A $chain -p $proto --dport 53 -j RETURN"; fi
      emit_selected "$chain" "-p $proto" "$reject"
    done
  fi
}

# One transaction per table. -n preserves every foreign chain. The chain declarations
# replace only our bodies. Hook deletion/reinsertion happens within the same COMMIT.
hook() {
  local spec
  spec=$1
  printf '%s\n' "$EXISTING" | awk -v spec="-A $spec" '$0==spec {sub(/^-A /,"-D "); print}'
  printf '%s\n' "-I ${spec%% *} 1 ${spec#* }"
}

# Foreign MARK writers may not have a matching ip rule yet. Refuse a value
# containing our bit. Generic system save/restore masks are not allocations.
mark_available() {
  local values value
  values=$(awk '
    $1=="-A" && $2!="TPMETA_OUT" && $2!="TPMETA_PRE" {
      for (i=3;i<NF;i++) if ($i ~ /^--(set-xmark|set-mark|or-mark|xor-mark|tproxy-mark)$/) {
        split($(i+1),a,"/"); print a[1]
      }
    }' | sort -u)
  for value in $values; do
    case "$value" in *[!0-9a-fA-Fx]*) return 1;; esac
    [ $((value & FWMARK)) -eq 0 ] || return 1
  done
  return 0
}

apply_table() {
  local family table name ipt EXISTING chain chains
  family=$1 table=$2 name=$3
  ipt=$IPT
  [ "$family" = 6 ] && ipt=$IP6T
  EXISTING=$("$ipt" -w 3 -t "$table" -S) || return 1
  case "$table" in
    mangle)
      printf '%s\n' "$EXISTING" | mark_available || {
        log_msg "rules install refused conflicting fwmark"
        return 1
      }
      chains="TPMETA_OUT TPMETA_PRE";;
    nat) chains=TPMETA_DNS;;
    filter) chains=$name;;
    *) return 1;;
  esac
  for chain in $chains; do
    if [ ! -f "$RUNDIR/chain.$family.$chain" ] &&
       printf '%s\n' "$EXISTING" | grep -Eq "^(-N $chain$|-A $chain |.* -j $chain$)"; then
      log_msg "rules install refused unowned chain"
      return 1
    fi
  done
  {
    case "$table" in
      mangle)
        emit_mangle "$family"
        hook "PREROUTING -i lo -j TPMETA_PRE"
        hook "OUTPUT -j TPMETA_OUT"
        ;;
      nat)
        emit_dns
        hook "OUTPUT -j TPMETA_DNS"
        ;;
      filter)
        emit_filter "$family" "$name" "$4"
        hook "OUTPUT -j $name"
        ;;
    esac
    echo COMMIT
  } > "$RUNDIR/rules.next" || return 1
  for chain in $chains; do touch "$RUNDIR/chain.$family.$chain" || return 1; done
  "$ipt-restore" -w 3 -n < "$RUNDIR/rules.next"
}

drop_chain() {
  local ipt table parent chain family listing
  ipt=$1 table=$2 parent=$3 chain=$4
  shift 4
  family=4
  [ "$ipt" = "$IP6T" ] && family=6
  [ -f "$RUNDIR/chain.$family.$chain" ] || return 0
  listing=$("$ipt" -w 3 -t "$table" -S) || return 1
  if printf '%s\n' "$listing" | grep -Fxq -- "-N $chain"; then
    while "$ipt" -w 3 -t "$table" -D "$parent" "$@" -j "$chain" 2>/dev/null; do :; done
    "$ipt" -w 3 -t "$table" -F "$chain" && "$ipt" -w 3 -t "$table" -X "$chain" || return 1
  fi
  rm -f "$RUNDIR/chain.$family.$chain"
}

# Reject collisions before modifying anything. An identical rule with no ownership
# record is foreign too. Do not replace/flush system tables, even during recovery.
check_route() {
  local family rules routes masks mask
  family=$1
  rules=$("$IP" "-$family" rule show) || return 1
  routes=$("$IP" "-$family" route show table all) || return 1
  route_found=$(printf '%s\n' "$routes" | awk -v table="$TABLE_ID" '
    $0 ~ (" table " table "( |$)") {
      if ($1=="local" && $2=="default" && $3=="dev" && $4=="lo") n++
      else bad=1
    }
    END {if (bad || n>1) exit 1; print n+0}') || return 1
  rule_found=$(printf '%s\n' "$rules" | awk -v pref="$RULE_PREF:" -v mark="$MARK_MASK" -v tab="$TABLE_ID" '
    $1==pref || $0 ~ (" lookup " tab "( |$)") {
      if ($1==pref && $2=="from" && $3=="all" && $4=="fwmark" && $5==mark && $6=="lookup" && $7==tab && NF==7) n++
      else bad=1
    }
    END {if (bad || n>1) exit 1; print n+0}') || return 1
  if [ "$route_found$rule_found" != 00 ] && [ ! -f "$RUNDIR/owned.$family" ]; then return 1; fi
  if [ "$rule_found" = 1 ] && [ "$(cat "$RUNDIR/owned.$family")" != rule ]; then return 1; fi
  masks=$(printf '%s\n' "$rules" | awk -v pref="$RULE_PREF:" '$1!=pref {
    for(i=1;i<NF;i++) if($i=="fwmark") {
      n=split($(i+1),a,"/"); print (n==2 ? a[2] : "0xffffffff")
    }
  }' | sort -u)
  for mask in $masks; do
    case "$mask" in *[!0-9a-fA-Fx]*) return 1;; esac
    [ $((mask & FWMARK)) -eq 0 ] || return 1
  done
  return 0
}

route_status() {
  if ! "$IP" "-$1" rule show >/dev/null 2>&1 || ! "$IP" "-$1" route show table all >/dev/null 2>&1; then
    echo unknown
  elif ! check_route "$1"; then
    echo conflict
  else
    case "$route_found$rule_found" in
      11) echo installed;;
      00) echo absent;;
      *) echo incomplete;;
    esac
  fi
}

ensure_route() {
  local family default
  family=$1 default=0.0.0.0/0
  [ "$family" = 6 ] && default=::/0
  check_route "$family" || return 1
  if [ "$route_found" = 0 ]; then
    "$IP" "-$family" route add local "$default" dev lo table "$TABLE_ID" || return 1
    if [ "$rule_found" = 0 ]; then echo route > "$RUNDIR/owned.$family" || return 1; fi
  fi
  if [ "$rule_found" = 0 ]; then
    "$IP" "-$family" rule add pref "$RULE_PREF" fwmark "$MARK_MASK" lookup "$TABLE_ID" || return 1
    echo rule > "$RUNDIR/owned.$family" || return 1
  fi
}

drop_route() {
  local family default
  family=$1 default=0.0.0.0/0
  [ -f "$RUNDIR/owned.$family" ] || return 0
  [ "$family" = 6 ] && default=::/0
  local rules routes
  if [ "$(cat "$RUNDIR/owned.$family")" = rule ]; then
    if ! "$IP" "-$family" rule del pref "$RULE_PREF" fwmark "$MARK_MASK" lookup "$TABLE_ID" 2>/dev/null; then
      rules=$("$IP" "-$family" rule show) || return 1
      if printf '%s\n' "$rules" | awk -v p="$RULE_PREF:" -v m="$MARK_MASK" -v t="$TABLE_ID" \
        '$1==p && $5==m && $7==t {found=1} END {exit !found}'; then return 1; fi
    fi
    echo route > "$RUNDIR/owned.$family" || return 1
  fi
  if ! "$IP" "-$family" route del local "$default" dev lo table "$TABLE_ID" 2>/dev/null; then
    routes=$("$IP" "-$family" route show table all) || return 1
    if printf '%s\n' "$routes" | grep -Eq "^local default dev lo .*table $TABLE_ID( |$)"; then return 1; fi
  fi
  rm -f "$RUNDIR/owned.$family"
}

drop_guards() {
  [ -f "$RUNDIR/blocked" ] || return 0
  drop_chain "$IPT" filter OUTPUT TPMETA_FAIL || return 1
  drop_chain "$IP6T" filter OUTPUT TPMETA_FAIL || return 1
  rm -f "$RUNDIR/blocked"
}

block_selected() {
  touch "$RUNDIR/blocked" || return 1
  apply_table 4 filter TPMETA_FAIL block && apply_table 6 filter TPMETA_FAIL block
}

teardown_rules() {
  local rc
  rc=0
  drop_chain "$IPT" mangle OUTPUT TPMETA_OUT || rc=1
  drop_chain "$IPT" nat OUTPUT TPMETA_DNS || rc=1
  drop_chain "$IP6T" filter OUTPUT TPMETA_OUT6 || rc=1
  drop_chain "$IPT" mangle PREROUTING TPMETA_PRE -i lo || rc=1
  drop_chain "$IP6T" mangle OUTPUT TPMETA_OUT || rc=1
  drop_chain "$IP6T" mangle PREROUTING TPMETA_PRE -i lo || rc=1
  drop_route 6 || rc=1
  drop_route 4 || rc=1
  if [ "$1" != keep_guard ]; then drop_guards || rc=1; fi
  if [ "$rc" = 0 ]; then rm -f "$ACTIVE_HASHFILE" "$RUNDIR/rules.sum"; fi
  return "$rc"
}

# Snapshot the installed bodies too. A jump to an empty/truncated chain is unhealthy.
table_snapshot() {
  local lines
  lines=$("$1" -w 3 -t "$2" -S) || return 1
  if [ "$2" = mangle ]; then printf '%s\n' "$lines" | mark_available || return 1; fi
  printf '%s\n' "$lines" | awk -v chain="$3" -v table="$2" '
    $0=="-A OUTPUT -j " chain {n++; print}
    $1=="-A" && $2==chain {body++; print}
    table=="mangle" && $0=="-A PREROUTING -i lo -j TPMETA_PRE" {pre++; print}
    table=="mangle" && $2=="TPMETA_PRE" && / -j TPROXY / {tp++; print}
    END {exit !(n==1 && body && (table!="mangle" || (pre==1 && tp>=2)))}'
}

rules_digest() {
  local snapshot
  snapshot=$(
    check_route 4 && [ "$route_found$rule_found" = 11 ] || exit 1
    table_snapshot "$IPT" mangle TPMETA_OUT || exit 1
    table_snapshot "$IPT" nat TPMETA_DNS || exit 1
    if [ "$IPV6_MODE" = dual ]; then
      check_route 6 && [ "$route_found$rule_found" = 11 ] || exit 1
      table_snapshot "$IP6T" mangle TPMETA_OUT
    else
      table_snapshot "$IP6T" filter TPMETA_OUT6
    fi
  ) || return 1
  printf '%s' "$snapshot" | cksum
}

rules_intact() {
  local digest
  [ -s "$ACTIVE_HASHFILE" ] && [ -s "$RUNDIR/rules.sum" ] || return 1
  digest=$(rules_digest) && [ "$digest" = "$(cat "$RUNDIR/rules.sum")" ]
}

install_rules() {
  local digest
  if [ "$IPV6_MODE" = dual ]; then check_route 6 || return 1; fi
  ensure_route 4 || return 1
  if [ "$IPV6_MODE" = dual ]; then ensure_route 6 || return 1; fi
  TRACK=1
  # Some ROMs omit xt_connmark. Keep targeted policy even without flow retention.
  if ! apply_table 4 mangle; then
    TRACK=0
    apply_table 4 mangle || return 1
  fi
  if [ "$IPV6_MODE" = dual ]; then
    if ! apply_table 6 mangle; then
      [ "$TRACK" = 1 ] || return 1
      TRACK=0
      apply_table 6 mangle && apply_table 4 mangle || return 1
    fi
  else
    apply_table 6 filter TPMETA_OUT6 fallback || return 1
  fi
  apply_table 4 nat || return 1
  digest=$(rules_digest) || return 1
  echo "$digest" > "$RUNDIR/rules.sum" || return 1
  echo "$TRACK" > "$RUNDIR/tracking" || return 1
  printf '%s' "$CUR_HASH" > "$ACTIVE_HASHFILE.tmp" && mv "$ACTIVE_HASHFILE.tmp" "$ACTIVE_HASHFILE" || return 1
  date +%s > "$RUNDIR/rules.at"
  log_msg "rules target=$TARGET apps=$APP_MODE ipv6=$IPV6_MODE dns=$DNS_MODE tracking=$TRACK"
}
