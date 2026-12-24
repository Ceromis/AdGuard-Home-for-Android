#!/system/bin/sh
# ==============================================================================
# AdGuard Home for Android - 模块安装脚本 (customize.sh)
# ==============================================================================
# 功能：Magisk/KernelSU 模块安装时执行，负责：
#   1. 验证设备架构（仅支持 arm64-v8a）
#   2. 备份系统 IFW（Intent Firewall）状态
#   3. 备份私有 DNS 设置
#   4. 安装配套的 Android 管理器 App
#
# 执行时机：模块首次安装或升级时
# 执行环境：Magisk/KernelSU 的模块安装框架
# ==============================================================================

# ------------------------------------------------------------------------------
# 安装信息提示
# 在模块管理器界面显示安装进度和基本信息
# ------------------------------------------------------------------------------
ui_print "- Installing ARM64 AdGuard Home"
ui_print "- Optional proxy plugin available in Settings > Plugins"
ui_print "- Local API default: http://127.0.0.1:3000 (AGH)"
ui_print "- Default credentials: root / root"

# ==============================================================================
# 路径配置
# ==============================================================================
DATA_DIR=/data/adb/agh                                        # 数据持久化目录
IFW_DIR=/data/system/ifw                                      # Android Intent Firewall 目录
IFW_BACKUP=$DATA_DIR/ifw-backup                               # IFW 备份目录

if [ "$(getprop ro.product.cpu.abi)" != "arm64-v8a" ]; then
  abort "This package contains an ARM64 binary and requires arm64-v8a."
