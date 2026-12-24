"""Check the two artifacts and simulate the shell install in a disposable directory."""
import hashlib, json, os, shutil, subprocess, tempfile, zipfile
from pathlib import Path

root = Path(__file__).resolve().parents[1]
dist = root / "dist"
manifest = json.loads((root / "plugin/manifest.json").read_text())
plugin = dist / manifest["file"]
mod_version = next(
    line.split("=", 1)[1].strip()
    for line in (root / "module/module.prop").read_text(encoding="utf-8").splitlines()
    if line.startswith("version=")
)
main = dist / f"AdGuardHome-Android-v{mod_version}.zip"
digest = hashlib.sha256(plugin.read_bytes()).hexdigest()
with zipfile.ZipFile(main) as m, zipfile.ZipFile(plugin) as z:
    for package in (m, z):
        for name in package.namelist():
            with package.open(name) as src:
                if src.read(2) == b"#!" or name == "module.prop":
                    assert b"\r" not in package.read(name), name
    assert m.testzip() is None and z.testzip() is None
    assert "tun.sha256" not in m.namelist()
    assert digest == manifest["sha256"] and plugin.stat().st_size == manifest["size"]
    assert not any(n.startswith("proxy/") or n.endswith(("/aghrun", "/mihomo", "/aghbox")) for n in m.namelist())
    assert not {"module.prop", "customize.sh", "service.sh"}.intersection(z.namelist())
    assert {"bin/aghbox", "bin/mihomo", "bin/aghrun", "bin/aghlog", "proxy/config.yaml", "plugin.json"} <= set(z.namelist())
    assert not any(n.startswith("/") or ".." in n.split("/") for n in z.namelist())
    assert m.read("system/bin/aghplugins") == (root/"module/system/bin/aghplugins").read_bytes()
    assert "system/etc/agh-tun-verify.jar" in m.namelist()
    assert "plugin-install" in m.read("system/bin/aghctl").decode()
    assert "module-version" in m.read("system/bin/aghctl").decode()
    assert b"plugin-install" in m.read("system/bin/aghbridge")
    assert b"module-version" in m.read("system/bin/aghbridge")
    print("Verified main and plugin", main.stat().st_size, plugin.stat().st_size, digest)
    sh = os.getenv("TEST_SH") or shutil.which("sh")
    if not sh:
        raise SystemExit("Set TEST_SH to a POSIX shell")
    with tempfile.TemporaryDirectory(dir=dist) as folder:
        work = Path(folder)
        (work/"module.prop").write_bytes(m.read("module.prop"))
        (work/"input.json").write_bytes((root/"plugin/manifest.json").read_bytes())
        (work/"expected").write_text(digest)
        (work/"ver").write_text(manifest["version"])
        shutil.copyfile(plugin,work/"good.zip")
        body = m.read("system/bin/aghplugins").decode().replace("/data/user/0/com.adguardhome.android.standard/files/agh-tun.zip","input.zip")
        # No Android or ARM execution on the desktop. Stub only tool availability and the version probe.
        body = body.replace('"$stage/content/bin/mihomo" -v','true').replace('"$BOX_CTL" detach','sh ./test-aghbox detach')
        # ARM profile validation is exercised separately on device.
        body = body.replace('sh "$MODDIR/system/bin/aghtun" "$stage/content" "$DATA_DIR"', 'true')
        body = body.replace('"$BOX_CTL" stop', 'sh ./mock-stop')
        (work/"mock-stop").write_bytes(b'test ! -f data/fail || exit 1\nrm -f data/proxy/run/desired\n')
        # Substitute only the Android app_process verifier in this desktop test.
        body = body.replace('if ! verify_plugin_manifest "$@"; then', 'if ! mock_verify "$@" > "$stage/version" 2> "$stage/verify.err"; then')
        body = body.replace('status=$("$BOX_CTL" status)', 'status=running=0')
        (work/"install").write_bytes(body.encode())
        (work/"guard").write_bytes(m.read("system/bin/aghguard"))
        (work/"state").write_bytes(m.read("system/bin/aghstate"))
        if os.name == "nt":
            # Windows Git shell has no POSIX executable bits.
            for file in ("state","install"):
                f=work/file
                f.write_bytes(f.read_bytes().replace(b"[ -x ", b"[ -f "))
        for script in ("system/bin/aghctl","system/bin/aghtun","system/bin/aghguard","system/bin/aghplugins","system/bin/aghappclean","service.sh","customize.sh","post-fs-data.sh","action.sh","uninstall.sh"):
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
mock_verify() {
    [ "$(sha256sum "$2")" = "$(cat expected)" ] && [ "$4" != "$(cat ver)" ] || return 1
    cat ver
}
dd() { cp "${1#if=}" "${2#of=}"; }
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
plugin_action plugin-install && exit 15
echo '{"version":"1.0.2"}' > data/plugins/tun/plugin.json
plugin_action plugin-install || exit 16
[ -f data/proxy/subscriptions.tsv ] && [ -f data/proxy/config.yaml ] || exit 17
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
python -c 'from pathlib import Path; p=Path("data/plugins/tun/bin/aghbox"); Path("test-aghbox").write_bytes(p.read_bytes().replace(b"$MODDIR/system/bin/aghguard",b"./guard").replace(b"$MODDIR/system/bin/aghstate",b"./state").replace(b"[ -x ",b"[ -f "))'
mkdir -p data/proxy/run""")
        subprocess.run([sh],cwd=work,input=script.encode(),check=True)

# Exercise the actual guard against simulated controller and firewall results.
with tempfile.TemporaryDirectory(dir=dist) as folder:
    work = Path(folder)
    shutil.copyfile(root/"module/system/bin/aghguard", work/"guard")
    shutil.copyfile(root/"module/proxy/box.config", work/"box")
    subprocess.run([sh], cwd=work, check=True, input=r"""
