"""Compare the mangle updates for both protocol families without touching a firewall."""
from pathlib import Path
import os, subprocess, tempfile, zipfile

root = Path(__file__).resolve().parents[1]
sh = os.environ.get("TEST_SH", "sh")
body = (root/"module/system/bin/aghbox").read_text(encoding="utf8")
scenario = r"""
IPTABLES=mock IP6TABLES=mock SYS_IP=fake_ip MARK_ID=16777216/16777216
AP_IFACES="wlan+ ap+" INTRANET_V4="10.0.0.0/8 127.0.0.0/8" INTRANET_V6="::1/128 fc00::/7"
BOX_UID=0 BOX_GID=3005 tproxy_port=1536 enable_ap_proxy=true
fake_ip() { :; }
resolve_app_uids() { echo "10001 110002"; }
table_available() { [ "$2" = mangle ]; }
mock() {
  shift 4
  case "$1" in
    -F) : ;;
    -N) echo ":$2 - [0:0]" ;;
    *) echo "$*" ;;
  esac
}
mock_restore() {
  [ "$1 $2 $3" = "-w 2 --noflush" ] || exit 1
  if [ "$fallback" = yes ]; then cat >/dev/null; return 1; fi
  cat
}
for proxy_mode in whitelist blacklist; do
  for ipver in 4 6; do start_tproxy_family "$ipver" || exit 1; done
done
"""
def run(src, fallback):
    block = src[src.index("emit_mangle()" if "emit_mangle()" in src else "start_tproxy_family()"):src.index("start_redirect_v4()")]
    block = block.replace('"$tool-restore"', '"${tool}_restore"')
    block = block.replace('--noflush >/dev/null', '--noflush')
    with tempfile.TemporaryDirectory() as d:
        return subprocess.check_output([sh], cwd=d, input=(block+"\nfallback="+fallback+"\n"+scenario).encode()).decode().splitlines()

batch = run(body, "no")
assert batch.count("*mangle")==batch.count("COMMIT")==4
fallback = run(body, "yes")
assert [line for line in batch if line not in ("*mangle","COMMIT")] == fallback
assert any("110002" in rule for rule in fallback)
old = root/"dist/AGH-Mihomo-1.0.3-arm64.zip"
if old.exists():
    with zipfile.ZipFile(old) as z:
        assert run(z.read("bin/aghbox").decode(), "yes")==fallback
print("batch parity",len(fallback),"entries, IPv4/IPv6, allow/exclude, restore failure")
