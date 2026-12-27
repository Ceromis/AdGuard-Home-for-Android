#!/system/bin/sh
# Disposable directory with aghctl and AdGuardHome.yaml. No real firewall or network.
set -e
sed -n '/^dns_redirect_complete() {/,/^system_dns_probe() {/p' aghctl | sed '$d' > checks
sed -n '/^migrate_config() {/,/^}/p' aghctl >>checks
. ./checks
MODDIR=$PWD/mock
mkdir -p "$MODDIR/system/bin"
printf '%s\n' '#!/system/bin/sh' 'exit "$DIRECT"' > "$MODDIR/system/bin/aghuid"
chmod 700 "$MODDIR/system/bin/aghuid"
log() { echo "$*"; }
local_dns_ready() { return 0; }
table_available() { return 0; }
dns_probe_host() { return "$SYSTEM"; }
IPTABLES=mock_nat
mock_nat() {
  case " $* " in
    *" -nL AGH_DNS "*) return 0 ;;
    *" -C AGH_DNS -p tcp "*) return "$missing" ;;
    *" -C "*) return 0 ;;
    *" -A AGH_DNS -p tcp "*) missing=0; writes=$((writes+1)) ;;
    *) echo "unexpected: $*" >&2; exit 3 ;;
  esac
}
missing=1 writes=0
ensure_dns_redirect
ensure_dns_redirect
[ "$writes" = 1 ]
missing=4
if ensure_dns_redirect; then exit 7; fi
[ "$writes" = 1 ]
missing=0
SYSTEM=0
takeover_path_healthy
[ "$DNS_CHECK" = verified ]
SYSTEM=1
export DIRECT=1
takeover_path_healthy
[ "$DNS_CHECK" = unconfirmed ]
DIRECT=0
if takeover_path_healthy; then exit 4; fi
CONFIG=$PWD/config.yaml
refresh_defaults_20261218() { return 1; }
sed 's|https://raw.githubusercontent.com/8680/|https://ghfast.top/raw.githubusercontent.com/8680/|g' AdGuardHome.yaml > "$CONFIG"
echo '# https://ghfast.top/raw.githubusercontent.com/8680/GOODBYEADS/master/data/rules/dns.txt' >> "$CONFIG"
migrate_config || exit 5
[ "$(grep -c ghfast.top "$CONFIG")" = 1 ]
[ "$(grep -c 'url: https://raw.githubusercontent.com/8680/' "$CONFIG")" = 2 ]
if migrate_config; then exit 6; fi
# Only active network IDs go to the cache helper. Simulate a connected
# VPN, a duplicate snapshot entry, a disconnected VPN and a partial failure.
sed -n '/^flush_dns_caches() {/,/^}/p' aghctl |
  sed 's|/system/bin/app_process64|fake_flush|g;s|/system/bin/app_process|fake_flush|g' > flush-check
. ./flush-check
DATA_DIR=$PWD/mock
APP_RELAY=$DATA_DIR/no-relay
mkdir -p "$DATA_DIR/work"
active_network_id() { echo 207; }
connectivity_snapshot() {
    printf '%s\n' 'NetworkAgentInfo{network{209} ni{VPN[] CONNECTED' \
      'NetworkAgentInfo{network{209} ni{VPN[] CONNECTED' \
      'NetworkAgentInfo{network{208} ni{VPN[] DISCONNECTED' > "$1"
}
fake_flush() {
    [ "$4" = --flush ] || exit 8
    echo "$3" >> flushed
    [ "$3" != "$fail" ] && echo 'dnssetter: flushed'
}
ndc() { echo '500 0 Command not recognized'; }
am() { :; }
fail=0
: > flushed
flush_dns_caches || exit 9
[ "$(sort -n flushed | tr '\n' ' ')" = '207 209 ' ] || exit 10
fail=209
if flush_dns_caches; then exit 11; fi
echo PASS
