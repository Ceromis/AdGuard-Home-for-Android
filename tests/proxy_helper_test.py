"""Regression checks for built-in Mihomo proxy config, offline rules, and BuiltInProxyHelper."""
import base64
import os
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MODULE_PROXY = ROOT / "module" / "proxy"
CONFIG_YAML = MODULE_PROXY / "config.yaml"
BOX_CONFIG = MODULE_PROXY / "box.config"
HELPER_JAVA = ROOT / "app" / "app" / "src" / "main" / "java" / "com" / "adguardhome" / "android" / "BuiltInProxyHelper.java"
MIHOMO_BIN = ROOT / "module" / "system" / "bin" / "mihomo"


def b64(text: str) -> str:
    return base64.b64encode(text.encode("utf-8")).decode("ascii")


def check_static_assets() -> None:
    assert MIHOMO_BIN.is_file(), "mihomo binary missing"
    hdr = MIHOMO_BIN.read_bytes()[:20]
    assert hdr[:4] == b"\x7fELF" and hdr[4] == 2 and int.from_bytes(hdr[18:20], "little") == 183, "mihomo is not AArch64 ELF"
    assert (MODULE_PROXY / "ASN.mmdb").is_file(), "ASN.mmdb missing"
    assert not (MODULE_PROXY / "zashboard.zip").exists(), "zashboard.zip should not be bundled"

    yaml_text = CONFIG_YAML.read_text(encoding="utf-8")
    assert "external-controller-unix: /data/adb/agh/proxy/run/mihomo.sock" in yaml_text
    assert not re.search(r"(?m)^external-controller:", yaml_text), "TCP external-controller must not be set"
    assert not re.search(r"(?m)^external-ui:", yaml_text), "external-ui must not be set"
    assert "mixed-port: 0" in yaml_text
    assert "redir-port: 0" in yaml_text
    assert "tproxy-port: 1536" in yaml_text

    # Every local path referenced under rule-providers must exist in module/proxy/
    paths = re.findall(r"(?m)^\s+path:\s+\./([^\s#]+)", yaml_text)
    assert len(paths) >= 31, f"expected >= 31 rule provider paths, got {len(paths)}"
    for rel in paths:
        assert (MODULE_PROXY / rel).is_file(), f"missing offline rule asset: {rel}"

    box_text = BOX_CONFIG.read_text(encoding="utf-8")
    assert 'mixed_port="0"' in box_text
    assert "api_port=" not in box_text


