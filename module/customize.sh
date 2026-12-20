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

# 校验副本，允许新核心试迁移，运行配置仍由正式启动的核心管理。
check_install_config() (
  local source=$DATA_DIR/AdGuardHome.yaml check_dir
  [ -e "$source" ] || source=$MODPATH/AdGuardHome.yaml
  umask 077
  check_dir=$(mktemp -d /data/local/tmp/agh-install.XXXXXX) || exit 1
  trap 'rm -rf "$check_dir"' EXIT
  cp "$source" "$check_dir/AdGuardHome.yaml" || exit 1
  "$MODPATH/system/bin/AdGuardHome" --no-check-update --check-config \
    -c "$check_dir/AdGuardHome.yaml" -w "$check_dir"
)
if ! config_check=$(check_install_config 2>&1); then
  ui_print "$config_check"
  abort "The bundled AdGuard Home cannot read this configuration. Installation cancelled."
fi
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

# ==============================================================================
# 热切换控制桥与监督器（免硬重启生效）
# ==============================================================================
# KernelSU/SukiSU 会在 customize.sh 返回后卸载 /data/adb/modules_update 镜像，
# 因此绝不能让常驻进程直接引用 $MODPATH。这里在 /data/adb/agh/work/live 生成
# 独立运行副本，先终结旧版监督器与旧版 aghbridge（不中断运行中的 AdGuardHome/代理），
# 再以独立会话拉起新版监督器与匹配新令牌的 aghbridge；下次重启时由 post-fs-data.sh
# 自动清理临时副本并切回正式模块目录。
# ==============================================================================
sleep_short() {
  if [ -x /system/bin/toybox ]; then
    /system/bin/toybox sleep 0.2 2>/dev/null && return 0
  fi
  sleep 0.2 2>/dev/null || sleep 1
}

terminate_old_supervisors() {
  local sp p cmd c ppid cname i children
  local pids=""
  sp=$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)
  case "$sp" in ''|0*|1|*[!0-9]*) sp= ;; esac
  [ -n "$sp" ] && pids=" $sp "
  for p in /proc/[0-9]*; do
    p=${p#/proc/}
    [ "$p" = "$$" ] && continue
    [ -r "/proc/$p/cmdline" ] || continue
    cmd=$(tr '\000' ' ' < "/proc/$p/cmdline" 2>/dev/null) || continue
    case "$cmd" in
      *"/adguardhome/service.sh"*|*"/agh/work/live/service.sh"*)
        case "$pids" in
          *" $p "*) ;;
          *) pids="$pids$p " ;;
        esac
        ;;
    esac
  done
  for sp in $pids; do
    kill -0 "$sp" 2>/dev/null || continue
    # 必须在终结旧监督器前先快照其子进程（否则父进程退出后子进程会被 init 收养、PPid 变成 1）。
    children=""
    for c in /proc/[0-9]*; do
      c=${c#/proc/}
      [ -r "/proc/$c/status" ] || continue
      ppid=$(awk '/^PPid:/ { print $2; exit }' "/proc/$c/status" 2>/dev/null)
      [ "$ppid" = "$sp" ] || continue
      cname=$(awk '/^Name:/ { print $2; exit }' "/proc/$c/status" 2>/dev/null)
      case "$cname" in
        sh|ash|mksh|sleep|toybox|busybox) children="$children $c" ;;
      esac
    done
    # 新版监督器收到 USR1 会优雅退让且不停止 DNS/代理服务；旧版默认收到 USR1 会直接退出。
    kill -USR1 "$sp" 2>/dev/null || :
    i=0
    while [ "$i" -lt 5 ]; do
      kill -0 "$sp" 2>/dev/null || break
      sleep_short
      i=$((i + 1))
    done
    # 清理旧监督器的 shell/sleep 子进程，避免它们继续持有 supervisor.lock 或轮询旧脚本。
    for c in $children; do
      kill -0 "$c" 2>/dev/null || continue
      cname=$(awk '/^Name:/ { print $2; exit }' "/proc/$c/status" 2>/dev/null)
      case "$cname" in
        sh|ash|mksh|sleep|toybox|busybox) kill -9 "$c" 2>/dev/null || : ;;
      esac
    done
    # 对仍存活的旧监督器使用 SIGKILL，避免触发旧脚本 HUP/INT/TERM 清理钩子误停 AdGuardHome/代理。
    if kill -0 "$sp" 2>/dev/null; then
      kill -9 "$sp" 2>/dev/null || :
    fi
  done
}

