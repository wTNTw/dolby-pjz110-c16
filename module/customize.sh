#!/system/bin/sh
# ==============================================================================
# 一加13 全场景杜比 + 扬声器精校 v4.1 一体化安装脚本（KernelSU + NoMount）
# ==============================================================================
SKIPUNZIP=0
tab=$(printf '\t')
M="$MODPATH"
. "$MODPATH/common.sh"

ui_print " "
ui_print "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
ui_print "  一加13 全场景杜比 + 扬声器精校 · v4.1-cos16.4"
ui_print "  作者：600斤的立子 · All-in-One NoMount"
ui_print "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
ui_print " "

# 1. 环境与设备前置校验
if [ "$APATCH" = true ]; then
  ui_print "  APatch 缺少本包依赖的 KernelSU initrc 早期服务注册接口"
  abort "APatch 暂不支持，Magic Mount RS 仅负责挂载。卸载旧版无法解决此问题"
fi
[ "$KSU" = true ] || abort '需要提供 ksud initrc 的 KernelSU / SukiSU，单独更换元模块无效'
/data/adb/ksud initrc --help >/dev/null 2>&1 || abort '当前 KernelSU 版本不支持 initrc'
[ -x "$BB" ] || abort '缺少 KernelSU busybox'
[ "$(getprop ro.product.model)" = PJZ110 ] || abort '只支持一加 13（PJZ110）'
[ "$(getprop ro.build.version.sdk)" = 36 ] || abort '只支持 Android 16 (SDK 36)'
[ "$(getprop ro.build.fingerprint)" = 'OnePlus/PJZ110/OP5D0DL1:16/BP2A.250605.015/V.3205195-ced00f-d0523d:user/release-keys' ] || abort '只适配 PJZ110_16.0.10.501(CN01)'
[ -d /metadata ] || abort '缺少 /metadata 分区'

# 冲突模块检测（独立版杜比模块会导致同名 initrc 服务或卸载脚本冲突，即便已标记待卸载也必须先重启）
if [ -d "/data/adb/modules/$OLD_DOLBY_ID" ] || [ -d "/data/adb/modules_update/$OLD_DOLBY_ID" ]; then
  ui_print "  ✗ 检测到已安装独立杜比模块 ($OLD_DOLBY_ID)"
  ui_print "  → 本版已完整内置杜比全栈且移除第三方 App，无需重复安装"
  ui_print "  → 请先在 KernelSU 中卸载 dolby_pjz110_fix 并重启，再刷入本模块"
  abort "! 请先卸载 $OLD_DOLBY_ID 并重启"
fi
[ ! -d "/data/adb/modules/$OLD_ID" ] || abort "请先卸载旧杜比模块 ($OLD_ID) 并重启"
[ ! -d "/data/adb/modules/$TEST_ID" ] || abort "请先卸载测试版 ($TEST_ID) 并重启"

backend=$(meta_detect) || abort "需要启用 NoMount 2.4.0+ 并确认驱动可用"
[ "$backend" = nomount ] || abort "ColorOS 16 版只支持 NoMount"
echo "$backend" > "$M/backend" || abort "无法保存元模块状态"

if [ ! -f "$MODPATH/spk-eq.dex" ] || [ ! -f "$MODPATH/bin/spkeq" ] || { [ ! -f "$MODPATH/system/odm/lib64/soundfx/libspkeqaidl.so" ] && [ ! -f "$MODPATH/odm/lib64/soundfx/libspkeqaidl.so" ]; }; then
  abort "! 安装包不完整，已终止刷入"
fi

for f in spkeq-btbridge.dex merge/compat.sh merge/salt.awk merge/compat.conf merge/btcodec.sh; do
  [ -s "$M/$f" ] || abort "缺少合并组件：$f"
done

# Missing or truncated manifests must fail before any preinit or config writes.
awk -F "$tab" 'NF!=4 || $1!="system"$2 || $3!~/^[0-9]+$/ || seen[$2]++ {bad=1}
    END{exit (bad || NR!=64)}' "$M/files.tsv" || abort "载荷清单缺失或损坏"
