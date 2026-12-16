#!/system/bin/sh
# ==============================================================================
# post-fs-data: 一加13 全场景杜比 + 扬声器精校 v4.0 (NoMount 统一放行)
# 在 NoMount 加载模块文件之前运行，决定本次开机是否放行并重设全部 SELinux 标签。
# ==============================================================================
M="${0%/*}"
. "$M/common.sh"
R="$M/.runtime"
mkdir -p "$R"
exec > "$R/post-fs-data.log" 2>&1
rm -f "$R/refuse" "$R/refuse.boot"

P=$(preinit_dir)
if [ -n "$P" ] && [ -f "$P/blocked" ] && [ ! -e "$M/disable" ] && [ ! -e "$M/remove" ]; then
    if [ "$(cat "$P/blocked" 2>/dev/null)" = "模块已停用" ]; then
        rm -f "$P/blocked" "$P/rebooted" "$P/boot_try"
        sync
        echo "UNBLOCKED cleared stale disable block (effective next boot)"
    fi
fi
if ! is_active; then
    touch "$M/skip_mount"
    echo "SKIP $(cat "$P/skip" 2>/dev/null)"
    exit 0
fi

problem=
if ! meta_ready; then
    if [ "$(cat "$M/backend" 2>/dev/null)" = "nomount" ]; then
        problem=$(nomount_problem)
        [ -n "$problem" ] || problem="元模块身份或版本改变，请重新安装"
    else
        problem="元模块身份或版本改变，请重新安装"
    fi
fi
if [ -n "$problem" ]; then
    touch "$M/skip_mount"
    echo "$problem" > "$R/refuse"
    boot_id > "$R/refuse.boot"
    echo "REFUSE $problem"
    exit 0
fi

# 每次加载前按 files.tsv 重设 SELinux 标签（含 libspkeqaidl.so + 杜比全栈）
tab=$(printf '\t')
bad=0
active_backend=$(cat "$M/backend" 2>/dev/null)
while IFS="$tab" read -r source target size label; do
    case "$active_backend:$source" in
        overlayfs:*:system/odm/*|overlayfs:*:system/vendor/*|overlayfs:*:system/system_ext/*) source=${source#system/} ;;
    esac
    chcon "$label" "$M/$source" || bad=$((bad+1))
done < "$M/files.tsv"
if meta_static; then
    touch "$M/skip_mount" || exit 1
    case "$active_backend" in
      overlayfs:*) [ -f "$R/extra.tsv" ] && boot_id >"$R/staged.boot" || bad=1 ;;
      *) meta_stage || bad=1 ;;
    esac
    if [ "$bad" != 0 ]; then
        echo "载荷预处理失败" > "$R/refuse"
        boot_id > "$R/refuse.boot"
        exit 1
    fi
    rm "$M/skip_mount" || exit 1
    echo "STAGED $active_backend"
    exit 0
fi
rm -f "$M/skip_mount"
echo "LOAD label_failures=$bad"

# 游戏杜比全景声：系统 OpenSL ES / AudioFlinger 规则须在 zygote 启动前挂载
/system/bin/sh "$M/atmosgame.sh" | tail -n 1
exit 0