. ./guard
RUN_DIR=. BOX_CONFIG=box CONFIG_YAML=config.yaml SYNERGY_FILE=syn LOG_FILE=log
AGHRUN_BIN=mock_api
echo old > config.yaml
echo active > syn
ensure_proxy_dir() { :; }
is_mihomo_running() { return 0; }
is_agh_running() { return 0; }
ensure_agh_dns_exempt_mihomo() { :; }
agh_validate_profile() { return 0; }
check_tproxy_support() { return 0; }
mock_api() { echo reload >> events; }
helper_call() {
  echo "proxy_method=$6" > box
  echo "$6" > config.yaml
}
enable_proxy_rules() { echo "$proxy_method" >> events; [ "$proxy_method" != MIXED ]; }
cmd_stop() { echo stopped >> events; }
load_box_config
[ "$proxy_method" = TPROXY ] && [ "$tproxy_port" = 1536 ] || exit 1
cmd_config_set TUN || exit 2
[ "$(cat config.yaml)" = TUN ] || exit 3
cmd_config_set MIXED && exit 4
[ "$(cat config.yaml)" = TUN ] && [ "$(cat box)" = proxy_method=TUN ] || exit 5
[ "$(cat events)" = "reload
TUN
reload
MIXED
reload
TUN" ] || exit 6
echo "inbound hot reload and rollback passed"
command -v chmod >/dev/null || chmod() { [ -f "$2" ]; }
mkdir -p proxies
PROXY_DIR=. AGHRUN_BIN=mock_fetch
ensure_proxy_dir() { :; }
helper_call() {
  [ "$1" = subs-fetch-profile ] && [ "$4" = 1 ] || return 1
  echo feed-test.yaml
}
mock_fetch() { echo refreshed > "$5/feed-test.yaml"; while [ -d "$5" ]; do :; done; }
portable_sleep() { python -c 'import time;time.sleep(0.05)'; }
agh_fetch_sub 1 || exit 7
[ "$(cat proxies/feed-test.yaml)" = refreshed ] || exit 8
mock_fetch() { return 1; }
agh_fetch_sub 1 && exit 9
[ "$(cat proxies/feed-test.yaml)" = refreshed ] || exit 10
echo "stopped subscription cache update and error preservation passed"
""".encode())
