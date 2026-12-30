#!/system/bin/sh
# ==============================================================================
# post-fs-data: 一加13 全场景杜比 + 扬声器精校 v4.1-cos16.4 (NoMount 2.4+)
# 在 NoMount 加载模块文件之前运行，决定本次开机是否放行并重设全部 SELinux 标签。
# ==============================================================================
M="${0%/*}"
. "$M/common.sh"
R="$M/.runtime"
mkdir -p "$R"
exec > "$R/post-fs-data.log" 2>&1
rm -f "$R/refuse" "$R/refuse.boot"

# Independent of Dolby readiness. One failed optional feature cannot skip the other.
for feature in lhdc salt; do
    "$BB" timeout 3 /system/bin/sh "$M/merge/compat.sh" "$feature" > "$R/$feature.log" 2>&1 ||
        echo "WARN $feature failed or timed out ($?)"
done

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
if [ "$(cat "$M/backend" 2>/dev/null)" != nomount ] || ! meta_ready; then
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

# 仅给系统进程注册静态库，游戏需要的两个路径另行处理。
touch "$M/skip_mount" || exit 1
tab=$(printf '\t')
bad=0
set --
while IFS="$tab" read -r source target size label; do
    # KernelSU can move system/odm to odm and leave a relative symlink.
    real=$(readlink -f "$M/$source")
    case "$real" in "$M/$source"|"$M$target") ;; *) bad=$((bad+1)); continue ;; esac
    chcon "$label" "$real" || bad=$((bad+1))
    set -- "$@" "$target" "$real"
done < "$M/files.tsv"
if [ "$#" != 128 ] || [ "$bad" != 0 ] ||
   ! "$BB" timeout 3 "$NM_DIR/bin/nm" rule add --uid-range 0-9999 "$@"; then
    echo "静态规则注册失败 files=$(($#/2)) labels=$bad" > "$R/refuse"
    boot_id > "$R/refuse.boot"
    exit 1
fi
echo "LOAD label_failures=$bad"
/system/bin/sh "$M/atmosgame.sh" | tail -n 1
exit 0
