#!/system/bin/sh
set -eu
cd /data/local/tmp/agh-uid-sandbox
bin=$PWD/probe
tag=aghuid$(date +%s)
server=
rule() {
    iptables -w 2 -t nat "$1" AGH_DNS -p udp -d 127.0.0.1 --dport 53 -m owner --uid-owner "$2" -m string --algo kmp --icase --string "$tag" -j REDIRECT --to-ports "$3"
}
cleanup() {
    set +e
    rule -D 2000 35431 2>/dev/null
    rule -D 10462 35432 2>/dev/null
    if [ -n "$server" ];then kill "$server" 2>/dev/null;wait "$server" 2>/dev/null;fi
    if iptables -w 2 -t nat -S AGH_DNS | grep -q "$tag";then echo "cleanup failed: $tag";exit 1;fi
    echo "rules restored"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
"$bin" serve &
server=$!
sleep 0.15
kill -0 "$server"
rule -I 2000 35431
rule -I 10462 35432
query() {
    echo "$2 v$3 expected=$1"
    su "$1" -c "$bin $2.$tag.example.com. $3" || echo "lookup failed"
}
for family in 4 6; do
    query 2000 allowfirst "$family"
    query 10462 allowfirst "$family"
    query 10462 blockfirst "$family"
    query 2000 blockfirst "$family"
    query 2000 concurrent "$family" &
    a=$!
    sleep 0.02
    query 10462 concurrent "$family"
    wait "$a"
    query 10462 reverse "$family" &
    a=$!
    sleep 0.02
    query 2000 reverse "$family"
    wait "$a"
done
iptables -t nat -nvxL AGH_DNS |grep "$tag" || :