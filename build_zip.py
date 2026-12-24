#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Pack the Magisk/KernelSU module zip for AdGuard Home for Android.

Usage: build_zip.py <module_dir> <output_zip> <app_apk> <module_prop>
The app APK is embedded as system/etc/agh-dns-helper.apk and module.prop is
replaced by the freshly copied release version.
"""
import os
import re
import sys
import json
import zipfile

def add(zf, path, arcname, mode):
    zi = zipfile.ZipInfo(arcname)
    zi.compress_type = zipfile.ZIP_DEFLATED
    zi.external_attr = (mode & 0xFFFF) << 16
    zi.date_time = (2026, 12, 18, 0, 0, 0)
    with open(path, "rb") as f:
        data = f.read()
    # Android executes these via the shebang, including extensionless scripts.
    if data.startswith(b"#!") or arcname == "module.prop":
        data = data.replace(b"\r\n", b"\n")
        if b"\r" in data:
            raise ValueError("Unexpected carriage return in " + arcname)
    zf.writestr(zi, data)

def check_dns_template(path):
    """Check the bundled template's two-space DNS mapping before writing a ZIP."""
    seen = {}
    in_dns = False
    with open(path, encoding="utf-8") as template:
        for number, line in enumerate(template, 1):
            if not line.strip() or line.lstrip().startswith("#"):
                continue
            if not line[0].isspace():
                in_dns = line.split("#", 1)[0].strip() == "dns:"
                if not in_dns:
                    continue
                key = "dns"
            elif in_dns and (match := re.match(r"^  ([a-zA-Z0-9_]+):(?:\s|$)", line)):
                key = "dns." + match[1]
            else:
                continue
            if key in seen:
                raise ValueError(f"{path}: duplicate {key} on lines {seen[key]} and {number}")
            seen[key] = number

def main():
    if len(sys.argv) != 5:
        print("usage: build_zip.py <module_dir> <output_zip> <app_apk> <module_prop>", file=sys.stderr)
        return 1
    module_dir, output_zip, app_apk, module_prop = sys.argv[1:5]

    check_dns_template(os.path.join(module_dir, "AdGuardHome.yaml"))
    root_scripts = ["action.sh", "customize.sh", "post-fs-data.sh", "service.sh", "uninstall.sh"]
    with zipfile.ZipFile(output_zip, "w", zipfile.ZIP_DEFLATED) as zf:
        add(zf, os.path.join(module_dir, "AdGuardHome.yaml"), "AdGuardHome.yaml", 0o644)
        for name in root_scripts:
            add(zf, os.path.join(module_dir, name), name, 0o755)
        seed_dir = os.path.join(module_dir, "seed")
        if os.path.isdir(seed_dir):
            for root, _dirs, files in os.walk(seed_dir):
                for name in sorted(files):
                    full = os.path.join(root, name)
                    rel = os.path.relpath(full, module_dir).replace(os.sep, "/")
                    add(zf, full, rel, 0o644)
        # Package exact copies of the public subscriptions for offline first boot.
        rules = os.path.join(os.path.dirname(os.path.abspath(module_dir)), "rules")
        for filename, filter_id in (("block.txt", 1797552001), ("allow.txt", 1797552002)):
            add(zf, os.path.join(rules, filename), f"seed/filters/{filter_id}.txt", 0o644)
        system_dir = os.path.join(module_dir, "system")
        if os.path.isdir(system_dir):
            for root, _dirs, files in os.walk(system_dir):
                for name in sorted(files):
                    full = os.path.join(root, name)
                    rel = os.path.relpath(full, module_dir).replace(os.sep, "/")
                    mode = 0o755 if rel.startswith("system/bin/") else 0o644
                    if rel not in ("system/bin/aghbox", "system/bin/aghrun", "system/bin/mihomo"):
                        add(zf, full, rel, mode)
        add(zf, module_prop, "module.prop", 0o644)
        add(zf, app_apk, "system/etc/agh-dns-helper.apk", 0o644)
    project = os.path.dirname(os.path.abspath(module_dir))
    with open(os.path.join(project, "plugin", "plugin.json"), encoding="utf-8") as src:
        plugin_version = json.load(src)["version"]
    plugin_zip = os.path.join(os.path.dirname(output_zip), f"AGH-Mihomo-{plugin_version}-arm64.zip")
    with zipfile.ZipFile(plugin_zip, "w", zipfile.ZIP_DEFLATED) as zf:
        for name in ("plugin.json", "agh-api-1"):
            add(zf, os.path.join(project, "plugin", name), name, 0o644)
        for name in ("aghbox", "aghrun", "aghlog", "mihomo"):
            add(zf, os.path.join(system_dir, "bin", name), "bin/" + name, 0o755)
        for name in ("third_party/mihomo/NOTICE.txt", "third_party/surfing/LICENSE", "native/aghrun.c", "native/aghlog.c", "LICENSE"):
            add(zf, os.path.join(project, name), name, 0o644)
        proxy_dir = os.path.join(module_dir, "proxy")
        if os.path.isdir(proxy_dir):
            for root, _dirs, files in os.walk(proxy_dir):
                _dirs.sort()
                for name in sorted(files):
                    full = os.path.join(root, name)
                    rel = os.path.relpath(full, module_dir).replace(os.sep, "/")
                    add(zf, full, rel, 0o644)
    print("packed: %s" % plugin_zip)
    print("packed: %s" % output_zip)
    return 0

if __name__ == "__main__":
    sys.exit(main())
