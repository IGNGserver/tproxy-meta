"""Host-only control-plane tests. Android utilities and network writes are fakes."""
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

MODULE = Path(__file__).resolve().parents[2] / "module"
LIB = (MODULE / "lib.sh").read_text().replace(
    'MODDIR="/data/adb/modules/tproxy_meta"', 'MODDIR="$MODULE"'
).replace('DATADIR="/data/adb/tproxy_meta"', 'DATADIR="$FIXTURE"')
CTL = (MODULE / "ctl.sh").read_text().split('. "$MODDIR/status.sh"', 1)[1]

ENV = r'''
. "$MODDIR/status.sh"
lock_acquire() { :; }
daemon_running() { return 0; }
uptime_seconds() { echo "$NOW"; }
cmd() { return 1; }
dumpsys() { return 1; }
pm() { return 1; }
NOW=20
SSID=""
NET_ID=41
TRANSPORT=wifi
VALIDATED=1
TARGET=active
TRACK=1
VPN_IFACES="secure0"
OWN_UIDS=10111
VPN_UIDS=10222
NATIVE_UIDS=10333
WL_UIDS=10444
BL_UIDS=""
load_state
'''

# Minimal stateful stand-ins for ip rule / route. No host routing command is run.
ROUTES = r'''
IP=fake_ip
fake_ip() {
  local data f
  f=$1
  data="$RUNDIR/$2.$f"
  case "$3" in
    show) if [ -f "$data" ]; then cat "$data"; fi;;
    add)
      echo "$*" >> "$RUNDIR/mutations"
      case "$2" in
        rule) echo "$RULE_PREF: from all fwmark $MARK_MASK lookup $TABLE_ID" > "$data";;
        route) echo "local default dev lo table $TABLE_ID scope host" > "$data";;
      esac;;
    del) echo "$*" >> "$RUNDIR/mutations"; rm -f "$data";;
    *) return 1;;
  esac
}
'''

LIFECYCLE = r'''
load_policy() { CUR_HASH="$TARGET-$APP_MODE"; }
probe_network() { :; }
record_network() { :; }
prepare_core() { echo validate; [ "$BAD" != 1 ]; }
start_mihomo() { echo start; touch "$MIHOMO_PIDFILE"; LIVE=1; READY=1; }
stop_mihomo() { if [ "$LIVE" = 1 ]; then echo stop; fi; rm -f "$MIHOMO_PIDFILE"; LIVE=0; }
is_mihomo_running() { [ "$LIVE" = 1 ]; }
ports_ready() { [ "$READY" = 1 ]; }
teardown_rules() { echo detach; rm -f "$ACTIVE_HASHFILE"; }
install_rules() {
  [ "$READY" = 1 ] || exit 81
  echo "install $TARGET"
  [ "$FAIL_RULES" != 1 ] || return 1
  echo "$CUR_HASH" > "$ACTIVE_HASHFILE"
}
rules_intact() { test -s "$ACTIVE_HASHFILE"; }
block_selected() { echo block; }
ENABLED=1
WIFI_AUTO_SLEEP=1
WIFI_SLEEP_MODE=fast
ACTIVE_PROFILE=good
save_state
echo "Home" > "$WIFI_BYPASS_CONF"
'''


