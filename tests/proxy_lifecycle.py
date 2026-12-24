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
"""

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
