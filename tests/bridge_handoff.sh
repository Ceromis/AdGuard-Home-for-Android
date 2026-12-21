#!/system/bin/sh
# Run in a fresh adb shell scratch directory with customize.sh, service.sh and
# an emulator-ABI aghbridge. No privileged API, network rules or package install.
set -e
[ "$(getprop ro.kernel.qemu)" = 1 ] || exit 2
case "$PWD" in /data/local/tmp/agh-handoff.*) ;; *) exit 3 ;; esac
chmod 755 aghbridge
./aghbridge --port-free || exit 4
export DATA_DIR=$PWD/data MODPATH=$PWD/incoming
mkdir -p data/work data/logs incoming/system/bin incoming/system/etc
cp aghbridge incoming/system/bin/
touch incoming/module.prop incoming/AdGuardHome.yaml
for f in aghctl AdGuardHome aghproxy aghappclean; do
  printf '#!/system/bin/sh\nexit 0\n' > "incoming/system/bin/$f"
done
cat > incoming/system/bin/aghstate <<'EOF'
state_init() { :; }
state_get() { cat "$DATA_DIR/work/$1" 2>/dev/null || echo 0; }
state_set() { echo "$2" > "$DATA_DIR/work/$1"; }
EOF
. ./incoming/system/bin/aghstate
sed -e "s|/data/adb/agh|$DATA_DIR|g" -e "s|/data/adb/modules/adguardhome|$PWD/formal|g" \
  -e '/^# 等待系统启动完成/,$d' service.sh > incoming/service.sh
echo 'while :; do guard_supervisor; start_bridge; sleep 1; done' >> incoming/service.sh
sed -n '/^sleep_short() {/,$p' customize.sh | sed -e "s|/data/adb/modules/adguardhome|$PWD/formal|g" \
    -e 's|/system/bin/pm install -r|test_pm|' > handoff.sh
ui_print() { echo "$@"; }
abort() { echo "$@" >&2; exit 11; }
test_pm() {
  "$launcher" --port-free || exit 12
  echo released >> "$DATA_DIR/work/order"
  if [ -f "$DATA_DIR/fail" ]; then echo Failure; else echo Success; fi
}
install_test() {
  echo apk > incoming/system/etc/agh-dns-helper.apk
  . ./handoff.sh
}
# The first install must remove an orphaned listener even with no state PID.
mkdir -p formal/system/bin
cp aghbridge formal/system/bin/aghbridge
formal/system/bin/aghbridge 2>orphan.log &
orphan=$!
sleep 0.3
kill -STOP "$orphan"
install_test
[ ! -e "/proc/$orphan/exe" ] || exit 21
echo "PASS orphan listener removed"
first=$(./aghbridge --probe)
[ "/proc/$first/exe" -ef "$live_dir/system/bin/aghbridge" ]
echo "PASS first start: $first"
state_set bridge_pid "$$"
kill -STOP "$first"
install_test
second=$(./aghbridge --probe)
[ "$first" != "$second" ] && [ ! -e "/proc/$first/exe" ] || exit 13
[ "$(wc -l < data/work/order)" -eq 2 ] || exit 14
echo "PASS frozen old bridge and stale PID: $first -> $second"
touch "$DATA_DIR/fail"
install_test
third=$(./aghbridge --probe)
[ "$third" != "$second" ] || exit 15
echo "PASS restored old supervisor after package failure: $third"
rm "$DATA_DIR/fail"
install_test
fourth=$(./aghbridge --probe)
[ "$fourth" != "$third" ] && [ "$(wc -l < data/work/order)" -eq 4 ] || exit 16
echo "PASS repeat update: $fourth"
retire_old_runtime
./aghbridge --port-free

# A foreign listener must not be killed even when it speaks the bridge protocol.
./aghbridge 2>foreign.log &
foreign=$!
sleep 0.3
state_set bridge_pid "$foreign"
if retire_old_runtime; then exit 22; fi
[ "$(./aghbridge --probe)" = "$foreign" ] || exit 23
kill "$foreign"
wait "$foreign" || :
echo "PASS unrelated port owner left alone"
