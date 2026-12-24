#!/system/bin/sh
# Run in an isolated scratch directory with customize.sh, AdGuardHome.yaml
# and system/bin/AdGuardHome. No actual module installation or device edits.
set -eu
MODPATH=$PWD
DATA_DIR=$(mktemp -d "$PWD/fixture.XXXXXX")
source=$DATA_DIR/AdGuardHome.yaml
sed -n '/^validate_install_yaml() {/,/^if ! config_check=/{ /^if ! config_check=/d; p; }' customize.sh > "$DATA_DIR/functions"
. "$DATA_DIR/functions"
check_install_config
[ ! -e "$source" ]
cp AdGuardHome.yaml "$source"
check_install_config
cmp "$source" AdGuardHome.yaml
[ ! -e "$DATA_DIR/work/backups" ]
awk '
  NR==64 {print "  ratelimit_subnet_len_ipv4: 24"; print "  ratelimit_subnet_len_ipv6: 56"}
  NR==67 {print "  ratelimit: 25"; print "  port: 5353"}
  NR==68 {print "  anonymize_client_ip: true"}
  {print}
' AdGuardHome.yaml > "$source"
cp "$source" "$DATA_DIR/bad"
mkdir "$DATA_DIR/before"
if validate_install_yaml "$DATA_DIR/before" "$source" > "$DATA_DIR/before.log" 2>&1; then exit 3; fi
grep -F 'already defined' "$DATA_DIR/before.log" | head -1
check_install_config
cmp "$source" AdGuardHome.yaml
cmp "$DATA_DIR/bad" "$DATA_DIR"/work/backups/AdGuardHome.yaml.duplicate.*
check_install_config
cmp "$source" AdGuardHome.yaml
cp "$DATA_DIR/bad" "$source"
echo 'schema_version: 35' >> "$source"
cp "$source" "$DATA_DIR/other"
if check_install_config > "$DATA_DIR/other.log" 2>&1; then exit 4; fi
cmp "$source" "$DATA_DIR/other"
echo 'PASS fresh, valid upgrade, duplicate repair, original backup, repeat, unrelated failure'
