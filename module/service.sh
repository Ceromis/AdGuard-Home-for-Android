#!/system/bin/sh
# ==============================================================================
# AdGuard Home for Android - 服务监督脚本
# ==============================================================================
# 功能：作为 Magisk/KernelSU 模块的常驻服务监督器，负责：
#   1. 启动和监控 AdGuard Home 核心进程
#   2. 启动和管理原生控制桥 (aghbridge)
#   3. 周期性同步网络状态和 DNS 接管
#   4. 日志维护和清理
#   5. 代理状态监控
#   6. 进程崩溃后的自动恢复
# ==============================================================================

# ------------------------------------------------------------------------------
# 基础路径配置
# ------------------------------------------------------------------------------
MODDIR=${0%/*}                                    # 模块根目录（脚本所在目录的父目录）
export AGH_MODDIR=$MODDIR
DATA_DIR=/data/adb/agh                           # 数据持久化目录，存放配置、日志、状态文件
AGH_BIN=$MODDIR/system/bin/AdGuardHome            # AdGuard Home 二进制文件路径
CTL=$MODDIR/system/bin/aghctl                     # 控制脚本路径，用于管理服务生命周期
BRIDGE=$MODDIR/system/bin/aghbridge               # 原生控制桥二进制，监听本地端口接受控制命令
PROXY_CTL=$MODDIR/system/bin/aghproxy             # 外部代理兼容控制脚本

# ------------------------------------------------------------------------------
# 进程 ID 文件和状态文件
# ------------------------------------------------------------------------------
STATE_FILE=$DATA_DIR/adgyaml                          # 唯一运行时状态文件（adgyaml）
AGH_STATE_LIB=$MODDIR/system/bin/aghstate             # 共享状态读写实现
LOG_MAX_BYTES=${AGH_LOG_MAX_BYTES:-524288}        # 单个日志文件最大大小（默认 512KB）
LOG_KEEP_BYTES=${AGH_LOG_KEEP_BYTES:-262144}      # 日志裁剪后保留大小（默认 256KB）
LOG_MAINT_PID=                                    # 日志维护子进程 PID
PROXY_WATCH_PID=                                  # 代理监控子进程 PID

# ------------------------------------------------------------------------------
# 跨平台兼容函数
# 某些 Android 系统使用 toybox 替代 busybox，需要检测并使用正确的命令
# ------------------------------------------------------------------------------
portable_date() {
  if [ -x /system/bin/toybox ]; then
    /system/bin/toybox date "$@"
  else
    date "$@"
  fi
}

portable_sleep() {
  if [ -x /system/bin/toybox ]; then
    /system/bin/toybox sleep "$@"
  else
    sleep "$@"
  fi
}

# ------------------------------------------------------------------------------
# 统一运行时状态 (adgyaml)
# 读写实现集中在 system/bin/aghstate,旧版散落的小文件在首次运行时自动并入。
# ------------------------------------------------------------------------------
# Do not race a package replacement, including a framework soft restart.
handoff_active() {
  local owner
  [ -f "$DATA_DIR/work/bridge.installing" ] || return 1
  owner=$(cat "$DATA_DIR/work/bridge.installing" 2>/dev/null)
  case "$owner" in ''|0*|1|*[!0-9]*) return 1 ;; esac
  kill -0 "$owner" 2>/dev/null
}
handoff_active && exit 0
# Hold one supervisor per boot. Do not inherit this fd in long-lived children.
module_present() {
  [ -x "$CTL" ] && [ -x "$BRIDGE" ] && [ -x "$AGH_BIN" ] &&
    [ ! -e "$MODDIR/.agh-uninstalling" ] && [ ! -e "$MODDIR/remove" ] &&
    [ ! -e /data/adb/modules/adguardhome/.agh-uninstalling ] &&
    [ ! -e /data/adb/modules/adguardhome/remove ]
}
[ -f "$CTL" ] && [ -f "$BRIDGE" ] && [ -f "$AGH_BIN" ] || exit 1
[ ! -e "$MODDIR/.agh-uninstalling" ] && [ ! -e "$MODDIR/remove" ] || exit 0
mkdir -p "$DATA_DIR/work" || exit 1
if command -v flock >/dev/null 2>&1; then
  exec 8>>"$DATA_DIR/work/supervisor.lock" || exit 1
  lock_try=0
  while ! flock -n 0 <&8; do
    owner=$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)
    case "$owner" in ''|*[!0-9]*|0|1) owner= ;; esac
    if [ -n "$owner" ] && [ "$owner" != "$$" ] && [ -r "/proc/$owner/cmdline" ] &&
       tr '\000' ' ' < "/proc/$owner/cmdline" 2>/dev/null | grep -q 'service\.sh'; then
      exit 0
    fi
    lock_try=$((lock_try + 1))
    [ "$lock_try" -ge 15 ] && exit 0
    portable_sleep 0.2
  done
else
  owner=$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)
  case "$owner" in ''|*[!0-9]*|0|1) ;; *)
    if [ -r "/proc/$owner/cmdline" ] && tr '\000' '\n' < "/proc/$owner/cmdline" | grep -Fxq "$0"; then exit 0; fi ;;
  esac
fi
handoff_active && exit 0
# setsid separates the terminal, but Android can still reclaim all processes
# in the installer's app cgroup. Move only this supervisor before it forks.
detach_installer_group() {
  local id controllers path target
  while IFS=: read -r id controllers path; do
    case "$path" in */uid_[0-9]*|*/pid_[0-9]*) ;; *) continue ;; esac
    case "$id:$controllers" in
      0:) target=/sys/fs/cgroup/cgroup.procs ;;
      *:memory) target=/dev/memcg/apps/cgroup.procs
        [ -e "$target" ] || target=/dev/memcg/cgroup.procs ;;
      *:freezer) target=/dev/freezer/cgroup.procs ;;
      *) continue ;;
    esac
    if ! printf '%s\n' "$$" > "$target"; then
      echo "cannot move supervisor $$ from $path to $target" >&2
    fi
  done < "/proc/$$/cgroup"
}
# End installer group handling
if [ "$MODDIR" = "$DATA_DIR/work/live" ]; then
  detach_installer_group 2>> "$DATA_DIR/logs/install.log"
