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
def migrate(s, verified=False):
    with tempfile.TemporaryDirectory() as tmp:
        f=Path(tmp)/"live.yaml"
        f.write_text(s,encoding="utf8",newline="\n")
        cmd=[awk, "-v", f"stock_prefix={int(verified)}", "-f", script, template, f, f]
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

# Simulate the previous template without vendoring another copy of its 1,308 entries.
old=replace_block(stock,"  fallback_dns:","  upstream_mode:",old_dns)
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
print("Subscription and migration checks passed")


