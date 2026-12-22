#!/system/bin/sh
# Run on Android in an isolated working directory with aghlog in $PWD.
set -eu
bin=$PWD/aghlog
dir=$(mktemp -d "$PWD/test.XXXXXX")
trap 'rm -f "$dir/core.log" "$dir/alias" "$dir/id"; rmdir "$dir"' EXIT
file=$dir/core.log
truncate -s 12884901888 "$file"
echo saved >> "$file"
exec 7>>"$file"
inode=$(stat -c %i "$file")
"$bin" --trim "$file"
[ "$(stat -c %s "$file")" = 262144 ]
[ "$(stat -c %i "$file")" = "$inode" ]
echo still-live >&7
exec 7>&-
[ "$(tail -c 17 "$file")" = "$(printf 'saved\nstill-live')" ]
ln -s "$file" "$dir/alias"
if "$bin" --trim "$dir/alias"; then exit 1; fi
echo '12 GiB sparse log, retained tail, open descriptor, symlink checks passed'
: > "$file"
"$bin" "$file" /system/bin/sh -c 'echo $$ > "$1"; echo marker >&2; dd if=/dev/zero bs=65536 count=512 2>/dev/null' sh "$dir/id" &
p=$!
wait "$p"
sleep 1
[ "$(cat "$dir/id")" = "$p" ]
[ "$(head -c 6 "$file")" = marker ]
size=$(stat -c %s "$file")
[ "$size" -gt 32768 ] && [ "$size" -le 32840 ] || exit 1
tail -c 46 "$file" | grep -q suppressed
echo "32 MiB flood: $size bytes written, PID preserved"
