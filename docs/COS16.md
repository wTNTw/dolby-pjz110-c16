# PJZ110 ColorOS 16 移植说明

[三模块合并](MERGE.md)分支 `merge/spkeq-cos16` 派生自 `spk-eq/cos16`。原移植分支以 [上游 v4.1 源码 eb67e0a](https://github.com/lizi600jin/OnePlus13-Dolby-Atmos/tree/eb67e0a020536f6324330732d13f252027b9c444) 为父提交，与本仓库 `main` 不共享提交历史。构建不读取其他分支、手机或远端。上游许可见 [LICENSE](../LICENSE)，NuPlayer 和游戏探针适配的原作者许可见 [port16](../port16/LICENSE-Andrea-lyz.txt)。

## 适用范围

- 仅支持一加 13 国行 PJZ110，ColorOS 16.0.10.501(CN01)，Android 16 / SDK 36，完整系统指纹由安装器校验。系统升级后不自动放行。
- 要求 KernelSU 系列的 `ksud initrc`、BusyBox 和 NoMount 2.4.0+（versionCode ≥ 875）。适配参考环境为 ReSukiSU、NoMount 896。
- 模块 ID 为 `spk_eq_master`，版本 `v4.1-cos16.4`（455）。使用 DynEqService + WebUI，不内置独立 APK。首次安装选 Dolby 独立空间渲染器；升级保留已选的 OPlus 渲染器和调音设置。默认 `ATMOS_GAME=3`、`HRIR=2`、`AC4_MC=1`、`AC4_IMS=0`、`pa_drive=0`。渲染器选择不等于系统已打开空间音频。
- 本版未做真机安装或听感验收。不要用上游 SDK 37 的 ZIP 代替本版。建议保持硬件增压关闭；默认档不通过 sysfs 访问功放寄存器。切换渲染器会重启音频 HAL，避免在通话、录音或播放中操作。

## 构建

使用 Linux x86_64 或 WSL，准备 JDK 17、Android SDK 36 平台、build-tools（含 d8）、NDK r29、Python 3.10+、zip/unzip、Bash、GNU 工具、GCC/G++ 和 Node.js。仅在本地准备有权使用的文件，勿提交闭源载荷、安装包、密钥或设备日志。

1. 从 [上游发行页](https://github.com/lizi600jin/OnePlus13-Dolby-Atmos/releases) 取得原版 `spk-eq-v4.1.zip`，放到 `.local16/`。SHA-256 必须是 `8a3e77cee0eec05570cb3d7633433effbcd2e42824d26f3a3b631a0655a4a1a4`。仅作为离线构建输入，不运行其安装脚本。
2. 从同版本原厂固件准备以下文件。已运行其他模块的设备可能读到 NoMount 映射后的版本，不能作为原厂输入。构建器会校验哈希、指令及代码空白区，不匹配即终止。

| 原厂文件 | 放入 `.local16/stock/` 的文件名 |
| --- | --- |
| `/system_ext/etc/vintf/manifest.xml` | `system_ext_manifest_16.0.10.501.xml` |
| `/vendor/etc/media_codecs_vendor_audio.xml` | `media_codecs_vendor_audio.xml` |
| `/system_ext/lib64/liboplusmediaplayerservice.so` | `liboplusmediaplayerservice.so` |
| `/system/lib64/libmediaplayerservice.so` | `libmediaplayerservice.so` |
| `/system/lib64/libwilhelm.so` | `libwilhelm.so` |

3. 在仓库根目录执行（按本地实际路径设置）：

```bash
export ANDROID_SDK_ROOT=/opt/android-sdk
export ANDROID_NDK_HOME="$ANDROID_SDK_ROOT/ndk/29.0.14206865"
export ANDROID_JAR="$ANDROID_SDK_ROOT/platforms/android-36/android.jar"
bash build.sh
bash tests/run.sh
```

产物：仓库根目录 `spk-eq-v4.1-cos16.4.zip`。测试在临时目录模拟手机路径，不执行真实挂载、重启或设备写入。浏览器回归需要可解析的 `playwright-core` 和 `CHROME_BIN`；也可设置 `CURVES_OUT=.local16/curves.json` 运行测试，再在有 Chromium 的环境执行 `node tests/webui.js .local16/curves.json`。

可选 ABI 对照：将本机 vendor/lib64 下的 `android.hardware.audio.effect-V2-ndk`、`android.hardware.common-V2-ndk`、`android.hardware.common.fmq-V1-ndk`、`libaudio_aidl_conversion_common_ndk`、`libaudioaidlcommon`、`libaudioutils`、`libbase`、`libbinder`、`libc++`、`libcutils`、`libfmq`、`libhidlbase`、`libstagefright_foundation`、`libutils`、`libxml2`，system/lib64 的 `libbinder_ndk`、`liblog`，以及运行时 APEX 的 `libc`、`libdl`、`libm`（均带 .so 后缀）放到 `.local16/abi/`，执行 `python3 tests/abi16.py spk-eq-v4.1-cos16.4.zip`。仅对照符号名称，不能证明链接器命名空间、接口布局、SELinux 或硬件运行正确。

## 改动与验证边界

- 重新构建外放 AIDL DSP、VQE 适配器、Java 服务和空间响应探针。保留上游 AC-4 增强解码库完整字节，既不重新打补丁也不改核心或只读数据。
- `system_ext` 原厂清单只解除 HIDL manager 的级别限制，保留 token 和 vendor-ndk；与 clearkey 清单配套。64 个静态文件及两份清单只映射至系统 UID。先通过 gate，再启动 DMS/Codec2；HIDL DMS 还要求 hwservicemanager 运行。保留开机计数、指纹锁、故障停用及一次性回退。安装器必须渲染 `@PREINIT@`，禁止直接覆盖启动脚本。
- 保留现有 C2 清单，在原厂 vendor audio 清单中合入两项 Dolby 声明。Android 16 播放器使用 2 处 AC3 和 18 处 NuPlayer 表项。游戏适配仅改 OpenSL ES 私有副本和 GameExtImpl 条件，保留原厂 AudioFlinger / audioprocessing；游戏路径与上游一样全局可见。
- 离线覆盖：21 个安装/冲突/升级场景、64 个系统映射、双清单缺失、连续失败、一次性回退、游戏 1–3 档、音频进程稳定性、AC-4 移动对象与 IMS、DSP、配置、路由、WebUI。主机模拟和符号检查均不等于真机测试。

## 切换和回退

`dolby_pjz110_fix` 与本模块共用 init 服务名和部分系统路径，**不能同时安装，停用也不够**。保留可用的旧版安装包，先备份配置，确认能进入安全模式。需要切换时，在管理器卸载旧模块并重启，确认旧模块及待更新目录均不存在、原厂音频正常后再安装本版并重启。先不要同时运行独立 Dolby App，以免控制权冲突。回退按相反步骤操作；不要把旧版 preinit 目录直接复制回来。

首次验收需确认本次 boot ID 与 `preinit-path` 指向目录内的 `bound` 一致，`gate.log` 含 `FILES_OK 64` 和 `GATE_OK`，模块 `.runtime/service.log` 观察 80 秒后显示 `STABLE`，且没有 `blocked` 或残留 `boot_try`。再分别确认 DMS、Codec2、DynEqService、WebUI 参数回读、双扬声器、蓝牙/耳机渲染、VQE、真实片源、游戏与通话。确认前勿将本分支视作已通过真机验收的稳定版。
