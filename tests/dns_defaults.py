"""Regression check for the 2026-12-18 defaults. Run with Python 3.10+ and awk."""
import shutil
import subprocess
import tempfile
from pathlib import Path
root=Path(__file__).resolve().parents[1]
awk=shutil.which("awk") or str(Path(shutil.which("git")).parent.parent/"usr/bin/awk.exe")
module=root/"module"
template=module/"AdGuardHome.yaml"
script=module/"system/etc/agh-defaults.awk"
stock=template.read_text(encoding="utf8")
old_dns="""  fallback_dns:
    - https://123.125.81.6/dns-query
    - https://101.101.101.101/dns-query
"""
def replace_block(s,start,end,body):
    return s[:s.index(start)] + body + s[s.index(end,s.index(start)):]
def migrate(s, verified=False, dns_only=False, upgrade_ttl=False, skip_doh=False):
    with tempfile.TemporaryDirectory() as tmp:
        f=Path(tmp)/"live.yaml"
        f.write_text(s,encoding="utf8",newline="\n")
        cmd=[awk, "-v", f"upgrade_ttl={int(upgrade_ttl)}", "-v", f"skip_doh={int(skip_doh)}", "-v", f"stock_prefix={int(verified)}", "-v", f"dns_only={int(dns_only)}", "-f", script, template, f, f]
        return subprocess.check_output(cmd).decode("utf8").replace("\r\n","\n")


def read_rules(name):
    lines=(root/"rules"/name).read_text(encoding="utf8").splitlines()
    active=[line for line in lines if line and not line.startswith(("#","!"))]
    assert active and len(active)==len(set(active))
    return set(active)


blocked=read_rules("block.txt")
allowed=read_rules("allow.txt")
assert all(r.startswith("||") for r in blocked)
assert all(r.startswith("@@") for r in allowed)
assert not blocked.intersection(r[2:] for r in allowed)
assert "||sdkfp.jd.com^$important" in blocked
assert "user_rules: []" in stock
assert migrate(stock)==stock
short=stock.replace("blocked_response_ttl: 300","blocked_response_ttl: 30")
assert short!=stock and migrate(short, upgrade_ttl=True, skip_doh=True)==stock
assert migrate(short)==short
for personal in (short.replace("blocking_mode: nxdomain","blocking_mode: null_ip"),
                 short.replace("blocked_response_ttl: 30","blocked_response_ttl: 15")):
    assert migrate(personal, upgrade_ttl=True)==personal

# Simulate the previous template without vendoring another copy of its 1,308 entries.
prior=stock.replace("223.5.5.5/dns-query","1.12.12.12/dns-query").replace("223.6.6.6/dns-query","120.53.53.53/dns-query")
assert "1.12.12.12/dns-query" in prior and "1.12.12.12/dns-query" not in stock
assert migrate(prior)==stock
old=replace_block(prior,"  fallback_dns:","  upstream_mode:",old_dns)
for name in ["block","allow"]:
    url=next(line for line in old.splitlines() if line.endswith(f"/main/rules/{name}.txt"))
    begin=old.rindex("  - enabled:",0,old.index(url))
    old=old[:begin]+old[old.index("\n",old.index("    id:",begin))+1:]
legacy="user_rules:\n"+"".join(f"  - '||legacy{i}.example^'\n" for i in range(1308))
def with_rules(body):
    return old.replace("user_rules: []\n",body)


manual="  - '@@||mine.example^$important'\n"
for previous,verified,want in [
    (legacy,True,"user_rules: []\n"),
    (legacy+manual,True,"user_rules:\n"+manual),
    (legacy+manual,False,legacy+manual),
    ("user_rules:\n"+manual,False,"user_rules:\n"+manual),
    ("user_rules: []\n",False,"user_rules: []\n"),
]:
    result=migrate(with_rules(previous),verified)
    assert want+"dhcp:" in result
    assert result.count("/rules/block.txt")==result.count("/main/rules/allow.txt")==1
    assert "sdns://" in result
    assert migrate(result)==result

for key,val in [("1.12.12.12","192.0.2.1"),("123.125.81.6","192.0.2.42"),
                ('upstream_dns_file: ""','upstream_dns_file: /data/custom.txt'),
                ("load_balance","parallel")]:
    out=migrate(old.replace(key,val))
    assert val in out and "sdns://" not in out and "/rules/block.txt" in out

custom=old.replace("cache_ttl_min: 600","cache_ttl_min: 65").replace("cache_optimistic: true","cache_optimistic: false")
assert "cache_ttl_min: 65" in migrate(custom) and "cache_optimistic: false" in migrate(custom)
collision=with_rules(legacy).replace("1721861846","1797552001")
assert legacy in migrate(collision,True) and "/rules/block.txt" not in migrate(collision,True)
# The previous migration may have run already. Never re-add subscriptions.
dns_only=migrate(old, dns_only=True)
assert "/main/rules/allow.txt" not in dns_only
assert "223.5.5.5/dns-query" in dns_only and "120.53.53.53/dns-query" not in dns_only
for altered in (prior.replace("120.53.53.53","192.0.2.3"),
                prior.replace("101.101.101.101","192.0.2.4"),
                prior.replace("load_balance","parallel"),
                prior.replace('upstream_dns_file: ""','upstream_dns_file: /custom')):
    assert migrate(altered, dns_only=True)==altered
def cold(source, backup):
    with tempfile.TemporaryDirectory() as tmp:
        live=Path(tmp)/"config.yaml"
        saved=Path(tmp)/"backup.conf"
        live.write_text(source, encoding="utf8", newline="\n")
        saved.write_text(backup, encoding="utf8", newline="\n")
        return subprocess.run([awk, "-v", "target=127.0.0.1:1053", "-f",
                               module/"system/etc/agh-restore-dns.awk", saved, live, live],
                              capture_output=True, text=True, encoding="utf8")


# After a crash only a previously managed local-only handoff can be replaced.
stale=replace_block(stock, "  upstream_dns:", "  upstream_dns_file:",
                    "  upstream_dns:\n    - 127.0.0.1:1053\n")
stale=replace_block(stale, "  fallback_dns:", "  upstream_mode:", "  fallback_dns: []\n")
stale=stale.replace("cache_ttl_min: 600","cache_ttl_min: 0")
backup="mode=parallel\ncache_ttl_min=65\nupstream=https://dns.example/dns-query?a=1\nfallback=192.0.2.1\n"
recovered=cold(stale, backup)
assert recovered.returncode==0 and "127.0.0.1:1053" not in recovered.stdout
for field in ("https://dns.example/dns-query?a=1", "192.0.2.1", "cache_ttl_min: 65", "upstream_mode: parallel"):
    assert field in recovered.stdout
assert migrate(recovered.stdout, dns_only=True)==recovered.stdout
for untouched in (stock, recovered.stdout, stale.replace("1053","1054"),
                  stale.replace('upstream_dns_file: ""','upstream_dns_file: /custom'),
                  stale.replace("1053","1053\n    - 192.0.2.1")):
    result=cold(untouched, backup)
    assert result.returncode==3 and not result.stdout
for invalid in ("mode=parallel\n", backup+"upstream=127.0.0.1:1053\n"):
    result=cold(stale, invalid)
    assert result.returncode==2 and not result.stdout
print("Subscription, migration and cold DNS recovery checks passed")


