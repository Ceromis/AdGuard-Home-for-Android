# Inputs: bundled template, then the same live YAML twice (inspect, emit).
# Recognize only the block lists emitted by AGH. Other layouts pass through.
function scalar(s) {
    sub(/^[ \t]+/, "", s); sub(/[ \t]+$/, "", s)
    if (s ~ /^".*"$/ || s ~ /^\047.*\047$/) s=substr(s,2,length(s)-2)
    return s
}
function inspect(s, template,    k,v) {
    if (s ~ /^[ \t]*(#.*)?$/) return
    if (s ~ /^[^ \t]/) {
        filtering=(!template && s ~ /^filtering:[ \t]*$/)
        dns=(s ~ /^dns:[ \t]*$/)
        rules=(s ~ /^user_rules:[ \t]*$/)
        key=""
        if (rules && !template) { headers++; header=FNR }
        section=""; row=""
        if (s ~ /^(filters|whitelist_filters):[ \t]*(\[\])?[ \t]*$/) {
            section=s; sub(/:.*/,"",section)
            if (!template) at[section]=FNR
        }
        return
    }
    if (section!="") {
        if (s ~ /^  - /) row=""
        row=row s "\n"
        k=s; sub(/^  (- |  )/,"",k)
        v=scalar(substr(k,index(k,":")+1))
        if (k ~ /^url:/) {
            if (template) url[section]=v
            else known[v]=1
        }
        if (k ~ /^id:/) {
            if (template && (v=="1797552001" || v=="1797552002")) {
                seed[section]=row
                id[section]=v
            }
            if (!template) used[v]=1
        }
        return
    }
    if (rules && !template) {
        if (s !~ /^  - /) { edited=1; return }
        if (++actual<=1308) item[FNR]=1
        return
    }
    if (s ~ /^  blocking_mode: / && filtering) stock_mode=(scalar(substr(s,index(s,":")+1))=="nxdomain")
    if (s == "  blocked_response_ttl: 30" && filtering) ttl_row=FNR
    if (!dns) return
    if (s ~ /^  [a-z_]+:/) {
        key=""
        k=s; sub(/^  /,"",k); sub(/:.*/,"",k)
        v=scalar(substr(s,index(s,":")+1))
        if (k=="upstream_dns_file" && v!="") custom=1
        if (k=="upstream_mode" && v!="load_balance") custom=1
        if (k=="upstream_dns" || k=="fallback_dns") {
            if (v!="") custom=1
            key=k
        }
    } else if (key!="") {
        if (s !~ /^    - /) { custom=1; return }
        if (template) {
            defaults[key]=defaults[key] " " scalar(substr(s,7))
            block[key]=block[key] s "\n"
        } else {
            current[key]=current[key] " " scalar(substr(s,7))
            entry[FNR]=key
        }
    }
}
FNR==1 {
    pass++; dns=rules=0; key=""
    if (pass==3) {
        prev=" https://123.125.81.6/dns-query https://101.101.101.101/dns-query"
        beta7=(current["upstream_dns"]==" https://1.12.12.12/dns-query https://120.53.53.53/dns-query" &&
               current["fallback_dns"]==" https://101.226.4.6/dns-query https://218.30.118.6/dns-query https://123.125.81.6/dns-query")
        prior=" https://1.12.12.12/dns-query https://120.53.53.53/dns-query https://101.226.4.6/dns-query https://218.30.118.6/dns-query"
        standard=(current["upstream_dns"]==prior && (current["fallback_dns"]==prev || current["fallback_dns"]==defaults["fallback_dns"]))
        migrate_dns=(!skip_doh && !custom && (standard || beta7) && block["fallback_dns"]!="" && block["upstream_dns"]!="")
        if (!dns_only) for (k in seed) {
            if (at[k] && !(url[k] in known) && !(id[k] in used)) {
                insert[at[k]]=k
                adds++
            }
        }
        migrate_rules=(stock_prefix && adds==2 && !edited && headers==1 && actual>=1308)
    }
}
pass<3 { inspect($0, pass==1); next }
upgrade_ttl && stock_mode && FNR==ttl_row {print "  blocked_response_ttl: 300";next}
migrate_dns && (FNR in entry) {
    k=entry[FNR]
    if (current[k]!=defaults[k]) {
        if (!sent[k]++) printf "%s", block[k]
        next
    }
}
FNR in insert {
    k=insert[FNR]
    print k ":"
    printf "%s", seed[k]
    next
}
migrate_rules && FNR==header && actual==1308 { print "user_rules: []"; next }
migrate_rules && (FNR in item) { next }
{ print }
