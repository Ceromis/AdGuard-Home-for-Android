# Only migrate the exact beta7 DNS pair, leaving custom lists and file overrides alone.
function scalar(s) {
    sub(/^[ \t]+/,"",s); sub(/[ \t]+$/,"",s)
    if (s ~ /^".*"$/ || s ~ /^\047.*\047$/) s=substr(s,2,length(s)-2)
    return s
}
function flush_dns() {
    if (key == "upstream_dns") upstream=values
    if (key == "fallback_dns") fallback=values
    key=""; values=""
}
function read_config(s,   x) {
    if (s ~ /^[^ \t#]/) {
        flush_dns()
        dns=(s ~ /^dns:[ \t]*$/)
    }
    if (dns && s ~ /^  [a-z_]+:/) {
        flush_dns()
        x=s; sub(/^  /,"",x); sub(/:.*/,"",x)
        if (x=="upstream_dns_file" && scalar(substr(s,index(s,":")+1))!="") custom=1
        if (x=="upstream_dns" || x=="fallback_dns") {
            if (s !~ /:[ \t]*$/) custom=1
            key=x
        }
    } else if (key!="") {
        if (s ~ /^    - /) {
            values=values " " scalar(substr(s,7))
            old[FNR]=key
        } else if (s !~ /^[ \t]*(#.*)?$/) custom=1
    }
}
NR==FNR {read_config($0);next}
FNR==1 {
    flush_dns()
    change=(!custom && upstream==" https://1.12.12.12/dns-query https://120.53.53.53/dns-query" &&
        fallback==" https://101.226.4.6/dns-query https://218.30.118.6/dns-query https://123.125.81.6/dns-query")
}
change && old[FNR]!="" {
    if (old[FNR]=="upstream_dns" && !up++) {
        print "    - https://1.12.12.12/dns-query"
        print "    - https://120.53.53.53/dns-query"
        print "    - https://101.226.4.6/dns-query"
        print "    - https://218.30.118.6/dns-query"
    }
    if (old[FNR]=="fallback_dns" && !fb++) {
        print "    - https://123.125.81.6/dns-query"
        print "    - https://101.101.101.101/dns-query"
    }
    next
}
{print}