awk -F "$tab" 'NF!=5 || length($3)!=64 || length($4)!=64 || seen[$2]++ {bad=1}
    END{exit (bad || NR!=2)}' "$M/early/vintf.tsv" || abort "VINTF 清单缺失或损坏"

sha() { set -- $(sha256sum "$1" 2>/dev/null); echo "$1"; }

# 2. 检查 system_ext/lib64 同名库冲突
prev="/data/adb/modules/$ID"
old_backend=
if [ -f "$prev/module.prop" ] && grep -qx "id=$ID" "$prev/module.prop"; then
  [ ! -e "$prev/remove" ] || abort "旧版已标记卸载，请先在管理器撤销卸载再覆盖"
  old_backend=$(cat "$prev/backend" 2>/dev/null)
  if [ -z "$old_backend" ] && [ ! -e "$prev/backend" ] &&
      grep -q '^version=v4[.]0[.][0-9][0-9]*$' "$prev/module.prop"; then
    old_backend=nomount
  fi
  ui_print "  检测到同 ID 旧版，正在核验覆盖安装条件"
fi

# Only trust an exact entry in the installed manifest and an identical live file.
old_payload() {
  local path real
  [ -n "$old_backend" ] && [ "$old_backend" = "$backend" ] || return 1
  [ -f "$prev/files.tsv" ] && [ ! -L "$prev/files.tsv" ] || return 1
  awk -v s="$1" -v t="$2" '$1==s && $2==t {found=1} END{exit !found}' "$prev/files.tsv" || return 1
  for path in "$prev/$1" "$prev$2"; do
    [ -f "$path" ] && [ ! -L "$path" ] || continue
    real=$(readlink -f "$path") || continue
    case "$real" in "$prev/$1"|"$prev$2") cmp -s "$path" "$2" && return 0 ;; esac
  done
  return 1
}
rules=$("$BB" timeout 3 "$NM_DIR/bin/nm" rule list 2>/dev/null) || abort '无法查询 NoMount 规则'
reused=0
while IFS="$tab" read -r source target size label; do
  [ -f "$MODPATH/$source" ] && [ "$(stat -c %s "$MODPATH/$source")" = "$size" ] || abort "载荷与开机清单不一致：$source"
  owner=$(printf '%s\n' "$rules" | awk -v t="$target" '$1==t && $2=="->" {print $3}')
  case "$owner" in
    "$prev/$source"|"$prev$target"|"") ;;
    *) abort "其他 NoMount 规则占用：$target" ;;
  esac
  case "$target" in /system_ext/lib64/*/*) continue ;; /system_ext/lib64/*) ;; *) continue ;; esac
  [ -e "$target" ] || continue
  old_payload "$source" "$target" || abort "同名库无法核实为本模块旧版：$target，请提供安装日志与元模块版本"
  reused=$((reused+1))
done < "$MODPATH/files.tsv"

[ "$reused" = 0 ] || ui_print "  已核实 $reused 个旧版同名库，允许覆盖"

# 3. 校验 VINTF 清单与 audio_effects_config.xml
while IFS="$tab" read -r source target stock ours label; do
  now=$(sha "$target")
  [ "$now" = "$stock" ] || [ "$now" = "$ours" ] || abort "系统清单与适配版本不同：$target"
  [ "$(sha "$MODPATH/early/$source")" = "$ours" ] || abort "安装包清单校验失败：$source"
done < "$MODPATH/early/vintf.tsv"

# 安装不应抹掉未知第三方音效或厂商原有解码器。仅接受原厂或上次安装的内容。
. "$M/stock.conf"
check_config() {
  local target="$1" expected="$2" current
  current=$(sha "$target")
  [ "$current" = "$expected" ] && return 0
  old_payload "system$target" "$target" && return 0
  abort "系统配置与适配版本不同：$target"
}
check_config /odm/etc/audio_effects_config.xml "$EFFECTS_STOCK"
check_config /vendor/etc/media_codecs_vendor_audio.xml "$CODECS_STOCK"
ui_print "  ✓ ColorOS 16、NoMount 2.4+、双清单和音频配置校验通过"

# 保留用户此前切换的系统空间音频渲染器偏好（oplus.xml 与 dolby.xml 字节数一致，不影响 gate.sh）
old_xml="$prev/system/odm/etc/audio_effects_config.xml"
[ -f "$old_xml" ] || old_xml="$prev/odm/etc/audio_effects_config.xml"
if [ -f "$old_xml" ] && grep -qF "libOplusSpatializerAidl_DKY.so" "$old_xml" \
   && [ -f "$MODPATH/bin/oplus.xml" ]; then
  cp -f "$MODPATH/bin/oplus.xml" "$MODPATH/system/odm/etc/audio_effects_config.xml" || abort "恢复渲染器失败"
  ui_print "  ✓ 已保留原厂系统空间音频渲染器偏好"
fi

# 4. 设置权限与 SELinux 标签
set_perm_recursive "$MODPATH" 0 0 0755 0644
while IFS="$tab" read -r source mode label; do
  set_perm "$MODPATH/$source" 0 0 "$mode" "$label"
done < "$MODPATH/labels.tsv"
for f in "$MODPATH"/*.sh "$MODPATH"/early/*.sh "$MODPATH"/merge/*.sh "$MODPATH/bin/spkeq" "$MODPATH/bin/spatial-response" "$MODPATH/atmosprobe"; do
  [ -f "$f" ] && set_perm "$f" 0 0 0755
done

# initrc 先展开为真实路径，再写入早期目录；不得留下未渲染的模板。

# 5. 安装 preinit 早期检查与开机守护（先在临时目录校验完整再切入，避免中途失败破坏线上 preinit）
P=$(pick_preinit_dir)
[ ! -L "$P" ] || abort '早期目录是符号链接，已停止'
echo "$P" > "$MODPATH/preinit-path" || abort "写入早期路径失败"
sed -i "s|@PREINIT@|$P|g" "$MODPATH/initrc/dolby.rc" || abort '写入启动配置失败'
grep -q '@PREINIT@' "$MODPATH/initrc/dolby.rc" && abort '启动配置不完整'
for script in early gate; do
  grep -qF "/system/bin/sh $P/$script.sh" "$MODPATH/initrc/dolby.rc" || abort '早期启动路径错误'
done
P_STAGE="${P}.new.$$"
rm -rf "$P_STAGE"
mkdir -p "$P_STAGE" || abort '无法创建早期暂存目录'
cp -R "$MODPATH/early/." "$P_STAGE/" && cp "$MODPATH/files.tsv" "$P_STAGE/files.tsv" || { rm -rf "$P_STAGE"; abort '复制早期文件失败'; }
{
  echo "WANT_MODEL='$(getprop ro.product.model)'"
  echo "WANT_SDK='$(getprop ro.build.version.sdk)'"
  echo "WANT_FINGERPRINT='$(getprop ro.build.fingerprint)'"
} > "$P_STAGE/build.conf" || { rm -rf "$P_STAGE"; abort '无法记录系统版本'; }
chown -R 0:0 "$P_STAGE"
chmod 0755 "$P_STAGE" "$P_STAGE"/*.sh
sync
while IFS="$tab" read -r source target stock ours label; do
  [ "$(sha "$P_STAGE/$source")" = "$ours" ] || { rm -rf "$P_STAGE"; abort "早期文件写入不完整：$source"; }
done < "$P_STAGE/vintf.tsv"
for f in early.sh gate.sh; do
  cmp -s "$MODPATH/early/$f" "$P_STAGE/$f" || { rm -rf "$P_STAGE"; abort "早期文件写入不完整：$f"; }
done
cmp -s "$MODPATH/files.tsv" "$P_STAGE/files.tsv" || { rm -rf "$P_STAGE"; abort '早期文件写入不完整：files.tsv'; }
mkdir -p "$P" || { rm -rf "$P_STAGE"; abort '无法创建早期目录'; }
cp -R "$P_STAGE/." "$P/" || { rm -rf "$P_STAGE"; abort '切入早期目录失败'; }
chown -R 0:0 "$P"
chmod 0755 "$P" "$P"/*.sh
rm -rf "$P_STAGE"
rm -f "$P/blocked" "$P/boot_try" "$P/rebooted" "$P/skip"
sync
ui_print "  ✓ 开机早期校验 (early/gate) 与 initrc 服务就绪"

# 6. 初始化持久化配置（完整保留用户旧设置）
CONF_DIR=/data/adb/spk-eq
mkdir -p "$CONF_DIR"
if [ ! -e "$CONF_DIR/compat.conf" ] && [ ! -L "$CONF_DIR/compat.conf" ]; then
  cp "$M/merge/compat.conf" "$CONF_DIR/compat.conf" && chmod 0644 "$CONF_DIR/compat.conf" ||
    ui_print "  ! 兼容配置初始化失败，将跳过 LHDC 与 SaltPlayer"
fi
for old in op13_lhdc_unlock SaltMusicEnhance; do
  if [ -d "/data/adb/modules/$old" ] && [ ! -e "/data/adb/modules/$old/disable" ]; then
    ui_print "  ! $old 仍启用：对应功能由旧模块负责，禁用旧模块并重启后接管"
  fi
done
rm -f "$CONF_DIR/native_boot_pending" "$CONF_DIR/native_disabled"

if [ ! -f "$CONF_DIR/dolby_stack.conf" ]; then
  cp -f "$MODPATH/dolby_default.conf" "$CONF_DIR/dolby_stack.conf"
  chmod 644 "$CONF_DIR/dolby_stack.conf"
  ui_print "  ✓ 已初始化杜比全栈配置（AC-4 7.1.4 / SADIE D2 / 游戏杜比官方路线）"
else
  ui_print "  ✓ 已保留现有杜比全栈配置"
fi

if [ ! -f "$CONF_DIR/engine.conf" ]; then
  cat > "$CONF_DIR/engine.conf" <<'EOF'
# 一加13 全场景杜比 + 扬声器精校 v4.1 引擎配置
engine_mode=auto
preset=k1_evo
drive=1
vbass=50
width=60
mbc=1
deesser=1
mbc_mode=standard
vol_adapt=1
asym=1
bal_port=0.0
bal_land=0.0
hpf_hz=115
frame_ms=20
pa_drive=0
smooth_custom=1
app_auto=1
notify_status=1
dolby_scene_auto=1
dolby_split_hp=0
dolby_per_bt=0
speaker_dap_guard=0
bt_auto_restore=1
bt_smart_abr=0
bass_trim=0.0
mid_trim=0.0
treble_trim=0.0
limiter=auto
hp_eq_on=0
hp_preset=hp_custom
music_recommend=0
music_keep_dolby=0
music_hp_mode=spatial
EOF
  ui_print "  ✓ 已初始化扬声器精校默认配置（K1 进化版 · 1.5ms 原生引擎）"
else
  ui_print "  ✓ 已保留现有扬声器配置、槽位与应用规则"
fi

if [ ! -f "$CONF_DIR/conf" ]; then
  cat > "$CONF_DIR/conf" <<'CONFEOF'
195:5.4:1.10:PK
380:1.8:1.15:PK
780:-1.6:1.60:PK
2150:2.0:1.35:PK
3050:-0.6:2.10:PK
4600:1.6:1.80:PK
8400:3.2:1.50:PK
12800:2.4:1.20:HS
CONFEOF
fi
[ -f "$CONF_DIR/mbc" ] || : > "$CONF_DIR/mbc"
[ -f "$CONF_DIR/limiter" ] || printf 'auto\n' > "$CONF_DIR/limiter"
for f in engine.conf conf mbc limiter dolby_stack.conf; do
  [ -f "$CONF_DIR/$f" ] && chmod 644 "$CONF_DIR/$f"
done

# 不让元模块把整个 system/ 目录全局挂载。
touch "$MODPATH/skip_mount" || abort '无法设置 skip_mount'
if [ -d "/data/adb/modules/$ID/.runtime" ]; then
  cp -a "/data/adb/modules/$ID/.runtime" "$MODPATH/"
fi
rm -f "$MODPATH/.runtime/player.off"

ui_print " "
ui_print "  ✦ v4.1-cos16.4 一体化安装完成！重启手机即可生效"
ui_print "  ✦ 杜比全栈 + 20段GEQ + GameDAP + AC-4/HRIR/游戏全景声均已集成至 WebUI"
ui_print "  ✦ 无需第三方杜比 App，开机失败一次自动安全回退原厂"
ui_print " "
