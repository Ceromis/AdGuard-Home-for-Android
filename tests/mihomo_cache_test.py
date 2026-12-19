from pathlib import Path
import os,subprocess,re
adb=os.environ['ANDROID_HOME']+'/platform-tools/adb.exe'
def run(*args,**kw):
 return subprocess.run([adb,*args],check=True,**kw)
t=subprocess.check_output([adb,'shell','mktemp -d /data/local/tmp/aghcache.XXXXXX'],text=True).strip()
assert re.fullmatch('/data/local/tmp/aghcache[.][a-zA-Z0-9]{6}', t)
try:
 for src,name in [('dist/AGH-Mihomo-1.0.0-arm64.zip','input.zip'),('module/system/bin/aghtun','adapter'),('module/system/bin/aghguard','aghguard')]:
  run('push',src,t+'/'+name,stdout=subprocess.DEVNULL)
 script=r"""cd TESTDIR || exit 1
umask 077
unzip -oq input.zip -d plugin
chmod 700 plugin/bin/*
bin=$PWD/plugin/bin/mihomo
d=$PWD/live
mkdir -p "$d/proxies"
cat > "$d/config.yaml" <<EOF
mode: rule
external-controller-unix: $d/test.sock
profile:
  store-selected: true
  store-fake-ip: true
dns:
  enable: true
  listen: 127.0.0.1:39493
  enhanced-mode: fake-ip
  nameserver:
    - 127.0.0.1:39494
proxy-providers:
  local:
    type: file
    path: ./proxies/local.yaml
proxy-groups:
  - name: 手动节点
    type: select
    use: [local]
rules:
  - MATCH,手动节点
EOF
echo 'proxies: [{name: test, type: direct}]' > "$d/proxies/local.yaml"
"$bin" -d "$d" >live.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null; wait "$pid" 2>/dev/null' EXIT
sleep 1
kill -0 "$pid" || { tail -5 live.log; exit 2; }
ls -l "$d/cache.db"
time "$bin" -t -d "$d" >check.log 2>&1
echo "check exit=$?"
grep -Ei "cache|timeout|fatal" check.log | tail -4
grep -q 'cache file: timeout' check.log || exit 20
mkdir "$d/scratch"
ln -s "$d/proxies" "$d/scratch/proxies"
time "$bin" -t -d "$d/scratch" -f "$d/config.yaml" >scratch.log 2>&1
echo "isolated check exit=$?"
tail -4 scratch.log
sh "$PWD/adapter" "$PWD/plugin" "$PWD/empty" || { echo adapter-failed; tail -5 plugin/proxy/manual-check.log; exit 19; }
grep -nE 'agh_validate_profile|aghguard|restart\) cmd_stop|stop_mihomo .*return' plugin/bin/aghbox
grep -q '^\. .*aghguard' plugin/bin/aghbox || exit 21
. ./aghguard
MIHOMO_BIN=$bin
PROXY_DIR=$d
PID_FILE=$d/pid
UNIX_SOCK=$d/test.sock
echo $$ > "$PID_FILE"
echo "matching PID $pid recovered $(mihomo_pid)"
pidof mihomo
agh_owns_core "$pid" || { echo ownership-failed; exit 23; }
[ "$(mihomo_pid)" = "$pid" ] || exit 24
agh_owns_core $$ && exit 25
echo "$pid" > "$PID_FILE"
time agh_validate_profile "$bin" "$d" >final.log 2>&1 || { tail -3 final.log; exit 26; }
grep -i 'cache file' final.log && exit 27
echo "bad: [" > "$d/invalid.yaml"
agh_validate_profile "$bin" "$d" -f "$d/invalid.yaml" >/dev/null 2>&1 && exit 28
ls -d "$d"/.validate.* 2>/dev/null && exit 29
portable_sleep(){ sleep "$1"; }
log(){ echo "$*"; }
is_mihomo_running(){ mihomo_pid >/dev/null; }
stop_mihomo || exit 30
wait "$pid" 2>/dev/null
trap - EXIT
echo "PASS"
""".replace('TESTDIR',t)
 run('shell','sh',input=script.encode())
finally:
 run('shell','rm','-rf',t)