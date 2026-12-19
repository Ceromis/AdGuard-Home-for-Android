#!/bin/sh
# Run from the project root. No network, Android services or root needed.
set -eu
DATA_DIR=$(mktemp -d)
trap 'rm -rf "$DATA_DIR"' EXIT
mkdir "$DATA_DIR/work"
. ./module/system/bin/aghapps
IPTABLES=fake_table
fake_table() { case "$*" in *"-S AGH_DNS"*) cat "$DATA_DIR/rules";; esac; }
dns_redirect_complete() { return 0; }
is_running() { return 0; }
boot_seconds() { echo "$mock_time"; }
mock_time=399
echo direct > "$APP_RELAY.mode"
echo 100 > "$APP_RELAY.failed"
if app_retry_due; then exit 1; fi
mock_time=400
app_retry_due
echo socket > "$APP_RELAY.mode"
if app_retry_due; then exit 1; fi
agh_pid_matches() { return 0; }
echo 123 > "$APP_RELAY.allow.pid"
echo 124 > "$APP_RELAY.filter.pid"
echo 49300 > "$APP_RELAY.allow.port"
echo 192.0.2.1 > "$APP_RELAY.server"
app_relay_alive
fake_table() { case "$*" in *35436*) return 1;; *"-S AGH_DNS"*) cat "$DATA_DIR/rules";; esac; }
if app_relay_alive; then exit 1; fi
echo 'PASS retry cooldown and missing filter relay guard'
app_relay_ready() { return 0; }
app_relay_start() { :; }
app_relay_hits() { :; }
echo socket > "$APP_RELAY.mode"
app_validate() { return 0; }
dns_redirect_installed() { return 0; }
active_network_servers() { echo 192.0.2.1; }
is_usable_dns() { return 0; }
state_active() { echo 1; }
log() { :; }
echo '10462:com.example.test' > "$APP_LIST"
echo '100| 192.0.2.1|10462 ' > "$APP_MARK"
rule='-A AGH_DNS ! -d 127.0.0.0/8 -m owner --uid-owner 10462 -c 5 300 -j RETURN'
redirect='-A AGH_DNS -p udp -m udp --dport 53 -c 2 100 -j REDIRECT --to-ports 5353'
app_chains() {
  [ "$1" = "10462 " ] || return 1
  echo rebuilt >> "$DATA_DIR/events"
  printf '%s\n' "$rule" "$redirect" > "$DATA_DIR/rules"
}
printf '%s\n' "$redirect" "$rule" > "$DATA_DIR/rules"
[ "$(app_status | head -1)" = stale ]
app_route /dev/null 100
[ "$(app_status | head -1)" = active ]
[ "$(app_hits)" = "hits 10462 5" ]
app_route /dev/null 100
[ "$(wc -l < "$DATA_DIR/events")" -eq 1 ]
echo "$redirect" > "$DATA_DIR/rules"
[ "$(app_status | head -1)" = stale ]
app_route /dev/null 100
[ "$(wc -l < "$DATA_DIR/events")" -eq 2 ]
echo 'PASS missing, misplaced, repaired, stable, counter'