fi
echo "$$" > "$DATA_DIR/work/supervisor.pid" || exit 1
. "$AGH_STATE_LIB" 2>/dev/null || exit 1
state_init >/dev/null 2>&1 || :
if [ -x "$BOX_CTL" ]; then
  sh "$MODDIR/system/bin/aghtun" "$BOX_DIR" "$DATA_DIR" ||
    echo "Proxy profile migration failed; original configuration retained" >> "$DATA_DIR/logs/service.log"
fi
# 状态文件由 aghstate 串行写入，避免删除并发写入的临时文件。

# ------------------------------------------------------------------------------
# 初始化目录结构和权限
# 创建必要的数据目录，并设置严格的安全权限（仅 root 可访问）
# ------------------------------------------------------------------------------
if [ "$MODDIR" != "$DATA_DIR/work/live" ]; then
  rm -rf "$DATA_DIR/work/live" "$DATA_DIR/work/live.new" 2>/dev/null || :
fi
mkdir -p "$DATA_DIR" "$DATA_DIR/work" "$DATA_DIR/work/data/filters" "$DATA_DIR/logs"
chmod 700 "$DATA_DIR" "$DATA_DIR/work" "$DATA_DIR/work/data" "$DATA_DIR/work/data/filters"
chmod 755 "$AGH_BIN" "$CTL" "$BRIDGE" "$PROXY_CTL" "$MODDIR/system/bin/aghappclean"

# ==============================================================================
# 日志管理函数
# ==============================================================================

# ------------------------------------------------------------------------------
# trim_log_file - 裁剪单个日志文件
# 参数：$1 = 日志文件路径
# 功能：当日志文件超过 LOG_MAX_BYTES 时，只保留末尾 LOG_KEEP_BYTES 的内容
#       防止日志文件无限增长占用存储空间
# ------------------------------------------------------------------------------
trim_log_file() {
  local file=$1 size temp
  [ -f "$file" ] || return 0                                    # 文件不存在则跳过
  size=$(wc -c < "$file" 2>/dev/null) || return 0               # 获取文件大小
  case "$size" in
    ''|*[!0-9]*) return 0 ;;                                    # 大小无效则跳过
  esac
  [ "$size" -le "$LOG_MAX_BYTES" ] && return 0                  # 未超过限制则跳过
  temp=$file.trim.$$
  if tail -c "$LOG_KEEP_BYTES" "$file" > "$temp" 2>/dev/null; then
    # 使用 mv -f 做原子替换，避免 cat 写到一半被 SIGTERM / 系统重启打断，
    # 否则日志会从关键截断点开始丢失,而那通常正是事后诊断需要的现场。
    mv -f "$temp" "$file"
  else
    rm -f "$temp"
  fi
}