fi
chmod 755 "$MODPATH"/*.sh "$MODPATH"/system/bin/* 2>/dev/null

# Validate disposable copies. The core may migrate its input during checks.
validate_install_yaml() {
  local check_dir=$1
  cp "$2" "$check_dir/AdGuardHome.yaml" || return 1
  "$MODPATH/system/bin/AdGuardHome" --no-check-update --check-config \
    -c "$check_dir/AdGuardHome.yaml" -w "$check_dir"
}

check_install_config() (
  local source=$DATA_DIR/AdGuardHome.yaml check_dir backup candidate=
  umask 077
  check_dir=$(mktemp -d /data/local/tmp/agh-install.XXXXXX) || exit 1
  trap 'if [ -n "$candidate" ]; then rm -f "$candidate"; fi; rm -rf "$check_dir"' EXIT
  if [ ! -e "$source" ] && [ ! -L "$source" ]; then
    echo "Fresh install: checking bundled AdGuardHome.yaml"
    validate_install_yaml "$check_dir" "$MODPATH/AdGuardHome.yaml"
    exit $?
  fi
  echo "Existing configuration: checking $source"
  [ -f "$source" ] && [ ! -L "$source" ] || exit 1
  cp "$source" "$check_dir/original" || exit 1
  if validate_install_yaml "$check_dir" "$check_dir/original" > "$check_dir/report" 2>&1; then
    exit 0
  fi
  if ! grep -Fq 'already defined' "$check_dir/report"; then
    cat "$check_dir/report"
    exit 1
  fi
  # Limit recovery to known direct children of dns. Other mappings and
  # repeated subscription fields must never be deduplicated by indentation.
  candidate=$(mktemp "$DATA_DIR/.agh-repair.XXXXXX") || exit 1
  if ! awk '
    /^[^[:space:]#]/ {
      dns = ($0 ~ /^dns:[[:space:]]*(#.*)?$/)
      if (dns && ++sections > 1) exit 2
    }
    dns && /^  (port|anonymize_client_ip|ratelimit|ratelimit_subnet_len_ipv4|ratelimit_subnet_len_ipv6):[[:space:]]/ {
      key=$1
      if (key=="anonymize_client_ip:" ? $2 !~ /^(true|false)$/ : $2 !~ /^[0-9]+$/) exit 2
      if (NF>2 && $3 !~ /^#/) exit 2
      if (seen[key]++) { removed++; next }
    }
    {print}
    END {if (!removed) exit 2}
  ' "$check_dir/original" > "$candidate"; then
    cat "$check_dir/report"
    exit 1
  fi
  validate_install_yaml "$check_dir" "$candidate" || exit 1
  [ ! -L "$DATA_DIR/work" ] && [ ! -L "$DATA_DIR/work/backups" ] || exit 1
  mkdir -p "$DATA_DIR/work/backups" || exit 1
  backup=$(mktemp "$DATA_DIR/work/backups/AdGuardHome.yaml.duplicate.XXXXXX") || exit 1
  cp "$check_dir/original" "$backup" && cmp -s "$check_dir/original" "$backup" || exit 1
  if [ -L "$source" ] || ! cmp -s "$source" "$backup"; then
    echo "Configuration changed during validation. Retry installation."
    exit 1
  fi
  chmod 600 "$candidate" && mv -f "$candidate" "$source" || exit 1
  candidate=
  echo "Repaired duplicate DNS keys (first values kept). Backup: $backup"
)
if ! config_check=$(check_install_config 2>&1); then
  ui_print "$config_check"
  abort "The bundled AdGuard Home cannot read this configuration. Installation cancelled."
fi
ui_print "$config_check"
ui_print "- Configuration check passed"

# 初始化日志目录
mkdir -p "$DATA_DIR/logs"
echo "$(date '+%Y-%m-%d %H:%M:%S') module installation started" >> "$DATA_DIR/logs/install.log"

# ==============================================================================
# IFW 备份
# ==============================================================================
# IFW (Intent Firewall) 是 Android 的应用启动防火墙
# 某些 IFW 规则会阻止 AdGuard Home 的正常运行
# 因此在安装时备份原始状态，卸载时恢复
#
# 备份策略：
#   - 首次安装：完整备份 IFW 目录
#   - 升级安装：保留首次备份，不覆盖
#   - 记录 IFW 目录是否存在（present/absent）
# ==============================================================================
if [ ! -f "$IFW_BACKUP/created" ]; then
  rm -rf "$IFW_BACKUP.tmp"
  mkdir -p "$IFW_BACKUP.tmp/files" || abort "Unable to prepare IFW backup."

  if [ -d "$IFW_DIR" ]; then
    # IFW 目录存在，备份所有文件
    echo present > "$IFW_BACKUP.tmp/state"
    cp -a "$IFW_DIR/." "$IFW_BACKUP.tmp/files/" 2>> "$DATA_DIR/logs/install.log" || abort "Unable to back up /data/system/ifw."
  else
    # IFW 目录不存在，记录状态
    echo absent > "$IFW_BACKUP.tmp/state"
  fi

  date '+%Y-%m-%d %H:%M:%S' > "$IFW_BACKUP.tmp/created"
  chmod 700 "$IFW_BACKUP.tmp" "$IFW_BACKUP.tmp/files"
  mv "$IFW_BACKUP.tmp" "$IFW_BACKUP" || abort "Unable to save IFW backup."
  echo "$(date '+%Y-%m-%d %H:%M:%S') IFW state backed up" >> "$DATA_DIR/logs/install.log"
fi

# ==============================================================================
# 私有 DNS 设置备份
# ==============================================================================
# 备份用户当前的私有 DNS 配置（模式和主机名）
# 卸载时恢复，避免模块安装影响用户的 DNS 隐私设置
# 升级时保留首次备份
# ==============================================================================
# 私有 DNS 备份并入统一状态文件 adgyaml。
AGH_STATE_LIB="$MODPATH/system/bin/aghstate"
[ -r "$AGH_STATE_LIB" ] || abort "Missing runtime state library."
. "$AGH_STATE_LIB"
state_init || abort "Unable to initialize runtime state."
save_private_dns_state || ui_print "- Private DNS unavailable. Will retry before changing settings."

sleep_short() {
  if [ -x /system/bin/toybox ]; then
    /system/bin/toybox sleep 0.2 2>/dev/null && return 0
  fi
  sleep 0.2 2>/dev/null || sleep 1
}

# Bridge handoff. Stage before touching the running installation. Only the
# matching service supervisor and control bridge are retired; leave DNS alone.
handoff_log() {
  echo "$(date '+%Y-%m-%d %H:%M:%S') $*" >> "$DATA_DIR/logs/install.log"
}

owned_supervisor() {
  local pid=$1 cmd comm
  case "$pid" in ''|0*|1|*[!0-9]*) return 1 ;; esac
  [ "$pid" != "$$" ] && [ -r "/proc/$pid/cmdline" ] || return 1
  read -r comm 2>/dev/null < "/proc/$pid/comm" || return 1
  case "$comm" in sh|ash|mksh|busybox|service.sh) ;; *) return 1 ;; esac
  # Toybox tr may retry forever on ESRCH if the shell exits mid-read.
  cmd=$(cat "/proc/$pid/cmdline" 2>/dev/null | tr '\000' '\n') || return 1
  case "$cmd" in
    *"$formal_dir/service.sh"*|*"$live_dir/service.sh"*|*"/data/adb/modules_update/adguardhome/service.sh"*)
      printf '%s\n' "$cmd" | grep -Fxq -e "$formal_dir/service.sh" -e "$live_dir/service.sh" -e /data/adb/modules_update/adguardhome/service.sh ;;
    *) return 1 ;;
  esac
}

owned_bridge() {
  local pid=$1 exe
  case "$pid" in ''|0*|1|*[!0-9]*) return 1 ;; esac
  exe=$(readlink "/proc/$pid/exe" 2>/dev/null) || return 1
  exe=${exe%" (deleted)"}
  case "$exe" in
    "$formal_dir/system/bin/aghbridge"|"$live_dir/system/bin/aghbridge"|/data/adb/modules_update/adguardhome/system/bin/aghbridge) return 0 ;;
    *) return 1 ;;
  esac
}

retire_process() {
  local kind=$1 pid=$2 signal=$3 i=0
  "owned_$kind" "$pid" || return 0
  handoff_log "retiring $kind pid=$pid"
  kill "-$signal" "$pid" 2>/dev/null || :
  while "owned_$kind" "$pid"; do
    i=$((i+1))
    if [ "$i" = 10 ]; then
      # Do not use TERM on a supervisor. Its cleanup also stops the DNS service.
      "owned_$kind" "$pid" && kill -9 "$pid" 2>/dev/null || :
    fi
    [ "$i" -lt 25 ] || return 1
    sleep_short
  done
}

retire_old_runtime() {
  local p comm i=0
  # PID files can be stale; recheck command or executable before every signal.
  retire_process supervisor "$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)" USR1 || return 1
  for p in /proc/[0-9]*; do
    read -r comm 2>/dev/null < "$p/comm" || continue
    case "$comm" in
      sh|ash|mksh|busybox|service.sh) retire_process supervisor "${p##*/}" USR1 || return 1 ;;
    esac
  done
  retire_process bridge "$(state_get bridge_pid 2>/dev/null)" TERM || return 1
  for p in /proc/[0-9]*; do
    read -r comm 2>/dev/null < "$p/comm" || continue
    [ "$comm" = aghbridge ] || continue
    retire_process bridge "${p##*/}" TERM || return 1
  done
  # A non-responsive bridge can still own its listening socket.
  while ! "$launcher" --port-free; do
    i=$((i+1))
    [ "$i" -lt 25 ] || { handoff_log "port 3001 still busy, not installing APK"; return 1; }
    sleep_short
  done
  state_set bridge_pid 0 || return 1
  handoff_log "old bridge stopped; 127.0.0.1:3001 released"
}