def check_helper_java() -> None:
    java_home = os.environ.get("JAVA_HOME")
    javac = str(Path(java_home) / "bin" / "javac.exe") if java_home else shutil.which("javac")
    java = str(Path(java_home) / "bin" / "java.exe") if java_home else shutil.which("java")
    assert javac and java, "JDK javac/java not found"

    with tempfile.TemporaryDirectory() as tmp:
        tmp_path = Path(tmp)
        classes = tmp_path / "classes"
        classes.mkdir()
        subprocess.run([javac, "--release", "8", "-encoding", "UTF-8", "-d", str(classes), str(HELPER_JAVA)], check=True)

        box_cfg = tmp_path / "box.config"
        yaml_cfg = tmp_path / "config.yaml"
        subs_tsv = tmp_path / "subscriptions.tsv"
        apps_list = tmp_path / "apps.list"
        rules_list = tmp_path / "custom_rules.list"
        shutil.copy2(BOX_CONFIG, box_cfg)
        shutil.copy2(CONFIG_YAML, yaml_cfg)

        def run_helper(*args: str) -> str:
            out = subprocess.check_output(
                [java, "-cp", str(classes), "com.adguardhome.android.BuiltInProxyHelper", *args],
                stderr=subprocess.STDOUT,
            )
            return out.decode("utf-8").strip()

        # 1. Subscriptions update -> generates proxy-providers & use:
        subs_payload = "主力订阅\thttps://example.com/sub1?token=abc\t1\tMain：\n停用订阅\thttps://example.com/sub2\t0\t\n"
        assert run_helper("subs-set", str(subs_tsv), str(yaml_cfg), str(box_cfg), b64(subs_payload)) == "saved"
        y = yaml_cfg.read_text(encoding="utf-8")
        assert '"sub-1":' in y and "https://example.com/sub1?token=abc" in y
        assert "sub-2" not in y and "sub2" not in y
        assert "additional-prefix: \"Main：\"" in y

        # Refreshing a disabled feed must not activate it or start a listener.
        profile = tmp_path / "preview.yaml"
        cache = run_helper("subs-fetch-profile", str(subs_tsv), str(box_cfg), "1", str(profile))
        preview = profile.read_text(encoding="utf-8")
        assert re.fullmatch(r"feed-[0-9a-f]{32}\.yaml", cache)
        assert cache in preview and "https://example.com/sub2" in preview and "token=abc" not in preview
        assert "listen:" not in preview and "port:" not in preview and "tun:" not in preview
        assert yaml_cfg.read_text(encoding="utf-8") == y
        both = subs_payload.replace("\t0\t", "\t1\t")
        def save_feeds(payload):
            run_helper("subs-set", str(subs_tsv), str(yaml_cfg), str(box_cfg), b64(payload))
            return yaml_cfg.read_text(encoding="utf-8")
        multi = save_feeds(both)
        assert 'additional-prefix: "[1] Main："' in multi and 'additional-prefix: "[2] "' in multi
        assert '    - "sub-2"' in multi and cache in multi and cache not in y
        single = save_feeds(both.splitlines()[1])
        assert cache in single and "sub-2" not in single and "token=abc" not in single
        assert save_feeds(subs_payload) == y

        # 2. Switch to TUN + whitelist + apps -> updates tun.enable, ports, include-package
        assert run_helper("apps-set", str(apps_list), str(yaml_cfg), str(box_cfg), b64("0:com.android.chrome\n999:com.tencent.mm\n")) == "saved"
        assert run_helper("config-set", str(box_cfg), str(yaml_cfg), str(subs_tsv), str(apps_list),
                          b64("proxy_method=TUN\nproxy_mode=whitelist\nipv6=disable\nmixed_port=0\n")) == "saved"
        y = yaml_cfg.read_text(encoding="utf-8")
        assert "  enable: true\n" in y
        assert "tproxy-port: 0\n" in y
        assert "redir-port: 0\n" in y
        assert "  include-package:\n    - com.android.chrome\n    - com.tencent.mm\n" in y
        assert "external-controller-unix: /data/adb/agh/proxy/run/mihomo.sock" in y
        assert "\nexternal-controller:" not in y

        # 3. Fallback redir port helper
        assert run_helper("enable-redir-fallback", str(yaml_cfg), "7891") == "ok"
        y = yaml_cfg.read_text(encoding="utf-8")
        assert "redir-port: 7891\n" in y and "tproxy-port: 0\n" in y

        # 4. Clearing subscriptions cleanly restores direct-only anchors without broken use:
        assert run_helper("subs-set", str(subs_tsv), str(yaml_cfg), str(box_cfg), b64("\n")) == "saved"
        y = yaml_cfg.read_text(encoding="utf-8")
        assert "proxy-providers: {}" in y and "  use:" not in y

        # 5. Custom rules write
        assert run_helper("rules-set", str(rules_list), b64("DOMAIN-SUFFIX,example.org\n")) == "saved"
        assert rules_list.read_text(encoding="utf-8").strip() == "DOMAIN-SUFFIX,example.org"

        # 6. Offline AGH YAML synergy restore when AGH API is down
        agh_yaml = tmp_path / "AdGuardHome.yaml"
        shutil.copy2(ROOT / "module" / "AdGuardHome.yaml", agh_yaml)
        # Simulate AGH modified to 127.0.0.1:1053 and port 1 (unreachable API)
        modified = agh_yaml.read_text(encoding="utf-8").replace("127.0.0.1:3000", "127.0.0.1:1")
        modified = modified.replace("https://1.12.12.12/dns-query", "127.0.0.1:1053")
        modified = modified.replace("cache_ttl_min: 600", "cache_ttl_min: 0")
        agh_yaml.write_text(modified, encoding="utf-8")
        backup = tmp_path / "backup.conf"
        backup.write_text(
            "mode=load_balance\ncache_ttl_min=600\n"
            "upstream=https://1.12.12.12/dns-query\nupstream=https://120.53.53.53/dns-query\n"
            "fallback=https://101.101.101.101/dns-query\n",
            encoding="utf-8",
        )
        assert run_helper("agh-synergy-disable", str(agh_yaml), str(backup)) == "synergy-restored"
        assert not backup.exists(), "backup file should be deleted after restore"
        restored = agh_yaml.read_text(encoding="utf-8")
        assert "https://1.12.12.12/dns-query" in restored
        assert "127.0.0.1:1053" not in restored
        assert "cache_ttl_min: 600" in restored


if __name__ == "__main__":
    check_static_assets()
    check_helper_java()
    print("Built-in proxy assets and BuiltInProxyHelper checks passed")
