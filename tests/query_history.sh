#!/system/bin/sh
# Run in an isolated Android scratch folder with aghquery, aghctl, service.sh and AdGuardHome.yaml.
set -e
testdir=$(mktemp -d "$PWD/query.XXXXXX")
DATA_DIR=$testdir
MODDIR=$testdir
mkdir -p "$testdir/system/bin" "$testdir/work/data/filters" "$testdir/logs"
cp ./aghquery "$testdir/system/bin/"
chmod 755 "$testdir/system/bin/aghquery"
sed -n '/^maintain_query_history() {/,/^}/p' service.sh > "$testdir/test.sh"
sed -n '/^migrate_config() {/,/^}/p' aghctl >> "$testdir/test.sh"
. "$testdir/test.sh"
log() { echo "$*"; }
refresh_defaults_20261218() { return 1; }
CONFIG=$testdir/live.yaml
sed 's/^  file_enabled: false/  file_enabled: true/;s/^  size_memory: 1000/  size_memory: 100000/' AdGuardHome.yaml > "$CONFIG"
migrate_config || exit 2
sed 's/^  port: 53$/  port: 5353/' AdGuardHome.yaml > "$testdir/expected"
cmp "$CONFIG" "$testdir/expected"
if migrate_config; then exit 3; fi
sed '/^  file_enabled:/d;/^  size_memory:/d' AdGuardHome.yaml > "$CONFIG"
migrate_config || exit 4
grep -Fq '  file_enabled: false' "$CONFIG"
grep -Fq '  size_memory: 1000' "$CONFIG"
sed '/^querylog:/,/^statistics:/s/^  enabled: true/  enabled: false/;s/^  size_memory: 1000/  size_memory: 50/' "$testdir/expected"  > "$CONFIG"
if migrate_config; then exit 5; fi
echo "migration and disabled/smaller history passed"
data=$testdir/work/data
for file in querylog.json querylog.json.1 stats.db filters/1.txt; do
  truncate -s 18253611008 "$data/$file"
  printf 'partial\n{"last":true}\n' >> "$data/$file"
done
maintain_query_history
cat "$testdir/logs/service.log"
for file in querylog.json querylog.json.1; do
  [ "$(stat -c %s "$data/$file")" = 14 ]
  [ "$(cat "$data/$file")" = '{"last":true}' ]
done
for file in stats.db filters/1.txt; do
  [ "$(stat -c %s "$data/$file")" = 18253611030 ]
done
mv "$data/querylog.json" "$data/old"
ln -s stats.db "$data/querylog.json"
maintain_query_history
[ "$(stat -c %s "$data/stats.db")" = 18253611030 ]
echo "17 GiB x2 trimmed; stats, filters and symlink target intact"
