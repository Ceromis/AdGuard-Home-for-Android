#!/system/bin/sh
# ==============================================================================
# AdGuard Home for Android - 模块安装脚本 (customize.sh)
# ==============================================================================
# 功能：Magisk/KernelSU 模块安装时执行，负责：
#   1. 验证设备架构（仅支持 arm64-v8a）
#   2. 备份系统 IFW（Intent Firewall）状态
#   3. 备份出厂用户规则
#   4. 备份私有 DNS 设置
#   5. 安装配套的 Android 管理器 App
#
# 执行时机：模块首次安装或升级时
# 执行环境：Magisk/KernelSU 的模块安装框架
# ==============================================================================

# ------------------------------------------------------------------------------
# 安装信息提示
# 在模块管理器界面显示安装进度和基本信息
# ------------------------------------------------------------------------------
ui_print "- Installing bundled ARM64 AdGuard Home"
ui_print "- Native Android app provides the management panel"
ui_print "- Local API default: http://127.0.0.1:3000 (configurable in the app)"
ui_print "- Default credentials: root / root"

# ==============================================================================
# 路径配置
# ==============================================================================
DATA_DIR=/data/adb/agh                                        # 数据持久化目录
IFW_DIR=/data/system/ifw                                      # Android Intent Firewall 目录
IFW_BACKUP=$DATA_DIR/ifw-backup                               # IFW 备份目录
FACTORY_RULES_BACKUP=$DATA_DIR/factory-user-rules.txt          # 出厂用户规则备份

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
      ;;
    *)
      # 只告警、保留 APK 供用户手动安装；绝不中止模块安装。
      echo "$(date '+%Y-%m-%d %H:%M:%S') companion app installation failed (non-fatal): $install_output" >> "$DATA_DIR/logs/install.log"
      ui_print "! Android app install failed; module core is still installed"
      ui_print "! Install system/etc/agh-dns-helper.apk manually later"
      ;;
  esac
fi

if [ -e "$DATA_DIR/AdGuardHome.yaml" ]; then
  ui_print "- Existing AdGuard Home configuration and data kept"
else
  ui_print "- The bundled default configuration will be created on first start"
fi
