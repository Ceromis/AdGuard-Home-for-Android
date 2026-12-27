# Offline recovery for a previous AGH -> Mihomo handoff. Inputs: the saved
# key=value file, then the live AGH YAML twice (inspect, emit). Never rewrite
# a custom upstream list, external upstream file or non-managed local port.
function value(line,    v) {
    v=substr(line,index(line,"=")+1)
    return v
}
function quoted(s) {
    gsub(/\047/,"\047\047",s)
    return "    - \047" s "\047\n"
}
FNR==1 { pass++ }
pass==1 {
    sub(/\r$/, "")
    if (/^mode=(load_balance|parallel|fastest_addr)$/) mode=value($0)
    else if (/^cache_ttl_min=[0-9]+$/) ttl=value($0)
    else if (/^upstream=./ && value($0)!=target) up=up quoted(value($0))
    else if (/^fallback=./ && value($0)!=target) fb=fb quoted(value($0))
    else bad=1
    next
}
pass==2 {
    if (/^[^ \t#]/) {dns=($0 ~ /^dns:[ \t]*$/);list=0;next}
    if (!dns || /^[ \t]*(#.*)?$/) next
    if (/^  [a-z_0-9]+:/) {
        list=0
        if (/^  upstream_dns:[ \t]*$/) {list=1;header=FNR}
        else if (/^  upstream_dns_file:/ && $2!="\"\"" && $2!="\047\047" && NF>1) custom=1
        else if (/^  fallback_dns: *\[\] *$/) fallback=FNR
        else if (/^  upstream_mode:/) balance=FNR
        else if (/^  cache_ttl_min: +0 *$/) cache=FNR
    } else if (list) {
        if (/^    - / && NF==2 && $2==target && !row) row=FNR
        else custom=1
    }
    next
}
pass==3 && FNR==1 {
    if (custom || !header || !row || !fallback || !cache || !balance) exit 3
    if (bad || !up || mode=="" || ttl=="") exit 2
}
FNR==header {printf "  upstream_dns:\n%s",up;next}
FNR==row {next}
FNR==fallback {if (fb) printf "  fallback_dns:\n%s",fb; else print;next}
FNR==balance {print "  upstream_mode: " mode;next}
FNR==cache {print "  cache_ttl_min: " ttl;next}
{print}