class Control(unittest.TestCase):
    def shell(self, script, *args, stdin="", code=0, cli=False, fixtures=None):
        with tempfile.TemporaryDirectory() as work:
            for name, content in (fixtures or {}).items():
                path = Path(work) / name
                path.write_text(content)
                path.chmod(0o700)
            source = LIB + ENV + script + ("\n" + CTL if cli else "")
            result = subprocess.run(
                [os.getenv("TEST_SHELL", "sh"), "-c", source, "fixture", *args],
                env=dict(os.environ, MODULE=str(MODULE), FIXTURE=work),
                input=stdin, text=True, capture_output=True, timeout=15
            )
            self.assertEqual(result.returncode, code, result.stderr + result.stdout)
            self.assertNotIn("syntax error", result.stderr)
            return result.stdout.strip()

    def test_native_first_every_path(self):
        for command, target in [
            ("emit_mangle 4", "MARK --set-xmark 0x200000/"),
            ("emit_mangle 6", "MARK --set-xmark 0x200000/"),
            ("emit_dns", "REDIRECT"),
            ("emit_filter 6 TPMETA_OUT6 fallback", "REJECT"),
            ("emit_filter 4 TPMETA_FAIL block", "REJECT")
        ]:
            with self.subTest(command=command):
                rules = self.shell('APP_MODE=blacklist; BL_UIDS=10555; ' + command)
                for guard in ["--gid-owner 23333", "--uid-owner 0-1999", "-o secure0", "0x0/0x30000",
                              "--uid-owner 10111", "--uid-owner 10222", "--uid-owner 10333", "--uid-owner 10555"]:
                    self.assertLess(rules.index(guard + " -j RETURN"), rules.index(target))
                self.assertNotIn("--set-mark ", rules)
                self.assertNotIn("--restore-mark", rules)

    def test_whitelist_dns_and_system(self):
        rules = self.shell("APP_MODE=whitelist; emit_dns")
        for proto in ["tcp", "udp"]:
            self.assertIn(f"-p {proto} --dport 53 -m owner --uid-owner 10444 -j REDIRECT", rules)
        self.assertIn("192.168.0.0/16 -j RETURN", rules)
        self.assertEqual(rules.count("REDIRECT"), 2)
        self.assertNotIn("REDIRECT", self.shell("DNS_MODE=system; emit_dns"))
        self.assertNotIn("REJECT", self.shell("TARGET=fast; emit_filter 6 TPMETA_OUT6 fallback"))
        self.assertNotIn("REDIRECT", self.shell("TARGET=fast; emit_dns"))

    def test_dual_and_drain(self):
        rules = self.shell("IPV6_MODE=dual; emit_mangle 6")
        self.assertEqual(rules.count("--on-port 7895 --on-ip ::1"), 2)
        self.assertEqual(rules.count("--on-port 7894 --on-ip ::1"), 2)
        self.assertIn("-j CONNMARK --set-xmark 0x200000/0x200000", rules)
        drain = self.shell("TARGET=fast; emit_mangle 4")
        self.assertIn("-m connmark --mark", drain)
        self.assertNotIn("-p tcp -j MARK", drain)
        self.assertNotIn("-j CONNMARK", drain)

    def test_atomic_table(self):
        rules = self.shell(r'''
IPT="$FIXTURE/ipt"
touch "$RUNDIR/chain.4.TPMETA_OUT"
apply_table 4 mangle || exit 1
''', fixtures={
            "ipt": '#!/bin/sh\necho "-A OUTPUT -j TPMETA_OUT"\necho "-A OUTPUT -j unrelated"\n',
            "ipt-restore": '#!/bin/sh\n[ "$*" = "-w 3 -n" ] || exit 1\ncat\n'
        })
        self.assertEqual(rules.splitlines()[0], "*mangle")
        self.assertEqual(rules.splitlines()[-1], "COMMIT")
        self.assertEqual(rules.count("-D OUTPUT -j TPMETA_OUT"), 1)
        self.assertEqual(rules.count("-I OUTPUT 1 -j TPMETA_OUT"), 1)
        self.assertIn("-I PREROUTING 1 -i lo -j TPMETA_PRE", rules)
        self.assertNotIn("unrelated", rules)

    def test_conflicts_never_mutate_foreign_routes(self):
        for file, line in [
            ("rule", "14500: from all lookup 200"),
            ("rule", "30000: from all fwmark 0x0/0x600000 lookup 10"),
            ("rule", "14500: from all fwmark 0x200000/0x200000 lookup 19860"),
            ("route", "default via 10.1.1.1 table 19860"),
            ("route", "local default dev lo table 19860 scope host")
        ]:
            with self.subTest(line=line):
                self.shell(ROUTES + f'echo "{line}" > "$RUNDIR/{file}.-4"\n' + '''
if ensure_route 4; then exit 6; fi
drop_route 4
test ! -e "$RUNDIR/mutations"
''')

    def test_routes_idempotent(self):
        result = self.shell(ROUTES + '''
for family in 4 6; do
  ensure_route "$family" && ensure_route "$family" || exit 1
  drop_route "$family"
  drop_route "$family"
done
cat "$RUNDIR/mutations"
''')
        self.assertEqual(len(result.splitlines()), 8)
        self.assertEqual(result.count("rule add pref 14500"), 2)
        self.assertNotIn("replace", result)

    def test_network_default_and_vpn(self):
        dump = """Active default network: 42
NetworkAgentInfo{network{41} lp{{InterfaceName: wlan0 Routes: []}} nc{[ Transports: WIFI Capabilities: INTERNET&NOT_VPN&VALIDATED ]}}
NetworkAgentInfo{network{42} nc{[ Transports: CELLULAR Capabilities: INTERNET&VALIDATED ]}}
NetworkAgentInfo{network{43} lp{{InterfaceName: corp0 Routes: []}} nc{[ Transports: VPN Capabilities: INTERNET ]}}
"""
        for net, expected in [(41, "wifi 1"), (42, "cellular 1"), (43, "vpn 0")]:
            result = self.shell("network_snapshot", stdin=dump.replace("network: 42", f"network: {net}"))
            self.assertEqual(result, f"{net} {expected} corp0")
        portal = dump.replace("network: 42", "network: 41").replace("NOT_VPN", "CAPTIVE_PORTAL")
        self.assertEqual(self.shell("network_snapshot", stdin=portal), "41 wifi 0 corp0")
        self.assertEqual(self.shell("network_snapshot", stdin="unrecognized"), "unknown unknown 0")

    def test_ssid_debounce_override_and_roaming(self):
        result = self.shell(r'''
WIFI_AUTO_SLEEP=1
WIFI_SLEEP_MODE=fast
SSID='Office\east'
printf '%s\n' "$SSID" > "$WIFI_BYPASS_CONF"
step() { wifi_target; echo "$TARGET"; }
step
NOW=22; step
NOW=23; step
NET_ID=42; step
SSID=""; step
SSID='Office\east'; printf '%s' "$SSID" > "$WIFI_OVERRIDE"; step
SSID=""; step
test -s "$WIFI_OVERRIDE" || exit 1
TRANSPORT=cellular; step
test ! -f "$WIFI_OVERRIDE"
''')
        self.assertEqual(result.splitlines(), ["active", "active", "fast", "fast", "fast", "active", "active", "active"])

    def test_secondary_shared_uid_and_last_line(self):
        result = self.shell(r'''
printf 'com.tencent.mm 0 10123\ncom.tencent.mm 10 1010123\nother 10 1010123\n' > "$APP_MAP"
printf 'com.tencent.mm@10\ncom.tencent.mm@10' > "$NATIVE_CONF"
read_pkg_uids "$NATIVE_CONF"
list_app_uids com.tencent.mm | sort
''')
        self.assertEqual(result.splitlines(), ["1010123", "0 10123 com.tencent.mm", "10 1010123 com.tencent.mm,other"])

    def test_ctl_json_and_redaction(self):
        helpers = r'''
get_current_wifi_ssid() { printf 'H"ome\\x\t'; }
printf 'private-value' > "$SECRET_FILE"
'''
        status = json.loads(self.shell(helpers, "status", cli=True))
        self.assertEqual(status["currentWifiSsid"], 'H"ome\\x ')
        self.assertEqual(status["protocol"], 2)
        self.assertEqual(status["runtimeState"], "stopped")
        report = self.shell(helpers, "diagnostics", cli=True)
        self.assertIsNone(json.loads(report)["natReturnHits"])
        for sensitive in ["private-value", "secret", "currentWifiSsid", "activeProfile"]:
            self.assertNotIn(sensitive, report)

    def test_invalid_args_and_no_implicit_wechat(self):
        self.shell("", "set-packages", "native", stdin="bad@1;false", code=2, cli=True)
        self.shell("", "set", "APP_MODE", "anything", code=2, cli=True)
        self.assertEqual(self.shell("", "get-packages", "native", cli=True), "")
        status = json.loads(self.shell("", "set-packages", "native", stdin="com.tencent.mm", cli=True))
        self.assertEqual(status["nativeCount"], 1)

    def test_reconcile_no_restarts_on_identical_events(self):
        events = self.shell(LIFECYCLE + '''
reconcile 0 || exit 1
reconcile 0 || exit 1
SSID=Home; reconcile 0
NOW=25; reconcile 0
SSID=""; reconcile 0
TRANSPORT=cellular; reconcile 0
cat "$PHASE_FILE"
''')
        self.assertEqual(events.splitlines(), ["validate", "start", "install active", "install fast", "install active", "active"])

    def test_dead_listener_guard_before_retry(self):
        events = self.shell(LIFECYCLE + '''
FAILURE_POLICY=block; save_state
reconcile 0 || exit 1
READY=0; BAD=1
if reconcile 0; then exit 1; fi
cat "$PHASE_FILE"
''')
        self.assertTrue(events.endswith("block\ndetach\nvalidate\ndegraded"), events)

    def test_validation_precedes_live_teardown(self):
        events = self.shell(LIFECYCLE + '''
reconcile 0 || exit 1
BAD=1
if reconcile 1; then exit 1; fi
cat "$PHASE_FILE"
''')
        self.assertEqual(events.splitlines(), ["validate", "start", "install active", "validate", "active"])

    def test_listener_pid_and_dual_readiness(self):
        result = self.shell(r'''
SS=fake_ss
mpid=45
fake_ss() {
  for proto in tcp udp; do
    for port in 7890 7893 19093 1053 $v6; do echo "$proto LISTEN 0 10 ::1:$port *:* users:((pid=$owner,fd=5))"; done
  done
}
owner=145; if ports_ready; then exit 1; fi
owner=45; ports_ready || exit 1
IPV6_MODE=dual; if ports_ready; then exit 1; fi
v6="7894 7895"; ports_ready && echo ready
''')
        self.assertEqual(result, "ready")

    def test_foreign_chain_rejected(self):
        self.shell(r"""
IPT=foreign
foreign() { echo "-N TPMETA_OUT"; }
if apply_table 4 mangle; then exit 1; fi
drop_chain "$IPT" mangle OUTPUT TPMETA_OUT
test ! -e "$RUNDIR/chain.4.TPMETA_OUT"
""")

    def test_route_delete_errors_retain_ownership(self):
        self.shell(ROUTES + r"""
ensure_route 4 || exit 1
deletion_fails() {
  if [ "$3" = del ]; then return 1; fi
  fake_ip "$@"
}
IP=deletion_fails
if drop_route 4; then exit 1; fi
[ "$(cat "$RUNDIR/owned.4")" = rule ] || exit 1
IP=fake_ip
drop_route 4 && test ! -f "$RUNDIR/owned.4"
""")

    def test_package_refresh_reinstall_and_vpn(self):
        result = self.shell(r"""
stat() { echo "$STAMP"; }
pm() { echo "UserInfo{10:Profile:30}"; }
cmd() {
  case "$2" in
    list)
      if [ "$6" = 10 ]; then echo "package:com.tencent.mm uid:1010123"
      else
        echo "package:com.tencent.mm uid:$OWNER"
        echo "package:custom.vpn uid:10200"
      fi;;
    query-services) echo "custom.vpn/.Demo";;
  esac
}
printf 'com.tencent.mm\ncom.tencent.mm@10\n' > "$NATIVE_CONF"
OWNER=10123; STAMP=1
load_policy || exit 1
echo "$NATIVE_UIDS/$VPN_UIDS"
OWNER=10456; STAMP=2
load_policy || exit 1
echo "$NATIVE_UIDS/$VPN_UIDS"
""")
        self.assertEqual(result.splitlines(), ["10123 1010123/10200", "10456 1010123/10200"])

    def test_bssid_optional_gate_and_unknown_limit(self):
        events = self.shell(r"""
WIFI_AUTO_SLEEP=1; WIFI_SLEEP_MODE=fast; SSID=Home
echo Home > "$WIFI_BYPASS_CONF"
printf '01:02:03:04:05:06\tHome\n' > "$PIN_CONF"
cmd() { echo "WifiInfo: SSID: Home, BSSID: $mac, other"; }
step() { wifi_target; echo "$TARGET"; }
mac=02:00:00:00:00:00; step
NOW=25; step
mac=01:02:03:04:05:06; step
NOW=28; step
TRANSPORT=unknown; NET_ID=unknown; step
NOW=59; step
""")
        self.assertEqual(events.splitlines(), ["active", "active", "active", "fast", "fast", "active"])

    def test_deep_sleep_and_recovery(self):
        result = self.shell(LIFECYCLE + r"""
WIFI_SLEEP_MODE=deep; save_state
reconcile 0 || exit 1
SSID=Home; reconcile 0
NOW=25; reconcile 0; cat "$PHASE_FILE"
reconcile 0
TRANSPORT=cellular; reconcile 0
ENABLED=0; save_state; reconcile 0; cat "$PHASE_FILE"
""")
        self.assertEqual(result.splitlines(), [
            "validate", "start", "install active", "detach", "stop", "suspended",
            "validate", "start", "install active", "detach", "stop", "stopped"
        ])

    def test_profile_safety_and_secret_sync(self):
        result = self.shell(r"""
BIN=/usr/bin/true
BUSYBOX=/usr/bin/true
PROXY_MODE=global
printf 'localfixture' > "$SECRET_FILE"
cfg="$FIXTURE/active.yaml"
printf 'mode: rule\nsecret: placeholder\ndns:\n  enhanced-mode: redir-host\n' > "$cfg"
validate_profile "$cfg" "$FIXTURE" || exit 1
grep -q "^mode: global" "$cfg" && grep -q "^secret: 'localfixture'" "$cfg" || exit 1
printf 'mode: rule\nsecret: placeholder\ndns:\n  enhanced-mode: fake-ip\n' > "$cfg"
if validate_profile "$cfg" "$FIXTURE"; then exit 1; fi
echo OK
""")
        self.assertEqual(result, "OK")

    def test_active_pair_rolls_back_after_listener_failure(self):
        result = self.shell(r"""
ACTIVE_PROFILE=live; ENABLED=1; save_state
mkdir "$PROFILES_DIR/live" "$PROFILES_DIR/stage_x"
for k in runtime raw; do
  echo "old-$k" > "$PROFILES_DIR/live/$k.yaml"
  echo "new-$k" > "$PROFILES_DIR/stage_x/$k.yaml"
done
validate_profile() { :; }
reconcile() {
  cat "$PROFILES_DIR/live/raw.yaml" "$PROFILES_DIR/live/runtime.yaml"
  grep -q old "$PROFILES_DIR/live/runtime.yaml"
}
""", "commit-profile", "live", "stage_x", code=1, cli=True)
        self.assertEqual(result.splitlines(), ["new-raw", "new-runtime", "old-raw", "old-runtime"])

    def test_state_migration(self):
        result = self.shell(r"""
echo APP_MODE=blacklist > "$STATE_CONF"
load_state
echo "$APP_MODE/$WIFI_SLEEP_MODE/$DNS_MODE/$FAILURE_POLICY"
""")
        self.assertEqual(result, "blacklist/deep/auto/direct")

    def test_editor_race_rejected_under_lock(self):
        output = self.shell(r"""
mkdir "$PROFILES_DIR/live" "$PROFILES_DIR/stage_x"
printf 'old' > "$PROFILES_DIR/stage_x/expected.yaml"
printf 'changed' > "$PROFILES_DIR/live/raw.yaml"
echo replacement > "$PROFILES_DIR/stage_x/raw.yaml"
echo replacement > "$PROFILES_DIR/stage_x/runtime.yaml"
validate_profile() { echo unexpected; }
trap 'cat "$PROFILES_DIR/live/raw.yaml"' EXIT
""", "commit-profile", "live", "stage_x", code=1, cli=True)
        self.assertEqual(output, "changed")

    def test_daemon_fifo_wake(self):
        self.assertEqual(self.shell(r"""
mkfifo "$RUNDIR/net.events"
exec 7<>"$RUNDIR/net.events"
wake_daemon
read -r event <&7
printf '%s' "$event"
"""), "reevaluate")

    def test_rule_integrity_detects_empty_chains_and_duplicates(self):
        self.shell(r"""
fake_table() {
  echo '-A OUTPUT -j TPMETA_OUT'
  echo '-A PREROUTING -i lo -j TPMETA_PRE'
  echo '-A TPMETA_PRE -p tcp -j TPROXY --on-port 7893'
  echo '-A TPMETA_PRE -p udp -j TPROXY --on-port 7893'
  if [ "$empty" != 1 ]; then echo '-A TPMETA_OUT -j RETURN'; fi
  if [ "$duplicate" = 1 ]; then echo '-A OUTPUT -j TPMETA_OUT'; fi
}
table_snapshot fake_table mangle TPMETA_OUT || exit 1
empty=1
if table_snapshot fake_table mangle TPMETA_OUT; then exit 1; fi
empty=0; duplicate=1
if table_snapshot fake_table mangle TPMETA_OUT; then exit 1; fi
""")

    def test_activation_failure_does_not_leave_stale_hooks(self):
        result = self.shell(LIFECYCLE + r"""
FAIL_RULES=1
if reconcile 0; then exit 1; fi
cat "$PHASE_FILE"
test ! -e "$ACTIVE_HASHFILE"
""")
        self.assertTrue(result.endswith("install active\ndetach\ndegraded"), result)

    def test_profile_hot_reload_with_verified_live_core(self):
        output = self.shell(r"""
ACTIVE_PROFILE=live; ENABLED=1; save_state
echo live > "$RUNDIR/core.profile"
mkdir "$PROFILES_DIR/live" "$PROFILES_DIR/stage_x"
for k in runtime raw; do
  echo "old-$k" > "$PROFILES_DIR/live/$k.yaml"
  echo "new-$k" > "$PROFILES_DIR/stage_x/$k.yaml"
done
validate_profile() { :; }
rules_intact() { :; }
ports_ready() { :; }
is_mihomo_running() { :; }
core_request() { echo "$1 $2"; }
reconcile() { echo unexpected; return 1; }
""", "commit-profile", "live", "stage_x", cli=True)
        self.assertEqual(output.splitlines(), ["PUT /configs", "OK"])

    def test_foreign_fwmark_writer(self):
        self.shell(r"""
echo '-A netd -j MARK --set-xmark 0x100000/0x100000' | mark_available || exit 1
echo '-A TPMETA_OUT -j MARK --set-xmark 0x200000/0x200000' | mark_available || exit 1
if echo '-A foreign -j CONNMARK --or-mark 0x300000' | mark_available; then exit 1; fi
""")

    def test_system_resolver_and_portal_bypass(self):
        rules = self.shell("PORTAL_UIDS=10492; emit_dns; emit_filter 6 TPMETA_OUT6 fallback")
        self.assertEqual(rules.count("--uid-owner 10492 -j RETURN"), 2)
        self.assertEqual(rules.count("--uid-owner 0-1999 -j RETURN"), 2)
        self.assertNotIn("--uid-owner 0 -j REJECT", rules)

    def test_empty_whitelist_is_core_only(self):
        status = json.loads(self.shell(r"""
ENABLED=1; APP_MODE=whitelist; save_state
echo active > "$PHASE_FILE"
echo 'whitelist|||10333|10222|10111' > "$ACTIVE_HASHFILE"
is_mihomo_running() { mpid=42; }
ports_ready() { :; }
rules_intact() { :; }
""", "status", cli=True))
        self.assertTrue(status["listenersReady"])
        self.assertFalse(status["takeoverActive"])

    def test_crash_detaches_before_network_probe(self):
        events = self.shell(LIFECYCLE + r"""
reconcile 0 || exit 1
LIVE=0
probe_network() { echo probe; }
reconcile 0 || exit 1
""")
        self.assertTrue(events.endswith("detach\nprobe\nvalidate\nstart\ninstall active"), events)

    def test_missing_user_manager_does_not_drop_profile_rules(self):
        self.shell(r"""
echo "com.tencent.mm@10" > "$NATIVE_CONF"
cmd() { echo 'package:com.tencent.mm uid:10345'; }
if load_policy; then exit 1; fi
""")


if __name__ == "__main__":
    unittest.main()