prepare_live_runtime() {
  mkdir -p "$live_new/system/bin" "$live_new/system/etc" "$live_new/seed" || return 1
  cp -f "$MODPATH/module.prop" "$MODPATH/AdGuardHome.yaml" "$MODPATH/service.sh" "$live_new/" || return 1
  if [ -d "$MODPATH/seed" ]; then
    cp -a "$MODPATH/seed/." "$live_new/seed/" || return 1
  fi
  cp -a "$MODPATH/system/bin/." "$live_new/system/bin/" || return 1
  if [ -d "$MODPATH/system/etc" ]; then
    cp -a "$MODPATH/system/etc/." "$live_new/system/etc/" || return 1
  fi
  rm -f "$live_new/system/etc/agh-dns-helper.apk"
  chmod 755 "$live_new/service.sh" "$live_new"/system/bin/* 2>/dev/null || return 1
  chmod 644 "$live_new/module.prop" "$live_new/AdGuardHome.yaml" "$live_new"/system/etc/* 2>/dev/null || :

  sh -n "$live_new/service.sh" && sh -n "$live_new/system/bin/aghctl"
}

launch_live_runtime() {
  local root=$1 i=0 pid sp member groups
  [ -f "$root/service.sh" ] || return 1
  "$launcher" --launch-supervisor "$root/service.sh" || return 1
  while [ "$i" -lt 60 ]; do
    sleep_short
    i=$((i+1))
    sp=$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)
    if [ "$i" -eq 25 ] && ! owned_supervisor "$sp"; then
      handoff_log "supervisor not running; retrying launch once"
      "$launcher" --launch-supervisor "$root/service.sh" || return 1
    fi
    pid=$("$launcher" --probe 2>/dev/null) || continue
    if [ "/proc/$pid/exe" -ef "$root/system/bin/aghbridge" ] &&
       owned_supervisor "$sp" && [ "$(state_get bridge_pid 2>/dev/null)" = "$pid" ]; then
      # Check actual membership after exec. A successful probe alone cannot
      # guarantee that closing the installer will leave the service running.
      for member in "$sp" "$pid"; do
        groups=$(cat "/proc/$member/cgroup" 2>/dev/null) || return 1
        handoff_log "runtime pid=$member groups=$(printf '%s' "$groups" | tr '\n' ' ')"
        if printf '%s\n' "$groups" | grep -Eq '^[0-9]*:(memory|freezer)?:.*/(uid|pid)_[0-9]'; then
          ui_print "! Runtime remains in installer group. Reboot to complete activation."
          handoff_log "runtime still in app cgroup pid=$member"
          return 1
        fi
      done
      handoff_log "verified supervisor=$sp bridge=$pid root=$root"
      return 0
    fi
  done
  handoff_log "handoff timed out root=$root"
  return 1
}

