# v4.1-cos16.3 三模块合并候选版

只适配 PJZ110_16.0.10.501(CN01)，SDK 36，KernelSU initrc + NoMount 2.4+。分支 `merge/spkeq-cos16` 基于 `spk-eq/cos16@da632aa`，不合入 `main`。参考包 `spkeq-merge-reference-20261230.tar.gz` SHA-256 为 `f16d8a87397851f841d966f3cf35ff1abea0c640a045f5ae063fcb7cd6f968ed`，其 162 条校验记录均已核对。设备日志、预展开 init 路径、已安装模块目录和 OEM XML 不作为构建载荷。

## 运行方式

安装器只在首次缺少配置时建立 `/data/adb/spk-eq/compat.conf`，升级保留原值。不执行旧配置脚本，不导入试验项。以下开关改后重启生效，缺失或不合法的开关按关闭处理：

```ini
unlock_lhdc_v3=1
unlock_lhdc_v5=1
salt_whitelist=1
```

- LHDC：校验系统指纹、型号、版本及原厂蓝牙 JNI/APK 后，按需用 `resetprop -n` 设置四个内存属性。V5 依赖两项基础能力，V3/V5 均关才会跳过基础项。不写持久化属性，不安装查看器 APK，不覆写 JNI，不包含 trial 或强制低延迟补丁。是否实际协商取决于耳机和系统。
- Salt：校验当前系统 XML、挂载空间及标签，仅为 `com.salt.music` 插入九项。原件 SHA-256 为 `a59613591cfde4c900b1c9486e8ae81a4780c939d91d5b2319ce9ca45853ea69`，生成件为 `fcdab0d396666b606c42b59fb23a4e77f7145c91c69124a685c86d6ca881c99e`。只有输出完全匹配才原子更新临时副本并单独 bind，核实设备号、inode 与内容。已挂载或来源不明时跳过，不回用过期 XML。重启解除挂载。
- 两项独立运行于 Dolby 早退判断之前。对应旧模块仍启用时让行，任一失败不阻断 Dolby。分别看模块 `.runtime/lhdc.log`、`.runtime/salt.log` 及 `.runtime/post-fs-data.log`。不开启额外常驻进程。64 条静态规则、双 VINTF、开机计数与原厂 AudioFlinger 保持不变。
- 蓝牙：从参考包的 `SpkeqBtBridge.java` 适配、独立编译 `spkeq-btbridge.dex`。保留原 `spk-eq.dex`（其内部版本仍报 cos16.1，WebUI 顶栏显示模块版号）。命令 `bin/spkeq btcodec [--nosave] best` 或 `bin/spkeq btcodec [--nosave] TYPE SR_MASK BITS_MASK [S1]` 会改变实际编码。桥接采用 BluetoothA2dp，先核验可选能力，再轮询读回，匹配后才回报 `OK_BTCODEC`；失败返回 `ERR_BTCODEC`。最高规格、LHDC V5 900/1000k 及保留原码率时可能暂设 `persist.bluetooth.a2dp.limit_bitrate=false`，仅在属性不存在时操作，执行后清理临时值。预存的值不覆盖。限时、串行执行；异常断电或强杀不保证清理，实测须核查。
- 保留设备快照的正常关机识别：80 秒观察时遇到系统关机导致进程退出，且无音频崩溃或 blocked 时，记为 INTERRUPTED，保留 boot_try 下次复查；不伪报 STABLE。

## 蓝牙界面与状态（453 → 454）

- 编码切换专用等待时间为 16 秒，包含桥接进程 13 秒超时及终止和清理余量。其他 WebUI 命令不变。仅收到成功退出及 `OK_BTCODEC` 后提示成功；超时表示未确认，并不一定是切换失败。中文错误使用原有提示框。
- `bin/spkeq status` 的 `btCodec`、`get` 和 `get --lite` 的 `status.btCodec` 会核对本次启动的 `.runtime/lhdc.log` 与当前属性。仅当启动 ID 相符且所需属性仍为 true，才将 `lhdcSafeMode` 设为 `v3` 或 `v5`，否则为 null。`lhdcModActive` 同时兼容原有外部模块识别。底层 `status.json` 仍是原始服务数据，请通过 CLI 查看合并状态。
- 在原码率说明位置显示已核实的安全模式；该模式不代表实际协商协议或当前码率。未增加控件或改变页面布局。

## 构建及验证

按 [COS16.md](COS16.md) 构建。若要执行 Salt 成功路径测试，在 `.local16/stock/Multimedia_Daemon_List.xml` 放入同版本原厂文件（可用参考包的 `modules/SaltMusicEnhance/.original_multimedia.xml`），不使用已打补丁的系统副本。测试不会在真实系统挂载或写入蓝牙属性。核对 `tests/merged.py` 输出，若提示 SKIP 表示未覆盖成功路径。

## 设备切换与回退（需另行确认，不由安装器自动执行）

1. 保留三模块的可恢复安装包、设备上的最新蓝牙修复文件、模块目录及 `/data/adb/spk-eq`、旧 LHDC 配置的备份。仅有旧版 ZIP 不包含 12 月 30 日的临时修复。备份应放在模块目录之外。
2. 通过管理器覆盖安装同 ID 宿主。禁用但不删除 `op13_lhdc_unlock` 和 `SaltMusicEnhance`，保留 NoMount；切勿同时启用 `dolby_pjz110_fix`。重启后核验启动 ID、两份清单、FILES_OK 64、STABLE、单个 DynEqService 和游戏自检。
3. 核对四项属性、单个白名单挂载、九处 Salt 名单、实际音乐播放及耳机协商结果。通过 WebUI 或 --nosave 测试 ABR / best / 96 kHz 24 位 / 96 kHz 16 位，再恢复原设置。比对实际蓝牙读回和临时属性清理情况。第二次冷启动仍须验证，离线测试不能代替这些步骤。
4. 单项失败可关闭对应开关并重新启用该旧模块，再重启。整体回退应通过安装器恢复已验证的宿主、还原配置并恢复旧模块，重启后再次检查。不要直接覆盖已展开的 initrc 或手工清除开机保护。
