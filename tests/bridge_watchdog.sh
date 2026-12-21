#!/system/bin/sh
# Disposable Android emulator only. Run in a new directory containing
# service.sh and an emulator-ABI aghbridge, with TCP 3001 unused.
set -eu
[ "$(getprop ro.kernel.qemu)" = 1 ] || exit 2
BRIDGE=$PWD/aghbridge
DATA_DIR=$PWD
mkdir -p logs
export AGH_CTL=$PWD/ctl
printf '%s\n' 'echo stopped' > "$AGH_CTL"
state_get() { cat "$1" 2>/dev/null || echo 0; }
state_set() { echo "$2" > "$1"; }
portable_date() { date "$@"; }
portable_sleep() { sleep "$@"; }
module_present() { return 0; }
handoff_active() { return 1; }
sed -n '/^bridge_ticks=0$/,/^# ====/p' service.sh > watchdog.sh
. ./watchdog.sh
start_bridge
first=$(cat bridge_pid)
[ "$("$BRIDGE" --probe)" = "$first" ]
trap 'stop_bridge' EXIT
state_set bridge_pid "$$"
start_bridge
[ "$(cat bridge_pid)" = "$first" ]
echo "PASS recovered stale PID"
kill "$first"
wait "$first" || :
start_bridge
second=$(cat bridge_pid)
[ "$second" != "$first" ]
echo "PASS replaced exited listener"
kill -STOP "$second"
bridge_ticks=0
start_bridge
third=$(cat bridge_pid)
[ "$third" != "$second" ]
[ "$("$BRIDGE" --probe)" = "$third" ]
echo "PASS replaced frozen listener"
"$BRIDGE" 2>conflict.log && exit 3
grep -q 'bind failed' conflict.log
[ "$("$BRIDGE" --probe)" = "$third" ]
echo "PASS bind conflict logged"
state_set bridge_pid "$$"
stop_bridge
[ "$("$BRIDGE" --probe)" = "$third" ]
state_set bridge_pid "$third"
stop_bridge
wait "$third" || :
trap - EXIT
echo "PASS safe stop"