restore_previous() {
  rm -f "$handoff"
  [ -f "$previous/service.sh" ] && [ -x "$previous/system/bin/aghbridge" ] || return 0
  launch_live_runtime "$previous" || handoff_log "previous supervisor did not confirm"
}

formal_dir=/data/adb/modules/adguardhome
live_dir=$DATA_DIR/work/live
handoff=$DATA_DIR/work/bridge.installing
launcher=$MODPATH/system/bin/aghbridge
previous=$formal_dir
[ ! -f "$live_dir/service.sh" ] || previous=$live_dir
hot=0
if [ -s "$MODPATH/system/etc/agh-dns-helper.apk" ] && [ "$(getprop sys.boot_completed 2>/dev/null)" = 1 ]; then
  mkdir -p "$DATA_DIR/work" || abort "Cannot prepare bridge handoff"
  live_new=$(mktemp -d "$DATA_DIR/work/live.stage.XXXXXX") || abort "Cannot stage new supervisor"
  prepare_live_runtime || { rm -rf "$live_new"; abort "Cannot prepare live module"; }
  echo "$$" > "$handoff" || abort "Cannot mark bridge handoff"
  ui_print "- Stopping old supervisor and control bridge before APK installation"
  if ! retire_old_runtime; then
    rm -rf "$live_new"
    restore_previous
    abort "Cannot release port 3001 safely. APK installation cancelled."
  fi
  hot=1
fi

# ==============================================================================
# 安装配套 Android App
# ==============================================================================
# 安装打包在模块中的管理器 APK，成功后删除 APK 以节省空间。
#
# 管理器只是控制面板，模块核心（AdGuardHome 二进制 + 脚本）不依赖它才能工作。
# 因此 APK 安装失败一律降级为警告，绝不能 abort 让整个模块刷写失败。
#
# 安装命令使用单行 `pm install -r`（vc51 之前一直用的写法）。之前试过
# `pm install -r -d` 加预卸载重试，在部分设备上反而装不上，因此回退。
# APK 装不上只告警、保留 APK 供手动安装，绝不 abort 让整个模块刷写失败。
# ==============================================================================
APP_APK="$MODPATH/system/etc/agh-dns-helper.apk"
APP_INSTALLED=0
if [ ! -s "$APP_APK" ]; then
  ui_print "- Bundled Android app missing, skipping (module core unaffected)"
else
  ui_print "- Installing bundled Android app"
  # 安装命令回退为之前的单行写法：只用 pm install -r，不加 -d，不预卸载、不重试。
  install_output=$(/system/bin/pm install -r "$APP_APK" 2>&1)

  case "$install_output" in
    *Success*)
      echo "$(date '+%Y-%m-%d %H:%M:%S') companion app installed" >> "$DATA_DIR/logs/install.log"
      ui_print "- Android app installed successfully"
      rm -f "$APP_APK"                                          # 安装成功，删除 APK
      APP_INSTALLED=1
      ;;
    *)
      # 只告警、保留 APK 供用户手动安装；绝不中止模块安装。
      echo "$(date '+%Y-%m-%d %H:%M:%S') companion app installation failed (non-fatal): $install_output" >> "$DATA_DIR/logs/install.log"
      ui_print "! Android app install failed; module core is still installed"
      ui_print "! Install system/etc/agh-dns-helper.apk manually later"
      ;;
  esac
fi


if [ "$hot" = 1 ]; then
  if [ "$APP_INSTALLED" != 1 ]; then
    ui_print "! Restoring previous supervisor because APK installation failed"
    rm -rf "$live_new"
    restore_previous
  else
    old="$live_new.old"
    if [ -d "$live_dir" ]; then
      mv "$live_dir" "$old" || { restore_previous; abort "Cannot switch live directory"; }
    fi
    if ! mv "$live_new" "$live_dir"; then
      [ ! -d "$old" ] || mv "$old" "$live_dir"
      restore_previous
      abort "Cannot activate new bridge"
    fi
    rm -f "$handoff"
    ui_print "- Starting and verifying the new control bridge"
    if launch_live_runtime "$live_dir"; then
      ui_print "- New control bridge is ready on 127.0.0.1:3001"
    else
      ui_print "! Bridge not confirmed. Check logs/install.log and logs/bridge.log"
    fi
    rm -rf "$old"
  fi
fi

if [ -e "$DATA_DIR/AdGuardHome.yaml" ]; then
  ui_print "- Existing AdGuard Home configuration and data kept"
else
  ui_print "- The bundled default configuration will be created on first start"
fi
