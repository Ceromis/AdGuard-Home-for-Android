#!/system/bin/sh
set -eu
bin=/data/local/tmp/agh-uid-sandbox/probe
dns=$(awk '/^resolver_dns:/{print $2}' /data/adb/agh/adgyaml)
case "$dns" in ''|*[!0-9.]*|127.*) exit 1;; esac
rule() {
    action=$1; dst=$2; uid=$3; shift 3
    iptables -w 2 -t nat "$action" AGH_DNS -p udp -d "$dst" --dport 53 -m owner --uid-owner "$uid" -m string --algo kmp --icase --hex-string "$pat" -j "$@"
}
cleanup() {
    set +e
    if [ -n "${server:-}" ]; then kill "$server" 2>/dev/null; wait "$server" 2>/dev/null; server=; fi
    rule -D 127.0.0.1 2000 REDIRECT --to-ports 35433 2>/dev/null
    rule -D "$dns" 0 RETURN 2>/dev/null
    if iptables -w 2 -t nat -S AGH_DNS |grep -qF "$pat";then echo cleanup-failed;exit 1;fi
    echo restored
}
for domain in sdkfp.jd.com www.example.org;do
    case "$domain" in sdk*) pat='|0573646b6670026a6403636f6d00|';; *) pat='|03777777076578616d706c65036f726700|';; esac
    echo "$domain"
    trap cleanup EXIT
    trap 'exit 1' HUP INT TERM
    "$bin" relay "$dns" &
    server=$!
    sleep 0.1
    kill -0 "$server"
    rule -I "$dns" 0 RETURN
    rule -I 127.0.0.1 2000 REDIRECT --to-ports 35433
    for id in 10462 2000 2000 10462;do
        su "$id" -c "$bin $domain. 4" || :
    done
    echo "direct core port by allow uid"
    su 2000 -c "$bin 127.0.0.1 5353 $domain" || :
    iptables -t nat -nvxL AGH_DNS |awk '/STRING/{print $3, $1}'
    cleanup
    trap - EXIT
    set -e
done
