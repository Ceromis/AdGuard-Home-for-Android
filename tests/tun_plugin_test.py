"""Check the two artifacts and simulate the shell install in a disposable directory."""
import hashlib, os, shutil, subprocess, tempfile, zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
dist = root / "dist"
plugin = dist / "AGH-Mihomo-1.0.0-arm64.zip"
main = dist / "AdGuardHome-Android-v1.2.10-beta6.zip"
digest = hashlib.sha256(plugin.read_bytes()).hexdigest()
with zipfile.ZipFile(main) as m, zipfile.ZipFile(plugin) as z:
    assert m.testzip() is None and z.testzip() is None
    assert m.read("tun.sha256").decode().strip() == digest
    assert not any(n.startswith("proxy/") or n.endswith(("/aghrun", "/mihomo", "/aghbox")) for n in m.namelist())
    assert not {"module.prop", "customize.sh", "service.sh"}.intersection(z.namelist())
    assert {"bin/aghbox", "bin/mihomo", "bin/aghrun", "proxy/config.yaml", "plugin.json"} <= set(z.namelist())
    assert not any(n.startswith("/") or ".." in n.split("/") for n in z.namelist())
    assert m.read("system/bin/aghplugins") == (root/"module/system/bin/aghplugins").read_bytes()
    assert "plugin-install" in m.read("system/bin/aghctl").decode()
    assert b"plugin-install" in m.read("system/bin/aghbridge")
    print("Verified main and plugin", main.stat().st_size, plugin.stat().st_size, digest)
    sh = os.getenv("TEST_SH") or shutil.which("sh")
    if not sh:
        raise SystemExit("Set TEST_SH to a POSIX shell")
    with tempfile.TemporaryDirectory(dir=dist) as folder:
        work = Path(folder)
        (work/"tun.sha256").write_text(digest)
        shutil.copyfile(plugin,work/"good.zip")
        body = m.read("system/bin/aghplugins").decode().replace("/data/user/0/com.adguardhome.android.standard/files/agh-tun.zip","input.zip")
        # No Android or ARM execution on the desktop. Stub only tool availability and the version probe.
        body = body.replace('"$stage/content/bin/mihomo" -v','true').replace('"$BOX_CTL" detach','sh ./test-aghbox detach')
        # ARM profile validation is exercised separately on device.
        body = body.replace('sh "$MODDIR/system/bin/aghtun" "$stage/content" "$DATA_DIR"', 'true')
        body = body.replace('"$BOX_CTL" stop', 'sh ./mock-stop')
        (work/"mock-stop").write_bytes(b'test ! -f data/fail || exit 1\nrm -f data/proxy/run/desired\n')
        (work/"install").write_bytes(body.encode())
        (work/"state").write_bytes(m.read("system/bin/aghstate"))
        if os.name == "nt":
            # Windows Git shell has no POSIX executable bits.
            for file in ("state","install"):
                f=work/file
                f.write_bytes(f.read_bytes().replace(b"[ -x ", b"[ -f "))
        for script in ("system/bin/aghctl","system/bin/aghtun","system/bin/aghguard","system/bin/aghplugins","service.sh","customize.sh","uninstall.sh"):
            subprocess.run([sh,"-n"],input=m.read(script),check=True)
        subprocess.run([sh,"-n"],input=z.read("bin/aghbox"),check=True)
        script = """
export PATH=/usr/bin:$PATH
command -v chmod >/dev/null || chmod() { :; }
export AGH_DATA_DIR=./data
MODDIR=.
. ./state
. ./install
sha256sum() { python -c 'import sys,hashlib;print(hashlib.sha256(open(sys.argv[1],"rb").read()).hexdigest())' "$1"; }
dd() { cp input.zip "${2#of=}"; }
unzip() { python -m zipfile -e "$2" "$4"; }
[ "$(plugin_status)" = missing ] || exit 1
echo invalid > input.zip
plugin_action plugin-install && exit 2
[ "$(plugin_status)" = missing ] || exit 3
cp good.zip input.zip
plugin_action plugin-install || exit 4
[ "$(plugin_status)" = ready ] || exit 5
mkdir -p data/proxy/run
echo remove > data/proxy/config.yaml
mkdir -p data/logs data/proxy-compat data/plugins/other data/work
touch data/proxy/subscriptions.tsv data/logs/proxy.log data/logs/mihomo.log
touch data/proxy-compat/subscription.url data/logs/proxy-compat.log data/plugins/other/keep data/work/dns-apps.list
touch data/proxy/run/desired data/fail
plugin_action plugin-remove && exit 6
rm data/fail
[ -f data/proxy/run/desired ] && [ -f data/proxy/subscriptions.tsv ] || exit 14
plugin_action plugin-remove || exit 7
[ "$(plugin_status)" = missing ] || exit 8
[ ! -e data/proxy ] && [ ! -e data/plugins/tun ] || exit 9
mkdir data/proxy
touch data/proxy/box.config
[ "$(plugin_status)" = residual ] || exit 10
plugin_action plugin-remove || exit 11
[ ! -e data/proxy ] && [ "$(plugin_status)" = missing ] || exit 12
for file in data/proxy-compat/subscription.url data/logs/proxy-compat.log data/plugins/other/keep data/work/dns-apps.list; do
    [ -f "$file" ] || exit 13
done
echo 'hot install/remove simulation passed'
"""
        script = script.replace('mkdir -p data/proxy/run', """
python -c 'from pathlib import Path; p=Path("data/plugins/tun/bin/aghbox"); Path("test-aghbox").write_bytes(p.read_bytes().replace(b"$MODDIR/system/bin/aghstate",b"./state").replace(b"[ -x ",b"[ -f "))'
mkdir -p data/proxy/run""")
        subprocess.run([sh],cwd=work,input=script.encode(),check=True)
