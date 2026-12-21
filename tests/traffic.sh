#!/system/bin/sh
# Run in a scratch directory containing the plugin's aghbox.
set -e
sed -n '/^sample_usage() (/,/^cmd_start() {/p' aghbox | sed '$d' > usage.sh
. ./usage.sh
PROXY_DIR=$PWD
UNIX_SOCK=mock
AGHRUN_BIN=mock_totals
mihomo_pid() { echo $$; }
mock_totals() { echo "$up $down"; }
date() { echo "$now"; }
now=1797811200
up=9000000000 down=16000000000
sample_usage force
now=$((now+60))
up=15000000000 down=17000000000
sample_usage tick
sample_usage tick
[ "$(wc -l < traffic.tsv)" -eq 2 ]
usage_history | grep -Fx '1:0 15000000000 17000000000 60'
now=$((now+60))
up=40 down=30
sample_usage tick
usage_history | grep -Fx '1:0 15000000040 17000000030 120'
now=$((now+86400))
! usage_history | grep -q '^1:'
usage_history | grep -Fx '2:1 15000000040 17000000030 120'
now=$((now+604800))
! usage_history | grep -q '^2:'
usage_history | grep -Fx '3:8 15000000040 17000000030 120'
now=$((now+2592000))
[ -z "$(usage_history)" ]
echo "PASS traffic windows and counter reset"