# ------------------------------------------------------------------------------
# trim_logs - 裁剪所有日志文件
# 功能：遍历日志目录，对每个 .log 文件执行裁剪
# ------------------------------------------------------------------------------
trim_logs() {
  local file
  for file in "$DATA_DIR"/logs/*.log; do
    trim_log_file "$file"
  done
}

# ------------------------------------------------------------------------------
# seconds_until_midnight - 计算距离午夜的秒数
# 返回：距离下一个午夜的秒数，用于定时执行日志维护
# ------------------------------------------------------------------------------
seconds_until_midnight() {
  local now hour minute second
  now=$(portable_date '+%H %M %S') || return 1
  set -- $now
  hour=${1#0}                                                   # 去除前导零
  minute=${2#0}
  second=${3#0}
  [ -n "$hour" ] || hour=0
  [ -n "$minute" ] || minute=0
  [ -n "$second" ] || second=0
  echo $((86400 - hour * 3600 - minute * 60 - second))
}

# ------------------------------------------------------------------------------
# maintain_logs - 日志维护主循环（子进程运行）
# 功能：在午夜时分执行日志裁剪，防止日志文件过大
#       通过后台运行，避免阻塞主监督循环
# ------------------------------------------------------------------------------
maintain_logs() {
  local delay sleeper
  trap '[ -n "$sleeper" ] && kill "$sleeper" 2>/dev/null; exit 0' HUP INT TERM
  while :; do
    delay=$(seconds_until_midnight) || delay=86400               # 计算等待时间
    portable_sleep "$delay" &                                    # 后台休眠等待午夜
    sleeper=$!
    wait "$sleeper" || exit 0                                    # 等待休眠结束或被中断
    sleeper=
    trim_logs                                                    # 执行日志裁剪
    portable_sleep 1                                             # 避免在同一午夜重复执行
  done
}

# ==============================================================================
# 代理状态监控函数
# ==============================================================================

# ------------------------------------------------------------------------------
# watch_proxy_state - 监控代理运行状态（子进程运行）
# 功能：每 3 秒检查一次代理状态，当检测到代理网络变化时重新安装 DNS 规则
#       这确保了代理启动/停止时 DNS 接管能正确更新
# ------------------------------------------------------------------------------
watch_proxy_state() {
  local result
  trap 'exit 0' HUP INT TERM
  while module_present; do
    if [ ! -x "$BOX_CTL" ] || [ ! -f "$DATA_DIR/proxy/run/desired" ]; then
      result=$("$PROXY_CTL" watch 2>/dev/null) || result=
      case "$result" in
        "active detected="*)
          # VPN 网络出现或消失会改变 Android 的活动 netId
          # 在代理配置事务释放锁后立即重新安装拦截规则并重新绑定 DNSResolver
          "$CTL" rules >> "$DATA_DIR/logs/service.log" 2>&1 || \
            echo "$(portable_date '+%Y-%m-%d %H:%M:%S') resolver refresh after proxy transition failed" >> "$DATA_DIR/logs/service.log"
          ;;
      esac
    fi
    portable_sleep 3
  done
}

# ==============================================================================
# 主脚本初始化
# ==============================================================================

# 启动时裁剪一次日志
trim_logs

# 记录监督器启动
echo "$(portable_date '+%Y-%m-%d %H:%M:%S') service supervisor started" >> "$DATA_DIR/logs/service.log"

# ==============================================================================
# 控制桥管理函数
# ==============================================================================

# ------------------------------------------------------------------------------
# Control bridge watchdog. Never use a saved PID alone to select a kill target.
bridge_ticks=0
bridge_backoff=0
bridge_failures=0
bridge_log() {
  echo "$(portable_date '+%Y-%m-%d %H:%M:%S') $*" >> "$DATA_DIR/logs/bridge.log"
}
bridge_owned() {
  local comm
  case "$1" in ''|0*|1|*[!0-9]*) return 1 ;; esac
  [ "/proc/$1/exe" -ef "$BRIDGE" ] || return 1
  [ -r "/proc/$1/comm" ] || return 1
  read -r comm < "/proc/$1/comm" 2>/dev/null && [ "$comm" = aghbridge ]
}
bridge_is_stale() {
  local comm exe
  case "$1" in ''|0*|1|*[!0-9]*) return 1 ;; esac
  [ -r "/proc/$1/comm" ] || return 1
  read -r comm < "/proc/$1/comm" 2>/dev/null || return 1
  [ "$comm" = aghbridge ] || return 1
  exe=$(readlink "/proc/$1/exe" 2>/dev/null) || exe=
  case "$exe" in
    "$BRIDGE"|"$BRIDGE (deleted)"|/data/adb/modules/adguardhome/system/bin/aghbridge|"/data/adb/modules/adguardhome/system/bin/aghbridge (deleted)"|"$DATA_DIR/work/live/system/bin/aghbridge"|"$DATA_DIR/work/live/system/bin/aghbridge (deleted)") return 0 ;;
    *) return 1 ;;
  esac
}
stop_stale_bridge() {
  local pid=$1 i=0
  bridge_is_stale "$pid" || return 1
  bridge_log "terminating stale bridge pid=$pid before starting current bridge"
  kill "$pid" 2>/dev/null || :
  while [ "$i" -lt 15 ]; do
    kill -0 "$pid" 2>/dev/null || return 0
    portable_sleep 0.2
    i=$((i + 1))
  done
  if bridge_is_stale "$pid"; then
    bridge_log "stale bridge pid=$pid did not exit; sending SIGKILL"
    kill -9 "$pid" 2>/dev/null || :
    portable_sleep 0.2
  fi
  ! kill -0 "$pid" 2>/dev/null
}
bridge_probe() {
  local live
  live=$("$BRIDGE" --probe 8>&- 2>/dev/null) || return 1
  if bridge_owned "$live"; then
    if [ "$live" != "$1" ]; then
      state_set bridge_pid "$live" || return 1
      bridge_log "recovered listener pid=$live"
    fi
    bridge_ticks=5
    bridge_failures=0
    bridge_backoff=0
    return 0
  fi
  if bridge_is_stale "$live"; then
    stop_stale_bridge "$live"
  fi
  return 1
}
stop_bridge() {
  local pid
  pid=$(state_get bridge_pid 2>/dev/null)
  if bridge_owned "$pid"; then
    bridge_log "stopping listener pid=$pid"
    kill "$pid" 2>/dev/null || :
  fi
  state_set bridge_pid 0
}
start_bridge() {
  local pid child
  handoff_active && return 0
  if [ "$bridge_backoff" -gt 0 ]; then
    bridge_backoff=$((bridge_backoff-1))
    return 0
  fi
  pid=$(state_get bridge_pid 2>/dev/null)
  if bridge_owned "$pid"; then
    if [ "$bridge_ticks" -gt 0 ]; then
      bridge_ticks=$((bridge_ticks-1))
      return 0
    fi
    bridge_probe "$pid" && return 0
    bridge_log "listener pid=$pid did not answer; confirming"
    portable_sleep 1
    bridge_probe "$pid" && return 0
    # Recheck both ownership and module lifecycle before intervening.
    module_present || return 1
    if bridge_owned "$pid"; then
      bridge_log "listener pid=$pid unresponsive; restarting bridge only"
      kill "$pid" 2>/dev/null || :
      portable_sleep 1
      if bridge_owned "$pid"; then
        kill -9 "$pid" 2>/dev/null || :
        portable_sleep 1
      fi
    fi
  else
    # Stale PID, supervisor restart or an older bridge left running after a module update.
    bridge_probe "$pid" && return 0
    if bridge_is_stale "$pid"; then
      stop_stale_bridge "$pid"
    fi
    bridge_log "listener missing or stale pid=$pid"
  fi
  module_present || return 1
  handoff_active && return 0
  AGH_CTL="${CTL:-${AGH_CTL:-}}" AGH_MODDIR="${MODDIR:-${AGH_MODDIR:-}}" "$BRIDGE" 8>&- >> "$DATA_DIR/logs/bridge.log" 2>&1 &
  child=$!
  state_set bridge_pid "$child" || bridge_log "cannot persist pid=$child"
  portable_sleep 0.5
  bridge_probe "$(state_get bridge_pid 2>/dev/null)" && return 0
  portable_sleep 1
  bridge_probe "$(state_get bridge_pid 2>/dev/null)" && return 0
  bridge_ticks=0
  [ "$bridge_failures" -ge 4 ] || bridge_failures=$((bridge_failures+1))
  bridge_backoff=$(( (1 << (bridge_failures-1)) - 1 ))
  bridge_log "startup probe failed pid=$child failures=$bridge_failures"
  return 1
}

# ==============================================================================
# 退出清理函数
# ==============================================================================

# ------------------------------------------------------------------------------
# cleanup_on_exit - 监督器退出时的清理处理
# 功能：停止所有子进程，停止 AdGuard Home 服务，记录退出日志
# 触发条件：收到 HUP、INT、TERM 信号
# ------------------------------------------------------------------------------
cleanup_on_exit() {
  trap - HUP INT TERM                                            # 清除信号处理
  [ -n "$LOG_MAINT_PID" ] && kill "$LOG_MAINT_PID" 2>/dev/null  # 停止日志维护子进程
  [ -n "$PROXY_WATCH_PID" ] && kill "$PROXY_WATCH_PID" 2>/dev/null  # 停止代理监控子进程
  module_present || exit 0
  [ -x "$BOX_CTL" ] && "$BOX_CTL" stop >> "$DATA_DIR/logs/service.log" 2>&1
  stop_bridge                                                    # 停止控制桥
  "$CTL" stop >> "$DATA_DIR/logs/service.log" 2>&1               # 停止 AdGuard Home 服务
  echo "$(portable_date '+%Y-%m-%d %H:%M:%S') service supervisor stopped" >> "$DATA_DIR/logs/service.log"
  exit 0
}

handoff_on_usr1() {
  trap - HUP INT TERM USR1
  [ -n "$LOG_MAINT_PID" ] && kill "$LOG_MAINT_PID" 2>/dev/null
  [ -n "$PROXY_WATCH_PID" ] && kill "$PROXY_WATCH_PID" 2>/dev/null
  echo "$(portable_date '+%Y-%m-%d %H:%M:%S') service supervisor handed off to updated module" >> "$DATA_DIR/logs/service.log"
  exit 0
}

# 注册退出清理函数
trap cleanup_on_exit HUP INT TERM
trap handoff_on_usr1 USR1

# ==============================================================================
# 启动后台子进程
# ==============================================================================

# 启动日志维护子进程（每天午夜裁剪日志）
maintain_logs 8>&- &
LOG_MAINT_PID=$!

# 启动代理状态监控子进程（每 3 秒检查代理状态）
watch_proxy_state 8>&- &
PROXY_WATCH_PID=$!

# 启动控制桥
start_bridge || echo "$(portable_date '+%Y-%m-%d %H:%M:%S') control bridge failed to start" >> "$DATA_DIR/logs/service.log"

# ==============================================================================
# Stop retrying when the module is being removed, without touching network
# settings owned by uninstall.sh or a replacement supervisor.
guard_supervisor() {
  if ! module_present || [ "$(cat "$DATA_DIR/work/supervisor.pid" 2>/dev/null)" != "$$" ]; then
    [ -z "$LOG_MAINT_PID" ] || kill "$LOG_MAINT_PID" 2>/dev/null
    [ -z "$PROXY_WATCH_PID" ] || kill "$PROXY_WATCH_PID" 2>/dev/null
    exit 0
  fi
}

# 等待系统启动完成
# Android 系统启动完成后，sys.boot_completed 属性会设置为 "1"
# 在此之前不启动服务，避免依赖未就绪的系统服务
# ==============================================================================
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  guard_supervisor
  portable_sleep 2
done

# ------------------------------------------------------------------------------
# 处理手动禁用状态
# 用户通过管理器 App 点击"停止"会创建 DISABLED_FILE
# 重启后自动清除禁用状态，确保模块按承诺自动启动
# ------------------------------------------------------------------------------
boot_id=$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)
disabled_id=$(state_get disabled_boot_id 2>/dev/null)
if [ -n "$disabled_id" ] && [ "$disabled_id" != "$boot_id" ]; then
  state_set disabled_boot_id ''
fi

# 如用户启用了内置代理开机自启，等待 AdGuard Home 初步就绪后再拉起代理实现 DNS 协同。
if [ "$MODDIR" != "$DATA_DIR/work/live" ] && [ -x "$BOX_CTL" ]; then
  ( portable_sleep 6; "$BOX_CTL" boot-start >> "$DATA_DIR/logs/service.log" 2>&1 ) 8>&- &
fi

# ==============================================================================
# 主监督循环
# ==============================================================================
# 功能：持续监控 AdGuard Home 服务状态，实现：
#   - 服务崩溃后的自动恢复（指数退避重试）
#   - 手动停止状态的处理
#   - 周期性网络同步（每 10 秒）
#   - 控制桥状态维护
#
# 状态转换逻辑：
#   - DISABLED_FILE 存在 → 执行清理，等待用户重新启用
#   - 服务未运行 → 执行 cleanup + start 序列
#   - 服务运行中 → 执行周期性 sync
# ==============================================================================

service_running() {
  case "$("$CTL" status 2>/dev/null)" in
    running|'running (iptables fallback)') return 0 ;;
    *) return 1 ;;
  esac
}

manual_cleaned=0           # 是否已执行手动停止的清理
failures=0                 # 连续启动失败次数（用于指数退避）
sync_ticks=0               # 同步计数器（每 2 个 tick 执行一次 sync）

while :; do
  guard_supervisor
  # 确保控制桥始终运行
  start_bridge || echo "$(portable_date '+%Y-%m-%d %H:%M:%S') control bridge restart failed" >> "$DATA_DIR/logs/service.log"

  if [ -n "$(state_get disabled_boot_id 2>/dev/null)" ]; then
    # ----------------------------------------------------------------
    # 状态 1：用户手动停止了过滤
    # 执行一次清理后等待用户重新启用
    # ----------------------------------------------------------------
    if [ "$manual_cleaned" != "1" ] && module_present; then
      "$CTL" cleanup >> "$DATA_DIR/logs/service.log" 2>&1
      manual_cleaned=1
    fi
    failures=0
    sync_ticks=$((sync_ticks + 1))
    if [ "$sync_ticks" -ge 2 ]; then
      [ -x "$BOX_CTL" ] && [ -f "$DATA_DIR/proxy/run/desired" ] && "$BOX_CTL" sync >> "$DATA_DIR/logs/service.log" 2>&1
      sync_ticks=0
    fi

  elif ! service_running; then
    # ----------------------------------------------------------------
    # 状态 2：服务未运行（可能是崩溃或首次启动）
    # 执行 cleanup + start 序列尝试恢复
    # ----------------------------------------------------------------
    manual_cleaned=0
    sync_ticks=0

    guard_supervisor
    if "$CTL" supervisor-start >> "$DATA_DIR/logs/service.log" 2>&1 && service_running; then
      failures=0                                               # 启动成功，重置失败计数
    else
      # 启动失败，使用指数退避策略避免高频重试
      failures=$((failures + 1))
      case "$failures" in
        1) retry_delay=5 ;;                                    # 第 1 次失败：等待 5 秒
        2) retry_delay=10 ;;                                   # 第 2 次失败：等待 10 秒
        3) retry_delay=20 ;;                                   # 第 3 次失败：等待 20 秒
        *) retry_delay=60 ;;                                   # 后续失败：等待 60 秒
      esac
      echo "$(portable_date '+%Y-%m-%d %H:%M:%S') start failed; retrying in ${retry_delay}s" >> "$DATA_DIR/logs/service.log"
      while [ "$retry_delay" -gt 0 ]; do
        portable_sleep 5
        guard_supervisor
        retry_delay=$((retry_delay - 5))
      done
      continue                                                 # 跳过后续的 sleep，立即重试
    fi

  else
    # ----------------------------------------------------------------
    # 状态 3：服务正常运行
    # 执行周期性同步（网络状态、DNS 接管、代理兼容）
    # ----------------------------------------------------------------
    manual_cleaned=0
    failures=0
    sync_ticks=$((sync_ticks + 1))

    # 每 2 个 tick（10 秒）执行一次同步
    if [ "$sync_ticks" -ge 2 ]; then
      # 同步操作包括：
      #   - 检测网络变化并更新 DNS 接管
      #   - 同步 IPv6 DNS 回退规则
      #   - 更新代理兼容配置
      #   - 启动/维护系统策略清理器
      guard_supervisor
      "$CTL" sync >> "$DATA_DIR/logs/service.log" 2>&1
      sync_ticks=0
    fi
  fi

  # 主循环休眠 5 秒
  portable_sleep 5
done
