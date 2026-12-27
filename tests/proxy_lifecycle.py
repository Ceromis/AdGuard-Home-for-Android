"""Run proxy control paths with isolated firewall, IP, DNS and core doubles."""
from pathlib import Path
import os
import subprocess
import tempfile
import zipfile

root = Path(__file__).resolve().parents[1]
sh = os.environ.get("TEST_SH", "sh")
script = r"""
IPTABLES=v4 IP6TABLES=v6 SYS_IP=fake_ip FAKE_IP_V4=198.18.0.0/16
DESIRED_FILE=desired METHOD_FILE=method SYNERGY_FILE=syn SYNERGY_BACKUP=bak LOG_FILE=log
load_box_config() { tun_device=custom0; proxy_method=TUN; enable_ap_proxy=false; }
fake_ip() { return 1; }
v4() { firewall "$@"; }
v6() { firewall "$@"; }
firewall() {
  echo "$*" >> calls
  if [ "$5" = -S ]; then
    [ "$mode" != fallback ] || return 1
    echo '-P OUTPUT ACCEPT'
    if [ "$mode" = dirty ] && [ "$4" = nat ]; then
      echo '-N AGH_PROXY_LOC'
      echo '-N AGH_PROXY_LOCAL4'
      echo '-N AGH_PROXY_DNS_LOC'
      echo '-N UNRELATED'
    fi
    return 0
  fi
  case " $* " in
    *" -D "*) return 1 ;;
  esac
  return 0
}
ensure_proxy_dir() { :; }
start_mihomo() { :; }
stop_mihomo() { :; }
optimize_kernel() { :; }
log() { :; }
is_agh_running() { return 0; }
helper_call() { echo "$1" >> helper; }
synergy_call() { helper_call "$@"; }
sample_usage() { :; }
am() { :; }
mode=empty
: > calls
cmd_start >/dev/null || exit 1
echo start $(wc -l < calls)
: > calls
touch bak
unset tun_device
cmd_stop >/dev/null || exit 2
echo stop $(wc -l < calls)
grep -q agh-synergy-enable helper && grep -q agh-synergy-disable helper || exit 3
[ "$legacy" = yes ] && exit 0
grep -q 'FORWARD -o custom0' calls || exit 4
! grep -q ' -F ' calls || exit 5
mode=dirty
: > calls
destroy_proxy_rules
grep -q ' -X AGH_PROXY_LOCAL4$' calls && grep -q ' -X AGH_PROXY_DNS_LOC$' calls || exit 6
! grep -Eq 'UNRELATED| -X AGH_PROXY_EXT' calls || exit 7
mode=fallback
: > calls
destroy_proxy_rules
grep -q ' -X AGH_PROXY_EXT' calls || exit 8
# Only transfer DNS to a ready core. AGH management failure must not bypass it.
: > calls
: > helper
wait_mihomo_dns() { return 1; }
apply_dns_mode && exit 9
! grep -q 'agh-synergy-enable' helper || exit 10
! grep -q ' -I OUTPUT' calls || exit 11
wait_mihomo_dns() { :; }
synergy_call() { return 1; }
apply_dns_mode || exit 12
[ "$(cat syn)" = pending ] && ! grep -q ' -I OUTPUT' calls || exit 13
is_agh_running() { return 1; }
dns_port=1053
apply_dns_mode || exit 14
[ "$(cat syn)" = standalone ] || exit 15
for proto in tcp udp; do
  grep -q " -A AGH_PROXY_DNS_LOC -p $proto --dport 53 -j REDIRECT --to-ports 1053" calls || exit 16
done
"""

def test_proxy_migration():
    body=(root/"module/system/bin/aghbox").read_text(encoding="utf8")
    routine=body[body.index("migrate_proxy_dns()"):body.index("prepare_selection()")]
    stock=(root/"module/proxy/config.yaml").read_text(encoding="utf8")
    old=(stock.replace("https://101.226.4.6:", "https://1.12.12.12:")
              .replace("https://218.30.118.6:", "https://120.53.53.53:")
              .replace("    - 223.5.5.5\n", "    - 1.12.12.12\n"))
    assert old!=stock
    custom=old.replace("https://120.53.53.53:", "https://192.0.2.1:", 1)
    assert old!=custom
    with tempfile.TemporaryDirectory() as folder:
        template=Path(folder)/"config.yaml"
        profile=Path(folder)/"live.yaml"
        template.write_bytes(stock.encode())
        for before, check, expected in [(old,0,stock), (old,1,old), (custom,0,custom), (stock,0,stock)]:
            profile.write_bytes((before+"# personal settings\n").encode())
            setup=f"""TEMPLATE_DIR=. CONFIG_YAML=live.yaml RUN_DIR=.
log() {{ :; }}
chmod() {{ :; }}
agh_validate_profile() {{ return {check}; }}
"""
            subprocess.run([sh], cwd=folder, check=True,
                           input=(setup+routine+"\nmigrate_proxy_dns\n").encode())
            assert profile.read_text(encoding="utf8")==expected+"# personal settings\n"


test_proxy_migration()


def run(body, legacy):
    block = body[body.index("table_available()"):body.index("cmd_reload()")]
    block = block.replace("/proc/sys/", "./no-sysctl/")
    with tempfile.TemporaryDirectory() as folder:
        out = subprocess.check_output([sh], cwd=folder, input=(
            "legacy=" + legacy + "\n" + block + script).encode()).decode()
    print(legacy, out.strip())
    return [int(row.split()[1]) for row in out.splitlines()]

current = run((root / "module/system/bin/aghbox").read_text(encoding="utf8"), "no")
assert max(current) <= 18
old = root / "dist/AGH-Mihomo-1.0.2-arm64.zip"
if old.exists():
    with zipfile.ZipFile(old) as z:
        previous = run(z.read("bin/aghbox").decode(), "yes")
    assert all(new * 3 < before for new, before in zip(current, previous))