terminate_old_bridges() {
  local probe_bin=$1 p comm exe i pids="" probed state_pid
  state_pid=$(state_get bridge_pid 2>/dev/null)
  case "$state_pid" in ''|0*|1|*[!0-9]*) state_pid= ;; esac
  [ -n "$state_pid" ] && pids=" $state_pid "
  probed=$("$probe_bin" --probe 2>/dev/null) || probed=
  case "$probed" in ''|0*|1|*[!0-9]*) probed= ;; esac
  case "$pids" in
    *" $probed "*) ;;
    *) [ -n "$probed" ] && pids="$pids$probed " ;;
  esac
  for p in /proc/[0-9]*; do
    p=${p#/proc/}
    [ -r "/proc/$p/comm" ] || continue
    read -r comm < "/proc/$p/comm" 2>/dev/null || continue
    [ "$comm" = aghbridge ] || continue
    exe=$(readlink "/proc/$p/exe" 2>/dev/null) || exe=
    case "$exe" in
      */aghbridge|*/aghbridge\ \(deleted\))
        case "$pids" in
          *" $p "*) ;;
          *) pids="$pids$p " ;;
        esac
        ;;
    esac
  done
  for p in $pids; do
    [ -r "/proc/$p/comm" ] || continue
    read -r comm < "/proc/$p/comm" 2>/dev/null || continue
    [ "$comm" = aghbridge ] || continue
    exe=$(readlink "/proc/$p/exe" 2>/dev/null) || exe=
    case "$exe" in
      */aghbridge|*/aghbridge\ \(deleted\)) ;;
      *) continue ;;
    esac
    echo "$(date '+%Y-%m-%d %H:%M:%S') stopping old aghbridge pid=$p exe=$exe" >> "$DATA_DIR/logs/install.log"
    kill "$p" 2>/dev/null || :
    i=0
    while [ "$i" -lt 15 ]; do
      kill -0 "$p" 2>/dev/null || break
      sleep_short
      i=$((i + 1))
    done
    if kill -0 "$p" 2>/dev/null; then
      kill -9 "$p" 2>/dev/null || :
    fi
  done
  i=0
  while [ "$i" -lt 10 ]; do
    "$probe_bin" --probe >/dev/null 2>&1 || break
    sleep_short
    i=$((i + 1))
  done
  state_set bridge_pid 0 >/dev/null 2>&1 || :
}

hot_reload_runtime() {
  local live_dir=$DATA_DIR/work/live live_new=$DATA_DIR/work/live.new new_pid i
  rm -rf "$live_new" || return 1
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

  terminate_old_supervisors
  terminate_old_bridges "$live_new/system/bin/aghbridge"

  rm -rf "$live_dir" && mv "$live_new" "$live_dir" || return 1

  (
    cd / || exit 1
    exec </dev/null >/dev/null 2>&1
    for fd in /proc/self/fd/*; do
      fd=${fd##*/}
      case "$fd" in
        ''|*[!0-9]*|0|1|2) ;;
        *) eval "exec ${fd}>&-" 2>/dev/null || : ;;
      esac
    done
    if [ -x /system/bin/toybox ]; then
      exec /system/bin/toybox setsid /system/bin/sh "$live_dir/service.sh"
    elif command -v setsid >/dev/null 2>&1; then
      exec setsid /system/bin/sh "$live_dir/service.sh"
    else
      nohup /system/bin/sh "$live_dir/service.sh" >/dev/null 2>&1 &
    fi
  ) &

  i=0
  while [ "$i" -lt 20 ]; do
    new_pid=$("$live_dir/system/bin/aghbridge" --probe 2>/dev/null) || new_pid=
    if [ -n "$new_pid" ] && [ "/proc/$new_pid/exe" -ef "$live_dir/system/bin/aghbridge" ]; then
      echo "$(date '+%Y-%m-%d %H:%M:%S') live bridge reloaded pid=$new_pid" >> "$DATA_DIR/logs/install.log"
      ui_print "- Control bridge switched to new version (pid=$new_pid); ready immediately"
      return 0
    fi
    sleep_short
    i=$((i + 1))
  done
  echo "$(date '+%Y-%m-%d %H:%M:%S') live bridge reload timed out waiting for probe" >> "$DATA_DIR/logs/install.log"
  return 1
}

if [ "$APP_INSTALLED" = 1 ] && [ "$(getprop sys.boot_completed 2>/dev/null)" = "1" ]; then
  ui_print "- Reloading control bridge and supervisor for immediate use"
  if ! hot_reload_runtime; then
    ui_print "! Live bridge reload did not confirm in time; reboot if manager cannot connect"
  fi
fi

if [ -e "$DATA_DIR/AdGuardHome.yaml" ]; then
  ui_print "- Existing AdGuard Home configuration and data kept"
else
  ui_print "- The bundled default configuration will be created on first start"
fi
