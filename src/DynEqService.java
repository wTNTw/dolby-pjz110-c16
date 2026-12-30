import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.os.FileObserver;
import java.io.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Collator;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * DynEqService —— PJZ110 原生 IIR / DynamicsProcessing 回退与移植 DAP 控制器
 *
 * 兼容模式信号链（原生路径见 native/spkeq_dsp.hpp）：
 *   InputGain（软推力 & 动态余量）
 *     -> PreEq（67~96 段平滑曲线：4阶次声高通 HPF + 上扬1012 f0=758Hz / 下扬1115E f0=714Hz 独立陷波 + 跟随屏幕旋转）
 *     -> MBC（5 段软拐点多段压缩：紧致冲击 / 动态去糊 / 人声核心软推力 / 2.5ms 齿音去嘶 / 空气感稳定）
 *     -> PostEq（67~96 段平滑音乐调音：5 套内置预设 + 多槽位自定义 PEQ/样条平滑 + ISO-226 音量自适应 + 三频快调）
 *     -> Linked Limiter（立体声联动、按音量与峰均比标定的 RMS 限幅防削波）
 *     -> OutputGain（AudioFlinger 自动接管系统媒体音量）
 *
 * 可选硬件层（默认关闭）：
 *   AW88461 (aw_pid_2308) reg 0x05 低 10 位热写（0.09375 dB/档，严格保持出厂 16 档左右差与 >=16 安全红线），
 *   内置 PA_ERR / Vbatlow / 电池电压实时看门狗，任何异常或低压立即自动回滚原厂 64/48。
 */
public class DynEqService {

    static final String VERSION = "v4.1-cos16.4";
    static final int SESSION = 0;
    static final int CHANNELS = 2;
    static final int MAX_CUSTOM_POINTS = 64;
    static final int MAX_ENGINE_BANDS = 120; // 真机 libdynamicsprocessingaidl.so 实测上限 128

    static final UUID NATIVE_TYPE_UUID = UUID.fromString("e5a71300-5b2e-11ef-8a01-0242ac130002");
    static final UUID NATIVE_IMPL_UUID = UUID.fromString("e5a71301-5b2e-11ef-8a01-0242ac130002");
    static final String NATIVE_PARAMS_PATH = "/data/vendor/audio/spkeq_params.bin";
    static final int NATIVE_PARAM_BYTES = 1260;
    static final int NATIVE_MAX_BIQUADS = 32;
    static final int NATIVE_MAX_MBC = 5;

    static final String DIR = "/data/adb/spk-eq";
    static final String ENGINE_CONF = DIR + "/engine.conf";
    static final String DOLBY_CMD = DIR + "/dolby_cmd";
    static final String DOLBY_SCENES_CONF = DIR + "/dolby_scenes.conf";
    static final String CONF = DIR + "/conf";
    static final String HP_EQ_CONF = DIR + "/hp_eq.conf";
    static final String SLOTS_DIR = DIR + "/slots";
    static final String APP_RULES_CONF = DIR + "/app_rules.conf";
    static final String APPS_CACHE_JSON = DIR + "/apps_cache.json";
    static final String MBC_CONF = DIR + "/mbc";
    static final String LIM_CONF = DIR + "/limiter";
    static final String ALL_DEVICES_FLAG = DIR + "/all_devices";
    static final String OFF_FLAG = DIR + "/off";
    static final String PA_RESET_FLAG = DIR + "/pa_reset_watchdog";
    static final String NATIVE_DISABLED_FLAG = DIR + "/native_disabled";
    static final String STATUS_JSON = DIR + "/status.json";
    static final String LOG = DIR + "/service.log";
    static final String LOCK = DIR + "/service.lock";
    static final long APP_HOLDOVER_MS = 3000L;
    static final long APPS_CACHE_TTL_MS = 24L * 3600L * 1000L;

    static final long MAX_LOG_BYTES = 64 * 1024;
    static final int KEEP_LOG_BYTES = 32 * 1024;

    static final int TYPE_BUILTIN_SPEAKER = 2;
    static final int TYPE_BUILTIN_SPEAKER_SAFE = 24;
    static final int AUDIO_MODE_NORMAL = 0;
    static final int AUDIO_MODE_RINGTONE = 1;
    static final int AUDIO_MODE_IN_CALL = 2;
    static final int AUDIO_MODE_IN_COMMUNICATION = 3;

    // -------------------------------------------------------------------------
    // 日志（带自动轮转，防止长期运行无限膨胀）
    // -------------------------------------------------------------------------
    static boolean logToFile = true;
    static boolean quietStdout = false;

    static synchronized void log(String s) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s;
        if (!quietStdout) System.out.println(line);
        if (!logToFile) return;
        try {
            File f = new File(LOG);
            if (f.exists() && f.length() > MAX_LOG_BYTES) {
                byte[] all = Files.readAllBytes(f.toPath());
                int start = Math.max(0, all.length - KEEP_LOG_BYTES);
                while (start < all.length && all[start] != '\n') start++;
                if (start < all.length) start++;
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(all, start, all.length - start);
                }
            }
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(line + "\n");
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // 单实例内核文件锁（kill -9 自动释放）
    // -------------------------------------------------------------------------
    static RandomAccessFile lockRaf = null;
    static FileLock lockObj = null;

    static boolean acquireLock() {
        try {
            new File(DIR).mkdirs();
            lockRaf = new RandomAccessFile(LOCK, "rw");
            lockObj = lockRaf.getChannel().tryLock();
            if (lockObj == null) {
                String other = "";
                try {
                    lockRaf.seek(0);
                    byte[] b = new byte[32];
                    int r = lockRaf.read(b);
                    if (r > 0) other = new String(b, 0, r, StandardCharsets.UTF_8).trim();
                } catch (Throwable ignored) {}
                log("已有实例在运行 (pid=" + (other.isEmpty() ? "?" : other) + ")，本进程退出");
                return false;
            }
            lockRaf.seek(0);
            lockRaf.setLength(0);
            lockRaf.write((android.os.Process.myPid() + "\n").getBytes(StandardCharsets.UTF_8));
            lockRaf.getChannel().force(true);
            return true;
        } catch (Throwable t) {
            if (lockRaf != null) {
                try { lockRaf.close(); } catch (Throwable ignored) {}
                lockRaf = null;
            }
            log("lock 异常，拒绝无锁启动: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            return false;
        }
    }

    // -------------------------------------------------------------------------
    // 配置模型
    // -------------------------------------------------------------------------
    static boolean isValidSlotId(String id) {
        if (id == null || id.isEmpty() || id.length() > 24) return false;
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
            if (!ok) return false;
        }
        return true;
    }

    static boolean isValidSlotPreset(String p) {
        return p != null && p.startsWith("slot:") && isValidSlotId(p.substring(5));
    }

    static boolean isBuiltinPreset(String p) {
        return "k1_evo".equals(p) || "bass".equals(p) || "balanced".equals(p)
                || "punch".equals(p) || "airy".equals(p) || "vocal".equals(p);
    }

    static boolean isCustomPreset(String p) {
        return "custom".equals(p) || "hp_custom".equals(p) || isValidSlotPreset(p);
    }

    static boolean isValidPresetValue(String p) {
        return isBuiltinPreset(p) || isCustomPreset(p);
    }

    static boolean isValidAppTarget(String t) {
        return "bypass".equals(t) || isValidPresetValue(t);
    }

    static String resolveCustomEqPath(String preset) {
        if ("hp_custom".equals(preset)) return HP_EQ_CONF;
        if (isValidSlotPreset(preset)) {
            return SLOTS_DIR + "/" + preset.substring(5) + ".conf";
        }
        return CONF;
    }

    static String jsonEscape(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '"':  sb.append("\\\""); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }

    private static volatile Method sysPropGetMethod;
    private static volatile boolean sysPropLookedUp;

    static String getSystemProp(String key, String def) {
        try {
            if (!sysPropLookedUp) {
                sysPropLookedUp = true;
                Class<?> sp = Class.forName("android.os.SystemProperties");
                sysPropGetMethod = sp.getMethod("get", String.class, String.class);
            }
            if (sysPropGetMethod != null) {
                Object v = sysPropGetMethod.invoke(null, key, def);
                return v != null ? String.valueOf(v) : def;
            }
        } catch (Throwable ignored) {}
        return def;
    }

    static boolean isValidMbcMode(String m) {
        return "standard".equals(m) || "night".equals(m) || "cinema".equals(m);
    }

    static boolean isValidBtMode(String m) {
        return "lowlat".equals(m) || "hires".equals(m);
    }

    static final class AppRule {
        final String pkg;
        final String target;   // k1_evo|bass|balanced|punch|airy|vocal|custom|slot:<id>|bypass
        final int frameMs;     // 0=跟随全局, 10|20|40
        final String label;
        final int volPct;      // -1=跟随当前音量, 0..100=进入自动设定并在退出时恢复
        final String mbcMode;  // ""=跟随全局, standard|night|cinema
        final int dapProfile;
        final String btMode;   // ""=跟随全局, lowlat|hires

        AppRule(String pkg, String target, int frameMs, String label, int volPct, String mbcMode) {
            this(pkg, target, frameMs, label, volPct, mbcMode, "");
        }

        AppRule(String pkg, String target, int frameMs, String label, int volPct, String mbcMode, String btMode) {
            this(pkg,target,frameMs,label,volPct,mbcMode,btMode,-1);
        }

        AppRule(String pkg,String target,int frameMs,String label,int volPct,String mbcMode,String btMode,int dapProfile) {
            this.dapProfile=dapProfile>=0 && dapProfile<=7 ? dapProfile : -1;
            this.pkg = pkg;
            this.target = target;
            this.frameMs = frameMs;
            this.label = (label == null || label.isEmpty()) ? pkg : label;
            this.volPct = (volPct >= 0 && volPct <= 100) ? volPct : -1;
            this.mbcMode = isValidMbcMode(mbcMode) ? mbcMode : "";
            this.btMode = isValidBtMode(btMode) ? btMode : "";
        }
    }

    static Map<String, AppRule> loadAppRules() {
        return loadAppRulesFromFile(APP_RULES_CONF);
    }

    static Map<String, AppRule> loadAppRulesFromFile(String path) {
        Map<String, AppRule> map = new LinkedHashMap<>();
        File f = new File(path);
        if (!f.exists() || f.length() == 0) return map;
        String txt = readText(path);
        if (txt == null) return map;
        for (String raw : txt.split("\n")) {
            String line = raw.replace("\r", "").trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\t", 8);
            if (parts.length < 2) continue;
            String pkg = parts[0].trim();
            String target = parts[1].trim().toLowerCase(Locale.US);
            if (pkg.isEmpty() || !isValidAppTarget(target)) continue;
            int fm = 0;
            if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
                try {
                    int parsed = Integer.parseInt(parts[2].trim());
                    if (parsed == 10 || parsed == 20 || parsed == 40) fm = parsed;
                } catch (Throwable ignored) {}
            }
            String label = (parts.length >= 4) ? parts[3].trim() : "";
            int volPct = -1;
            if (parts.length >= 5 && !parts[4].trim().isEmpty()) {
                try {
                    int pv = Integer.parseInt(parts[4].trim());
                    if (pv >= 0 && pv <= 100) volPct = pv;
                } catch (Throwable ignored) {}
            }
            String mbcMode = "";
            if (parts.length >= 6) {
                String mm = parts[5].trim().toLowerCase(Locale.US);
                if (isValidMbcMode(mm)) mbcMode = mm;
            }
            String btMode = "";
            if (parts.length >= 7) {
                String bm = parts[6].trim().toLowerCase(Locale.US);
                if (isValidBtMode(bm)) btMode = bm;
            }
            String dpStr = parts.length == 8 ? parts[7].trim() : "";
            int dap = dpStr.matches("[0-7]") ? Integer.parseInt(dpStr) : -1;
            map.put(pkg, new AppRule(pkg, target, fm, label, volPct, mbcMode, btMode,dap));
        }
        return map;
    }

    static final class EngineConfig {
        boolean musicRecommend, musicKeepDolby;
        String musicHpMode = ""; // "" (auto: keep if musicKeepDolby else spatial) | spatial | direct | keep
        // Applied to a freshly loaded configuration only. The user's EQ files and
        // app rules remain untouched and are read normally when the switch is off.
        void useMusicDefaults() {
            preset="airy"; engineMode="auto"; drive=0; frameMs=20;
            volAdapt=true; asym=true; hpfHz=115f;
            mbcEnabled=true; mbcMode="standard"; deEsser=false; customMbc=Collections.emptyList();
            limiterOverride=false; limiterEnabled=true;
            paDrive=vbass=width=0;
            balLand=balPort=bassTrim=midTrim=0f;
            trebleTrim=-3f;
            hpEqOn=false; allDevices=false; appAuto=false;
        }
        float landscapeBalance(int rotation, boolean external) {
            // PJZ110 mirrored landscape only. Preserve manual balance and the 90° reference.
            if (external) return 0f;
            return musicRecommend && rotation==3 ? -3f : balLand;
        }
        String effectiveMusicHpMode() {
            if ("spatial".equals(musicHpMode) || "direct".equals(musicHpMode) || "keep".equals(musicHpMode)) {
                return musicHpMode;
            }
            return musicKeepDolby ? "keep" : "spatial";
        }
        String musicDolbyPolicy() {
            if (!musicRecommend || !dolbySceneAuto || forceOff) return "none";
            String m = effectiveMusicHpMode();
            return "keep".equals(m) ? "none" : m;
        }
        boolean musicDolbyManaged() {
            return !"none".equals(musicDolbyPolicy());
        }
        boolean bypassMusicDap(boolean isSpeaker) {
            String p = musicDolbyPolicy();
            return "direct".equals(p) || ("spatial".equals(p) && isSpeaker);
        }
        boolean bypassMusicDap() {
            return "direct".equals(musicDolbyPolicy());
        }
        String engineMode = "auto";     // auto(原生1.5ms优先,异常自动回退) | fft(兼容DynamicsProcessing)
        String preset = "k1_evo";       // k1_evo | bass | balanced | punch | airy | vocal | custom | slot:<id>
        int drive = 1;                  // 0=保守, 1=标准软推力, 2=强效软推力
        int vbass = 50;                 // 0..100% 心理声学虚拟低音（原生引擎生效，145-380Hz 低失真投放）
        int width = 60;                 // 0..100% 横屏 RACE 串扰消除拓宽（原生引擎生效，竖屏自动收回）
        boolean mbcEnabled = true;      // 5段软拐点 MBC
        String mbcMode = "standard";    // standard | night | cinema
        boolean deEsser = true;         // 独立动态去齿音开关（原生引擎生效，音乐推荐默认关）
        boolean volAdapt = true;        // ISO-226 音量自适应 + 高音量冲程/削波保护
        boolean asym = true;            // 实测声学上下扬独立校准 + 旋转镜像
        float balPort = 0f;             // -3.0..+3.0 dB（竖屏平衡，正=上扬1012更响）
        float balLand = 0f;             // -3.0..+3.0 dB（横屏平衡，正=观感左侧更响）
        float hpfHz = 115f;             // 次声高通截止频率 (0=关, 60..180)
        int frameMs = 20;               // 10 | 20 | 40 ms（兼容模式生效）
        int paDrive = 0;                // 0=关(原厂64/48), 1=+1.5dB, 2=+2.25dB, 3=+3.0dB
        boolean smoothCustom = true;    // custom 模式下 2 字段 conf 是否 64 段单调样条平滑
        boolean appAuto = true;         // 应用专属音效自动切换总开关
        boolean notifyStatus = true;    // 状态栏常驻状态通知（含 2.5s 自动拉起守护）
        boolean dolbySplitHp, dolbyPerBt;
        boolean speakerDapGuard;
        boolean dolbySceneAuto = true;  // 外放/耳机杜比双场景独立记忆与协同
        boolean btAutoRestore = true;   // 蓝牙按设备记忆并自动恢复编码
        boolean btSmartAbr = false;     // 锁高码率遇强干扰智能降档防卡顿
        boolean hpEqOn = false;         // 耳机纯净 EQ 独立开关（默认关：耳机仅保留杜比增益，零外放算法）
        String hpPreset = "hp_custom";  // 耳机纯净 EQ 槽位（hp_custom | custom | slot:s<N>）
        float bassTrim = 0f;            // -6..+6 dB
        float midTrim = 0f;             // -6..+6 dB
        float trebleTrim = 0f;          // -6..+6 dB

        // 自定义 EQ：兼容旧版 freq:gain，也支持全频参数均衡 PEQ (freq:gain:Q[:PK|LS|HS|HP|LP])
        boolean customIsPeq = false;
        float[] customFreq = new float[0];
        float[] customGain = new float[0];
        float[] customQ = new float[0];
        int[] customType = new int[0];  // 0=PK, 1=LS, 2=HS, 3=HP, 4=LP
        List<float[]> customMbc = new ArrayList<>(); // [fq, thr, ratio, att, rel, knee, preG, postG]
        boolean limiterSetInEngine = false;
        boolean limiterOverride = false;
        boolean limiterEnabled = true;
        float limiterThreshold = -1f;

        boolean forceOff = false;
        boolean allDevices = false;

        EngineConfig deriveWith(String overridePreset, int overrideFrameMs, String overrideMbcMode) {
            EngineConfig d = new EngineConfig();
            d.musicRecommend=musicRecommend;
            d.musicKeepDolby=musicKeepDolby;
            d.musicHpMode=musicHpMode;
            d.engineMode = this.engineMode;
            d.preset = overridePreset;
            d.drive = this.drive;
            d.vbass = this.vbass;
            d.width = this.width;
            d.mbcEnabled = this.mbcEnabled;
            d.mbcMode = isValidMbcMode(overrideMbcMode) ? overrideMbcMode : this.mbcMode;
            d.deEsser = this.deEsser;
            d.volAdapt = this.volAdapt;
            d.asym = this.asym;
            d.balPort = this.balPort;
            d.balLand = this.balLand;
            d.hpfHz = this.hpfHz;
            d.frameMs = (overrideFrameMs == 10 || overrideFrameMs == 20 || overrideFrameMs == 40)
                    ? overrideFrameMs : this.frameMs;
            d.paDrive = this.paDrive;
            d.smoothCustom = this.smoothCustom;
            d.appAuto = this.appAuto;
            d.notifyStatus = this.notifyStatus;
            d.dolbySplitHp = dolbySplitHp;
            d.dolbyPerBt = dolbyPerBt;
            d.speakerDapGuard = speakerDapGuard;
            d.dolbySceneAuto = this.dolbySceneAuto;
            d.btAutoRestore = this.btAutoRestore;
            d.btSmartAbr = this.btSmartAbr;
            d.hpEqOn = this.hpEqOn;
            d.hpPreset = this.hpPreset;
            d.bassTrim = this.bassTrim;
            d.midTrim = this.midTrim;
            d.trebleTrim = this.trebleTrim;
            d.customMbc = this.customMbc;
            d.limiterSetInEngine = this.limiterSetInEngine;
            d.limiterOverride = this.limiterOverride;
            d.limiterEnabled = this.limiterEnabled;
            d.limiterThreshold = this.limiterThreshold;
            d.forceOff = this.forceOff;
            d.allDevices = this.allDevices;
            if (isCustomPreset(overridePreset)) {
                if (overridePreset.equals(this.preset)) {
                    d.customIsPeq = this.customIsPeq;
                    d.customFreq = this.customFreq;
                    d.customGain = this.customGain;
                    d.customQ = this.customQ;
                    d.customType = this.customType;
                } else {
                    loadCustomEqFromFile(d, resolveCustomEqPath(overridePreset));
                }
            }
            return d;
        }

        /** 耳机 / 外接设备纯净副本：彻底剥离全部外放类增幅（推力/虚拟低音/拓宽/MBC/音量自适应/防削波限幅/PA） */
        EngineConfig deriveForExternal() {
            EngineConfig d = this.deriveWith(this.preset, this.frameMs, this.mbcMode);
            d.drive = 0;
            d.vbass = 0;
            d.width = 0;
            d.mbcEnabled = false;
            d.deEsser = false;
            d.customMbc = Collections.emptyList();
            d.volAdapt = false;
            d.asym = false;
            d.balPort = 0f;
            d.balLand = 0f;
            d.hpfHz = 0f;
            d.paDrive = 0;
            d.bassTrim = 0f;
            d.midTrim = 0f;
            d.trebleTrim = 0f;
            d.limiterOverride = false;
            d.limiterEnabled = false;
            return d;
        }

        /** 耳机独立纯净 PEQ 副本：仅加载 hpPreset（hp_eq.conf 或 16 槽位），彻底零外放算法/防削波/1.5ms引擎 */
        EngineConfig deriveForHeadphonePeq() {
            String target = isCustomPreset(this.hpPreset) ? this.hpPreset : "hp_custom";
            EngineConfig d = this.deriveWith(target, this.frameMs, this.mbcMode);
            d.drive = 0;
            d.vbass = 0;
            d.width = 0;
            d.mbcEnabled = false;
            d.deEsser = false;
            d.customMbc = Collections.emptyList();
            d.volAdapt = false;
            d.asym = false;
            d.balPort = 0f;
            d.balLand = 0f;
            d.hpfHz = 0f;
            d.paDrive = 0;
            d.bassTrim = 0f;
            d.midTrim = 0f;
            d.trebleTrim = 0f;
            d.limiterOverride = false;
            d.limiterEnabled = false;
            return d;
        }

        String signature() {
            StringBuilder sb = new StringBuilder(240);
            sb.append("music=").append(musicRecommend).append(':').append(musicKeepDolby).append(':').append(effectiveMusicHpMode())
              .append("|em=").append(engineMode)
              .append('|').append(preset).append("|d=").append(drive)
              .append("|vb=").append(vbass).append("|wd=").append(width)
              .append("|m=").append(mbcEnabled ? 1 : 0).append(':').append(mbcMode)
              .append("|de=").append(deEsser ? 1 : 0)
              .append("|v=").append(volAdapt ? 1 : 0)
              .append("|a=").append(asym ? 1 : 0)
              .append(String.format(Locale.US, "|bal=%.1f,%.1f", balPort, balLand))
              .append("|hp=").append(Math.round(hpfHz))
              .append("|fm=").append(frameMs)
              .append("|pa=").append(paDrive)
              .append("|sm=").append(smoothCustom ? 1 : 0)
              .append("|aa=").append(appAuto ? 1 : 0)
              .append(String.format(Locale.US, "|tr=%.1f,%.1f,%.1f", bassTrim, midTrim, trebleTrim))
              .append("|off=").append(forceOff ? 1 : 0)
              .append("|all=").append(allDevices ? 1 : 0)
              .append("|hpeq=").append(hpEqOn ? 1 : 0).append(':').append(hpPreset);
            if (limiterOverride) {
                sb.append("|lim=").append(limiterEnabled ? String.format(Locale.US, "%.1f", limiterThreshold) : "OFF");
            } else {
                sb.append("|lim=AUTO");
            }
            if (isCustomPreset(preset)) {
                sb.append(customIsPeq ? "|peq=" : "|c=");
                for (int i = 0; i < customFreq.length; i++) {
                    sb.append(Math.round(customFreq[i])).append(':')
                      .append(String.format(Locale.US, "%.2f", customGain[i]));
                    if (customIsPeq) {
                        sb.append(':').append(String.format(Locale.US, "%.2f", customQ[i]))
                          .append(':').append(customType[i]);
                    }
                    sb.append(',');
                }
            }
            if (!customMbc.isEmpty()) {
                sb.append("|cmbc=");
                for (float[] m : customMbc) {
                    sb.append(Arrays.toString(m));
                }
            }
            return sb.toString();
        }
    }

    static float clamp(float v, float lo, float hi) {
        if (!Float.isFinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    static String fileStamp(String path) {
        try {
            File f = new File(path);
            if (!f.exists()) return "-";
            java.nio.file.attribute.BasicFileAttributes a =
                    Files.readAttributes(f.toPath(), java.nio.file.attribute.BasicFileAttributes.class);
            java.time.Instant m = a.lastModifiedTime().toInstant();
            return m.getEpochSecond() + "." + m.getNano() + ":" + a.size() + ":" + a.fileKey();
        } catch (Throwable t) {
            File f = new File(path);
            return f.exists() ? (f.lastModified() + ":" + f.length()) : "-";
        }
    }

    static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static String readText(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return null;
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    static EngineConfig loadConfig() {
        EngineConfig c = new EngineConfig();
        c.forceOff = new File(OFF_FLAG).exists();
        c.allDevices = new File(ALL_DEVICES_FLAG).exists();

        String ec = readText(ENGINE_CONF);
        if (ec != null) {
            for (String raw : ec.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase(Locale.US);
                String v = line.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "music_recommend": c.musicRecommend="1".equals(v); break;
                        case "music_keep_dolby": c.musicKeepDolby="1".equals(v); break;
                        case "music_hp_mode": {
                            String hm = v.toLowerCase(Locale.US);
                            if ("spatial".equals(hm) || "direct".equals(hm) || "keep".equals(hm)) c.musicHpMode = hm;
                            break;
                        }
                        case "engine_mode":
                            String em = v.toLowerCase(Locale.US);
                            if ("auto".equals(em) || "fft".equals(em)) c.engineMode = em;
                            break;
                        case "preset":
                            String lv = v.toLowerCase(Locale.US);
                            if (isValidPresetValue(lv)) {
                                c.preset = lv;
                            }
                            break;
                        case "drive":
                            c.drive = clampInt(Integer.parseInt(v), 0, 2);
                            break;
                        case "vbass": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.vbass = clampInt(Math.round(fv), 0, 100);
                            break;
                        }
                        case "width": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.width = clampInt(Math.round(fv), 0, 100);
                            break;
                        }
                        case "mbc":
                            c.mbcEnabled = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "mbc_mode":
                            String mm = v.toLowerCase(Locale.US);
                            if (isValidMbcMode(mm)) c.mbcMode = mm;
                            break;
                        case "deesser":
                            c.deEsser = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "vol_adapt":
                            c.volAdapt = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "asym":
                            c.asym = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bal_port": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.balPort = clamp(fv, -3f, 3f);
                            break;
                        }
                        case "bal_land": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.balLand = clamp(fv, -3f, 3f);
                            break;
                        }
                        case "hpf_hz": {
                            float hp = Float.parseFloat(v);
                            if (Float.isFinite(hp)) c.hpfHz = (hp <= 0f) ? 0f : clamp(hp, 60f, 180f);
                            break;
                        }
                        case "frame_ms":
                            int fm = Integer.parseInt(v);
                            c.frameMs = (fm <= 12) ? 10 : (fm >= 30 ? 40 : 20);
                            break;
                        case "pa_drive":
                            c.paDrive = clampInt(Integer.parseInt(v), 0, 3);
                            break;
                        case "smooth_custom":
                            c.smoothCustom = !v.equals("0") && !v.equalsIgnoreCase("false");
                            break;
                        case "app_auto":
                            c.appAuto = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "notify_status":
                            c.notifyStatus = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "speaker_dap_guard":
                            c.speakerDapGuard = "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                            break;
                        case "dolby_per_bt":
                            c.dolbyPerBt = "1".equals(v);
                            break;
                        case "dolby_split_hp":
                            c.dolbySplitHp = "1".equals(v);
                            break;
                        case "dolby_scene_auto":
                            c.dolbySceneAuto = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bt_auto_restore":
                            c.btAutoRestore = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bt_smart_abr":
                            c.btSmartAbr = "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                            break;
                        case "hp_eq_on":
                            c.hpEqOn = "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                            break;
                        case "hp_preset": {
                            String hpv = v.toLowerCase(Locale.US);
                            if (isCustomPreset(hpv)) c.hpPreset = hpv;
                            break;
                        }
                        case "bass_trim": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.bassTrim = clamp(fv, -6f, 6f);
                            break;
                        }
                        case "mid_trim": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.midTrim = clamp(fv, -6f, 6f);
                            break;
                        }
                        case "treble_trim": {
                            float fv = Float.parseFloat(v);
                            if (Float.isFinite(fv)) c.trebleTrim = clamp(fv, -6f, 6f);
                            break;
                        }
                        case "limiter":
                            c.limiterSetInEngine = true;
                            String lt = v.toLowerCase(Locale.US);
                            if (lt.equals("auto") || lt.isEmpty()) {
                                c.limiterOverride = false;
                                c.limiterEnabled = true;
                            } else if (lt.equals("-99") || lt.equals("off")) {
                                c.limiterOverride = true;
                                c.limiterEnabled = false;
                            } else {
                                float fv = Float.parseFloat(lt);
                                if (Float.isFinite(fv)) {
                                    c.limiterThreshold = clamp(fv, -24f, 0f);
                                    c.limiterOverride = true;
                                    c.limiterEnabled = true;
                                }
                            }
                            break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        if (c.musicRecommend) {
            c.useMusicDefaults();
            return c;
        }
        // 解析自定义曲线（custom 读 conf，slot:<id> 读 slots/<id>.conf）
        loadCustomEqFromFile(c, resolveCustomEqPath(c.preset));
        // 解析自定义 mbc（可选覆盖内置 5 段 MBC）
        parseCustomMbc(c);
        // 解析旧版 limiter 独立文件（仅当 engine.conf 未显式声明 limiter 时回退）
        if (!c.limiterSetInEngine) {
            String limTxt = readText(LIM_CONF);
            if (limTxt != null) {
                String t = limTxt.trim().toLowerCase(Locale.US);
                if (!t.isEmpty() && !t.equals("auto")) {
                    if (t.equals("-99") || t.equals("off")) {
                        c.limiterOverride = true;
                        c.limiterEnabled = false;
                    } else {
                        try {
                            float fv = Float.parseFloat(t);
                            if (Float.isFinite(fv)) {
                                c.limiterThreshold = clamp(fv, -24f, 0f);
                                c.limiterOverride = true;
                                c.limiterEnabled = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        return c;
    }

    static int parseFilterType(String s) {
        if (s == null) return 0;
        String u = s.trim().toUpperCase(Locale.US);
        if (u.equals("LS") || u.equals("LSC") || u.equals("LOWSHELF")) return 1;
        if (u.equals("HS") || u.equals("HSC") || u.equals("HIGHSHELF")) return 2;
        if (u.equals("HP") || u.equals("HPF") || u.equals("HIGHPASS")) return 3;
        if (u.equals("LP") || u.equals("LPF") || u.equals("LOWPASS")) return 4;
        return 0; // PK / Bell
    }

    static void parseCustomEq(EngineConfig c) {
        loadCustomEqFromFile(c, resolveCustomEqPath(c.preset));
    }

    static void loadCustomEqFromFile(EngineConfig c, String path) {
        c.customIsPeq = false;
        c.customFreq = new float[0];
        c.customGain = new float[0];
        c.customQ = new float[0];
        c.customType = new int[0];
        String txt = readText(path);
        if (txt == null) return;
        float[] fr = new float[MAX_CUSTOM_POINTS];
        float[] gn = new float[MAX_CUSTOM_POINTS];
        float[] qv = new float[MAX_CUSTOM_POINTS];
        int[] tp = new int[MAX_CUSTOM_POINTS];
        boolean hasPeq = false;
        int n = 0;
        for (String raw : txt.split("\n")) {
            if (n >= MAX_CUSTOM_POINTS) break;
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split(":");
            if (parts.length < 2) continue;
            try {
                float f = Float.parseFloat(parts[0].trim());
                float g = Float.parseFloat(parts[1].trim());
                if (!Float.isFinite(f) || !Float.isFinite(g)) continue;
                float q = 1.4f;
                int t = 0;
                if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
                    float rawQ = Float.parseFloat(parts[2].trim());
                    if (!Float.isFinite(rawQ)) continue;
                    q = clamp(rawQ, 0.3f, 12.0f);
                    hasPeq = true;
                }
                if (parts.length >= 4 && !parts[3].trim().isEmpty()) {
                    t = parseFilterType(parts[3]);
                    hasPeq = true;
                }
                if (f >= 15f && f <= 24000f) {
                    fr[n] = f;
                    gn[n] = clamp(g, -24f, 15f);
                    qv[n] = q;
                    tp[n] = t;
                    n++;
                }
            } catch (Throwable ignored) {}
        }
        c.customIsPeq = hasPeq;
        if (!hasPeq) {
            // 传统 freq:gain 样条点：升序排序并去重
            for (int i = 1; i < n; i++) {
                float kf = fr[i], kg = gn[i];
                int j = i - 1;
                while (j >= 0 && fr[j] > kf) { fr[j + 1] = fr[j]; gn[j + 1] = gn[j]; j--; }
                fr[j + 1] = kf; gn[j + 1] = kg;
            }
            int m = 0;
            for (int i = 0; i < n; i++) {
                if (m > 0 && Math.abs(fr[i] - fr[m - 1]) < 1f) { gn[m - 1] = gn[i]; continue; }
                fr[m] = fr[i]; gn[m] = gn[i]; qv[m] = 1.4f; tp[m] = 0; m++;
            }
            n = m;
        }
        c.customFreq = Arrays.copyOf(fr, n);
        c.customGain = Arrays.copyOf(gn, n);
        c.customQ = Arrays.copyOf(qv, n);
        c.customType = Arrays.copyOf(tp, n);
    }

    static void parseCustomMbc(EngineConfig c) {
        String txt = readText(MBC_CONF);
        if (txt == null) return;
        List<float[]> list = new ArrayList<>();
        for (String raw : txt.split("\n")) {
            if (list.size() >= 14) break;
            String ln = raw.trim();
            if (ln.isEmpty() || ln.startsWith("#")) continue;
            String[] p = ln.split(":");
            if (p.length < 3) continue;
            try {
                float rFq = Float.parseFloat(p[0].trim());
                float rTh = Float.parseFloat(p[1].trim());
                float rRa = Float.parseFloat(p[2].trim());
                float rAt = p.length > 3 ? Float.parseFloat(p[3].trim()) : 5f;
                float rRl = p.length > 4 ? Float.parseFloat(p[4].trim()) : 70f;
                float rKn = p.length > 5 ? Float.parseFloat(p[5].trim()) : 8f;
                float rPg = p.length > 6 ? Float.parseFloat(p[6].trim()) : 0f;
                float rOg = p.length > 7 ? Float.parseFloat(p[7].trim()) : 0f;
                if (!Float.isFinite(rFq) || !Float.isFinite(rTh) || !Float.isFinite(rRa)
                        || !Float.isFinite(rAt) || !Float.isFinite(rRl) || !Float.isFinite(rKn)
                        || !Float.isFinite(rPg) || !Float.isFinite(rOg)) continue;
                float fq = clamp(rFq, 40f, 24000f);
                float th = clamp(rTh, -60f, 0f);
                float ra = clamp(rRa, 1f, 30f);
                float at = clamp(rAt, 0.5f, 200f);
                float rl = clamp(rRl, 10f, 1000f);
                float kn = clamp(rKn, 0f, 24f);
                float pg = clamp(rPg, -12f, 12f);
                float og = clamp(rOg, -12f, 12f);
                list.add(new float[]{fq, th, ra, at, rl, kn, pg, og});
            } catch (Throwable ignored) {}
        }
        list.sort((a, b) -> Float.compare(a[0], b[0]));
        // 严格递增去重
        for (float[] row : list) {
            if (!c.customMbc.isEmpty() && Math.abs(row[0] - c.customMbc.get(c.customMbc.size() - 1)[0]) < 10f) {
                c.customMbc.set(c.customMbc.size() - 1, row);
            } else {
                c.customMbc.add(row);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 数学 DSP 核心（与 Python 仿真逐项对齐）
    // -------------------------------------------------------------------------
    static final class FreqGrid {
        final float[] cutoffHz;
        final float[] centerHz;
        final float binWidthHz;
        final int bandCount;

        FreqGrid(int frameMs) {
            // 在 48kHz 与 384kHz（hifi_src_bypass）下，FFT 块长按 2 的幂等比缩放，
            // 故单 bin 宽度完全一致：10ms=93.75Hz, 20ms=46.875Hz, 40ms=23.4375Hz
            int refBlock = (frameMs <= 12) ? 512 : (frameMs >= 30 ? 2048 : 1024);
            float fs = 48000f;
            float bw = fs / refBlock;
            int half = refBlock / 2;
            int linearEnd = (refBlock == 512) ? 16 : (refBlock == 2048 ? 39 : 24);
            int logTarget = (refBlock == 512) ? 32 : (refBlock == 2048 ? 56 : 42);

            List<Integer> stops = new ArrayList<>();
            for (int b = 0; b <= linearEnd; b++) stops.add(b);
            double fStart = (linearEnd + 1) * (double) bw;
            double fEnd = fs / 2.0;
            for (int i = 0; i < logTarget; i++) {
                double frac = (double) i / Math.max(1, logTarget - 1);
                double fl = fStart * Math.pow(fEnd / fStart, frac);
                int b = (int) (0.5 + fl * refBlock / fs);
                if (b > stops.get(stops.size() - 1) && b < half) {
                    stops.add(b);
                }
            }
            if (stops.get(stops.size() - 1) < half - 1) {
                stops.add(half - 1);
            }
            int n = Math.min(stops.size(), MAX_ENGINE_BANDS);
            this.bandCount = n;
            this.binWidthHz = bw;
            this.cutoffHz = new float[n];
            this.centerHz = new float[n];
            int prev = -1;
            for (int i = 0; i < n; i++) {
                int bs = stops.get(i);
                int b0 = prev + 1;
                // 使用精确 bin 中心作为 cutoff，确保 DPFrequency int(0.5 + f*N/fs) == bs
                // 最后一段设为 24000Hz 兜底覆盖高频
                this.cutoffHz[i] = (i == n - 1) ? 24000f : (bs * bw);
                this.centerHz[i] = 0.5f * (b0 + bs) * bw;
                prev = bs;
            }
        }
    }

    static double bell(double f, double fc, double gainDb, double q) {
        double fs = Math.max(f, 1.0);
        double x = q * (fs / fc - fc / fs);
        return gainDb / (1.0 + x * x);
    }

    static double rbjShelfDb(double f, double fc, double gainDb, double qOrS, boolean isSlope, boolean isHigh) {
        if (Math.abs(gainDb) < 0.005) return 0.0;
        double fs = 48000.0;
        double fClamped = clamp((float) fc, 10f, (float) (fs * 0.465));
        double gClamped = clamp((float) gainDb, -24f, 18f);
        double A = Math.pow(10.0, gClamped / 40.0);
        double w0 = 2.0 * Math.PI * fClamped / fs;
        double cw = Math.cos(w0), sw = Math.sin(w0);
        double alpha;
        if (isSlope) {
            double S = Math.max(0.25, Math.min(2.5, qOrS));
            double inner = (A + 1.0 / A) * (1.0 / S - 1.0) + 2.0;
            alpha = (sw * 0.5) * Math.sqrt(Math.max(0.01, inner));
        } else {
            double q = Math.max(0.30, Math.min(4.0, qOrS));
            alpha = sw / (2.0 * q);
        }
        double twoSqrtAAlpha = 2.0 * Math.sqrt(A) * alpha;
        double b0, b1, b2, a0, a1, a2;
        if (isHigh) {
            b0 = A * ((A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha);
            b1 = -2.0 * A * ((A - 1.0) + (A + 1.0) * cw);
            b2 = A * ((A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha);
            a0 = (A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha;
            a1 = 2.0 * ((A - 1.0) - (A + 1.0) * cw);
            a2 = (A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha;
        } else {
            b0 = A * ((A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha);
            b1 = 2.0 * A * ((A - 1.0) - (A + 1.0) * cw);
            b2 = A * ((A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha);
            a0 = (A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha;
            a1 = -2.0 * ((A - 1.0) + (A + 1.0) * cw);
            a2 = (A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha;
        }
        double invA0 = 1.0 / a0;
        b0 *= invA0; b1 *= invA0; b2 *= invA0; a1 *= invA0; a2 *= invA0;
        double w = 2.0 * Math.PI * Math.max(1.0, Math.min(f, fs * 0.499)) / fs;
        double c1 = Math.cos(w), s1 = -Math.sin(w), c2 = Math.cos(2.0 * w), s2 = -Math.sin(2.0 * w);
        double nr = b0 + b1 * c1 + b2 * c2, ni = b1 * s1 + b2 * s2;
        double dr = 1.0 + a1 * c1 + a2 * c2, di = a1 * s1 + a2 * s2;
        double mag2 = (nr * nr + ni * ni) / Math.max(dr * dr + di * di, 1e-24);
        return 10.0 * Math.log10(Math.max(mag2, 1e-18));
    }

    static double highShelf(double f, double fc, double gainDb, double slope) {
        return rbjShelfDb(f, fc, gainDb, slope, true, true);
    }

    static double lowShelf(double f, double fc, double gainDb, double slope) {
        return rbjShelfDb(f, fc, gainDb, slope, true, false);
    }

    static double hpfDb(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        if (f < 1.0) return -24.0;
        double r = fc / f;
        double r8 = r * r; r8 *= r8; r8 *= r8; // 4阶 Butterworth: (fc/f)^8
        double mag = 1.0 / Math.sqrt(1.0 + r8);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    /**
     * 单调三次 Hermite 样条（PCHIP，Fritsch-Carlson）在 log2(f) 空间平滑插值
     * 保证精确穿过用户设定点且绝不产生过冲振铃。
     */
    static float[] buildPchipLogCurve(float[] ptFreq, float[] ptGain, float[] evalFreq) {
        int n = ptFreq.length;
        float[] out = new float[evalFreq.length];
        if (n == 0) return out;
        if (n == 1) {
            Arrays.fill(out, ptGain[0]);
            return out;
        }
        double[] x = new double[n];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = Math.log(Math.max(ptFreq[i], 20.0)) / Math.log(2.0);
            y[i] = ptGain[i];
        }
        double[] h = new double[n - 1];
        double[] d = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = Math.max(1e-6, x[i + 1] - x[i]);
            d[i] = (y[i + 1] - y[i]) / h[i];
        }
        double[] m = new double[n];
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] <= 0.0) {
                m[i] = 0.0;
            } else {
                double w1 = 2.0 * h[i] + h[i - 1];
                double w2 = h[i] + 2.0 * h[i - 1];
                m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
            }
        }
        for (int k = 0; k < evalFreq.length; k++) {
            double xq = Math.log(Math.max(evalFreq[k], 20.0)) / Math.log(2.0);
            if (xq <= x[0]) {
                out[k] = (float) y[0];
            } else if (xq >= x[n - 1]) {
                out[k] = (float) y[n - 1];
            } else {
                int i = 0;
                while (i < n - 2 && xq > x[i + 1]) i++;
                double t = (xq - x[i]) / h[i];
                double t2 = t * t, t3 = t2 * t;
                double h00 = 2 * t3 - 3 * t2 + 1;
                double h10 = t3 - 2 * t2 + t;
                double h01 = -2 * t3 + 3 * t2;
                double h11 = t3 - t2;
                double val = h00 * y[i] + h10 * h[i] * m[i] + h01 * y[i + 1] + h11 * h[i] * m[i + 1];
                out[k] = (float) clamp((float) val, -24f, 15f);
            }
        }
        return out;
    }

    /** 一次完整的声学计算快照（供写入 DynamicsProcessing 与生成 status.json） */
    static final class ComputedDsp {
        int frameMs;
        int bandCount;
        float binWidthHz;
        boolean rawStaircase;
        float[] cutoffs;
        float[] centers;
        float[] preCh0;
        float[] preCh1;
        float[] postCh0;
        float[] postCh1;
        float inputGainDb;
        float inputGainDbCh0;
        float inputGainDbCh1;
        float effectiveHpfHz;
        float bassCutDb;
        float lowFactor;
        float hiFactor;
        int modeCh0;
        int modeCh1;
        boolean mbcEnabled;
        boolean deEsserEnabled;
        float hpPreampDb;
        List<float[]> mbcBands; // [cut, thr, ratio, att, rel, knee, preG, postG]
        boolean limEnabled;
        float limThresholdDb;
        float limRatio;
        float limAttackMs;
        float limReleaseMs;
        boolean swapped;       // true = 180/270度 HAL 镜像声道
        boolean isLandscape;   // true = 90/270度 横屏
        boolean externalRoute; // true = 耳机/外接音频纯净直通（跳过扬声器物理校准）
        boolean canUseNative;
        List<float[]> biquadsCh0; // [freq, gainDb, q, type]
        List<float[]> biquadsCh1;

        String archKey() {
            return frameMs + ":" + bandCount + ":" + (mbcEnabled ? mbcBands.size() : 0)
                    + ":" + (rawStaircase ? 1 : 0) + ":" + (limEnabled ? 1 : 0);
        }
    }

    static double preEqPhysicalDb(double f, int speakerMode, double hpfFc) {
        return preEqPhysicalDb(f, speakerMode, hpfFc, "k1_evo");
    }

    static void appendPreEqBiquads(List<float[]> dst, int speakerMode, String preset) {
        // v3.3 Dayton Audio iMM-6 (SN 99-23428, 256点官方校准) 30cm 3x同步平均 + 双窗去反射实测物理校准
        // 统一覆盖全部预设（含 k1_evo）：将原厂 220-10kHz 左右声道差 RMS 由 4.13 dB 压降至 1.46 dB，
        // 同时削平 3 kHz 硬件共振峰 (+4.7 dB) 并填平 4.5 kHz (-2.9 dB) / 6.5 kHz (-2.1 dB) 凹陷
        if (speakerMode == 1) { // 物理上扬 1012 (Ch0/L)
            dst.add(new float[]{420f,    2.8f, 0.85f, 0f});
            dst.add(new float[]{1020f,   1.5f, 1.40f, 0f});
            dst.add(new float[]{3000f,  -2.2f, 2.00f, 0f});
            dst.add(new float[]{4550f,   3.4f, 1.75f, 0f});
            dst.add(new float[]{6600f,  -1.5f, 1.90f, 0f});
            dst.add(new float[]{10100f,  3.0f, 2.20f, 0f});
        } else if (speakerMode == 2) { // 物理下扬 1115E (Ch1/R)
            dst.add(new float[]{420f,   -2.6f, 0.85f, 0f});
            dst.add(new float[]{1020f,  -2.5f, 1.40f, 0f});
            dst.add(new float[]{3000f,  -4.8f, 1.90f, 0f});
            dst.add(new float[]{4550f,   2.8f, 1.75f, 0f});
            dst.add(new float[]{6600f,   3.4f, 1.65f, 0f});
            dst.add(new float[]{10100f, -2.8f, 2.20f, 0f});
            dst.add(new float[]{13200f,  3.2f, 1.05f, 6f}); // HS_SLOPE
        } else { // 对称模式 (asym=off)
            dst.add(new float[]{3000f,  -3.5f, 1.95f, 0f});
            dst.add(new float[]{4550f,   3.1f, 1.75f, 0f});
            dst.add(new float[]{6600f,   1.0f, 1.75f, 0f});
        }
    }

    static double evalBiquadSpecDb(double f, float[] b) {
        int t = (int) b[3];
        if (t == 0) return bell(f, b[0], b[1], b[2]);
        if (t == 1) return rbjShelfDb(f, b[0], b[1], b[2], false, false);
        if (t == 2) return rbjShelfDb(f, b[0], b[1], b[2], false, true);
        if (t == 5) return rbjShelfDb(f, b[0], b[1], b[2], true, false);
        if (t == 6) return rbjShelfDb(f, b[0], b[1], b[2], true, true);
        if (t == 3) return hpf2Db(f, b[0]);
        if (t == 4) return lpfDb(f, b[0]);
        return 0.0;
    }

    static double preEqPhysicalDb(double f, int speakerMode, double hpfFc, String preset) {
        // v3.3 iMM-6 (99-23428) 实测物理校准（统一覆盖全部预设含 k1_evo）
        double fc = (hpfFc > 1.0 && speakerMode == 1) ? (hpfFc + 10.0) : hpfFc;
        double g = hpfDb(f, fc);
        if (speakerMode == 1) {
            return g + bell(f, 420.0, 2.8, 0.85) + bell(f, 1020.0, 1.5, 1.40)
                    + bell(f, 3000.0, -2.2, 2.00) + bell(f, 4550.0, 3.4, 1.75)
                    + bell(f, 6600.0, -1.5, 1.90) + bell(f, 10100.0, 3.0, 2.20);
        } else if (speakerMode == 2) {
            return g + bell(f, 420.0, -2.6, 0.85) + bell(f, 1020.0, -2.5, 1.40)
                    + bell(f, 3000.0, -4.8, 1.90) + bell(f, 4550.0, 2.8, 1.75)
                    + bell(f, 6600.0, 3.4, 1.65) + bell(f, 10100.0, -2.8, 2.20)
                    + highShelf(f, 13200.0, 3.2, 1.05);
        }
        return g + bell(f, 3000.0, -3.5, 1.95) + bell(f, 4550.0, 3.1, 1.75)
                + bell(f, 6600.0, 1.0, 1.75);
    }

    static double lpfDb(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        double r = Math.max(f, 1.0) / fc;
        double r4 = r * r; r4 *= r4; // 2阶 Butterworth
        double mag = 1.0 / Math.sqrt(1.0 + r4);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    static double hpf2Db(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        if (f < 1.0) return -24.0;
        double r = fc / f;
        double r4 = r * r; r4 *= r4; // 2阶 Butterworth
        double mag = 1.0 / Math.sqrt(1.0 + r4);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    /** 精确求值全频参数均衡 PEQ（所有 PK/LS/HS/HP/LP 滤波器叠加） */
    static float[] evalPeqCurve(float[] freq, float[] gain, float[] q, int[] type, float[] evalFreq) {
        float[] out = new float[evalFreq.length];
        for (int k = 0; k < evalFreq.length; k++) {
            double f = evalFreq[k];
            double sum = 0.0;
            for (int i = 0; i < freq.length; i++) {
                double fc = freq[i];
                double g = gain[i];
                double qi = q[i];
                int t = type[i];
                if (t == 0) {
                    if (Math.abs(g) > 1e-4) sum += bell(f, fc, g, qi);
                } else if (t == 1) {
                    if (Math.abs(g) > 1e-4) sum += rbjShelfDb(f, fc, g, qi, false, false);
                } else if (t == 2) {
                    if (Math.abs(g) > 1e-4) sum += rbjShelfDb(f, fc, g, qi, false, true);
                } else if (t == 3) {
                    sum += hpf2Db(f, fc);
                } else if (t == 4) {
                    sum += lpfDb(f, fc);
                }
            }
            out[k] = clamp((float) sum, -24f, 15f);
        }
        return out;
    }

    static void appendPostPresetBiquads(List<float[]> dst, String preset) {
        switch (preset) {
            case "bass":
                // 澎湃低音（v3.3 iMM-6 实测重构）：充沛 185/330Hz 暖厚低频基底 + 柔化 3.2k/9.5k 耐听不刺
                dst.add(new float[]{185f,   6.2f, 0.95f, 0f});
                dst.add(new float[]{330f,   3.6f, 1.05f, 0f});
                dst.add(new float[]{950f,  -1.4f, 1.40f, 0f});
                dst.add(new float[]{3200f, -1.8f, 1.50f, 0f});
                dst.add(new float[]{9500f, -2.6f, 1.10f, 6f});
                break;
            case "balanced":
                // 均衡自然（v3.3 iMM-6 监听平直）：1k-10kHz ±1.2 dB 准监听平直 + 补厚 210/420Hz 暖度区 + 零 3kHz 刺耳峰
                dst.add(new float[]{210f,   4.2f, 0.95f, 0f});
                dst.add(new float[]{420f,   2.2f, 1.05f, 0f});
                dst.add(new float[]{950f,  -0.8f, 1.50f, 0f});
                dst.add(new float[]{3000f, -0.8f, 2.00f, 0f});
                dst.add(new float[]{8800f,  1.4f, 1.40f, 0f});
                dst.add(new float[]{12500f, 1.6f, 1.15f, 6f});
                break;
            case "punch":
                // 高能饱满（v3.3 iMM-6 V-Shape 现场）：紧实鼓点 + 中频微凹拉宽声场 + 4.8k-12.5k 通透空气感（压住 3kHz 不过冲）
                dst.add(new float[]{190f,   6.0f, 1.00f, 0f});
                dst.add(new float[]{340f,   2.6f, 1.10f, 0f});
                dst.add(new float[]{1000f, -2.2f, 1.20f, 0f});
                dst.add(new float[]{4800f,  2.4f, 1.50f, 0f});
                dst.add(new float[]{8800f,  3.6f, 1.40f, 0f});
                dst.add(new float[]{12500f, 3.0f, 1.15f, 6f});
                break;
            case "airy":
                dst.add(new float[]{180f, -2.8f, 0.85f, 0f});
                dst.add(new float[]{330f, -1.6f, 1.05f, 0f});
                dst.add(new float[]{800f, 0.5f, 1.35f, 0f});
                dst.add(new float[]{2750f, -0.7f, 1.55f, 0f});
                dst.add(new float[]{5200f, 0.7f, 1.30f, 0f});
                dst.add(new float[]{9200f, 1.1f, 1.25f, 0f});
                break;
            case "vocal":
                // 清澈人声（v3.3 iMM-6 实测聚焦）：收紧低频轰鸣 + 1.7k-2.55k 顺滑口型结像 + 6.5k/11k 去齿音零疲劳
                dst.add(new float[]{185f,  -1.8f, 1.05f, 0f});
                dst.add(new float[]{420f,  -1.2f, 1.25f, 0f});
                dst.add(new float[]{1700f,  2.6f, 1.25f, 0f});
                dst.add(new float[]{2550f,  2.2f, 1.45f, 0f});
                dst.add(new float[]{6500f, -2.8f, 1.60f, 0f});
                dst.add(new float[]{11000f,-3.0f, 1.15f, 6f});
                break;
            case "k1_evo":
            default:
                // K1 进化版（v3.3 iMM-6 实测重构）：继承紧实低频弹性与 Hi-Fi 通透空气感，彻底消除旧版 750Hz 中低频空洞与 3kHz 过冲
                dst.add(new float[]{195f,   5.4f, 1.10f, 0f});
                dst.add(new float[]{380f,   1.8f, 1.15f, 0f});
                dst.add(new float[]{780f,  -1.6f, 1.60f, 0f});
                dst.add(new float[]{2150f,  2.0f, 1.35f, 0f});
                dst.add(new float[]{3050f, -0.6f, 2.10f, 0f});
                dst.add(new float[]{4600f,  1.6f, 1.80f, 0f});
                dst.add(new float[]{8400f,  3.2f, 1.50f, 0f});
                dst.add(new float[]{12800f, 2.4f, 1.20f, 6f});
                break;
        }
    }

    static double postEqPresetDb(double f, String preset) {
        switch (preset) {
            case "bass":
                return bell(f, 185.0, 6.2, 0.95) + bell(f, 330.0, 3.6, 1.05) + bell(f, 950.0, -1.4, 1.40)
                        + bell(f, 3200.0, -1.8, 1.50) + highShelf(f, 9500.0, -2.6, 1.10);
            case "balanced":
                return bell(f, 210.0, 4.2, 0.95) + bell(f, 420.0, 2.2, 1.05) + bell(f, 950.0, -0.8, 1.50)
                        + bell(f, 3000.0, -0.8, 2.00) + bell(f, 8800.0, 1.4, 1.40)
                        + highShelf(f, 12500.0, 1.6, 1.15);
            case "punch":
                return bell(f, 190.0, 6.0, 1.00) + bell(f, 340.0, 2.6, 1.10) + bell(f, 1000.0, -2.2, 1.20)
                        + bell(f, 4800.0, 2.4, 1.50) + bell(f, 8800.0, 3.6, 1.40)
                        + highShelf(f, 12500.0, 3.0, 1.15);
            case "airy":
                return bell(f, 180, -2.8, 0.85)
                        + bell(f, 330, -1.6, 1.05)
                        + bell(f, 800, 0.5, 1.35)
                        + bell(f, 2750, -0.7, 1.55)
                        + bell(f, 5200, 0.7, 1.30)
                        + bell(f, 9200, 1.1, 1.25);
            case "vocal":
                return bell(f, 185.0, -1.8, 1.05) + bell(f, 420.0, -1.2, 1.25) + bell(f, 1700.0, 2.6, 1.25)
                        + bell(f, 2550.0, 2.2, 1.45) + bell(f, 6500.0, -2.8, 1.60)
                        + highShelf(f, 11000.0, -3.0, 1.15);
            case "k1_evo":
            default:
                return bell(f, 195.0, 5.4, 1.10) + bell(f, 380.0, 1.8, 1.15) + bell(f, 780.0, -1.6, 1.60)
                        + bell(f, 2150.0, 2.0, 1.35) + bell(f, 3050.0, -0.6, 2.10) + bell(f, 4600.0, 1.6, 1.80)
                        + bell(f, 8400.0, 3.2, 1.50) + highShelf(f, 12800.0, 2.4, 1.20);
        }
    }

    static ComputedDsp computeDsp(EngineConfig cfg, int volIdx, int maxVol, int rotation) {
        return computeDsp(cfg, volIdx, maxVol, rotation, false, false);
    }

    static ComputedDsp computeDsp(EngineConfig cfg, int volIdx, int maxVol, int rotation, boolean externalRoute) {
        return computeDsp(cfg, volIdx, maxVol, rotation, externalRoute, false);
    }

    static ComputedDsp computeDsp(EngineConfig cfg, int volIdx, int maxVol, int rotation, boolean externalRoute, boolean dolbySpeakerActive) {
        ComputedDsp out = new ComputedDsp();
        out.frameMs = cfg.frameMs;
        out.externalRoute = externalRoute;
        // 旋转 180(2) 或 270(3) 度时，OnePlus 13 HAL 会执行声道对调（仅内置扬声器需要镜像补偿）
        out.swapped = !externalRoute && (rotation == 2 || rotation == 3);
        out.isLandscape = !externalRoute && (rotation == 1 || rotation == 3);

        // 归一化音量到 0..160 标尺
        float v160 = (maxVol > 0) ? (volIdx * 160f / maxVol) : 110f;
        v160 = clamp(v160, 0f, 160f);

        // ---- 1. 软推力与音量自适应参数 ----
        float driveIn = externalRoute ? 0.0f : ((cfg.drive == 0) ? 0.0f : (cfg.drive == 1 ? 1.5f : 2.8f));
        float driveMk = externalRoute ? 0.0f : ((cfg.drive == 0) ? -1.0f : (cfg.drive == 1 ? 0.0f : 1.2f));
        if (!externalRoute && "punch".equals(cfg.preset)) {
            driveIn += 0.6f;
            driveMk += 0.6f;
        }
        float baseHpf = externalRoute ? 0f : cfg.hpfHz;
        if (!externalRoute && "vocal".equals(cfg.preset) && baseHpf > 0f && baseHpf < 135f) {
            baseHpf = 135f;
        } else if (!externalRoute && "bass".equals(cfg.preset) && baseHpf > 95f) {
            baseHpf = Math.max(95f, baseHpf - 20f); // 澎湃低音模式放宽下潜至 95Hz，仍过滤无效直流
        }

        float effHpf = baseHpf;
        float effInGain = driveIn;
        float effLimThr = externalRoute ? -1.0f : -3.0f;
        float lowFactor = 0f;
        float hiFactor = 0f;

        if (cfg.volAdapt) {
            if (v160 < 95f) {
                lowFactor = clamp((95f - v160) / 65f, 0f, 1f);
                effInGain += 2.2f * lowFactor;
                effLimThr = -2.5f;
            } else if (v160 > 102f) {
                hiFactor = clamp((v160 - 102f) / 58f, 0f, 1f);
                if (effHpf > 0f) effHpf += ("bass".equals(cfg.preset) ? 38f : 28f) * hiFactor;
                effInGain -= ("bass".equals(cfg.preset) ? 1.8f : 1.6f) * hiFactor;
                effLimThr = -3.0f - ("bass".equals(cfg.preset) ? 6.5f : 6.0f) * hiFactor;
            }
        }
        // 外放同时开启杜比全景声时：仅做 -1.5dB 透明余量保护以抵消 volmax-boost(+1.5dB)，不砍频响、不发闷
        if (!externalRoute && dolbySpeakerActive) {
            effInGain -= 1.5f;
        }
        if ("night".equals(cfg.mbcMode) && cfg.mbcEnabled) {
            effLimThr = Math.max(-10.5f, effLimThr - 1.8f);
        }
        // 横/竖屏独立声道平衡（对称 ±0.5*bal，保持总响度与动态余量稳定）
        // 横屏下 ch0 始终为观感左侧（HAL 已处理 270° 镜像）；竖屏下正值偏向物理上扬 1012
        float balDeltaCh0 = out.isLandscape
                ? (0.5f * cfg.landscapeBalance(rotation, externalRoute))
                : ((out.swapped ? -0.5f : 0.5f) * cfg.balPort);
        out.inputGainDb = effInGain;
        out.inputGainDbCh0 = clamp(effInGain + balDeltaCh0, -20f, 14f);
        out.inputGainDbCh1 = clamp(effInGain - balDeltaCh0, -20f, 14f);
        out.effectiveHpfHz = effHpf;
        out.lowFactor = lowFactor;
        out.hiFactor = hiFactor;

        // ---- 2. Limiter 参数（耳机/外接模式彻底关闭防削波与限幅器，只保留杜比增益与纯净 EQ） ----
        if (externalRoute) {
            out.limEnabled = false;
            out.limThresholdDb = 0f;
            out.inputGainDb = 0f;
            out.inputGainDbCh0 = 0f;
            out.inputGainDbCh1 = 0f;
        } else if (cfg.limiterOverride) {
            out.limEnabled = cfg.limiterEnabled;
            out.limThresholdDb = cfg.limiterThreshold;
        } else {
            out.limEnabled = true;
            out.limThresholdDb = effLimThr;
        }
        out.limRatio = 16.0f;
        out.limAttackMs = 1.5f;
        out.limReleaseMs = 50.0f;

        // ---- 3. MBC 多段软拐点压缩 & 独立动态去齿音（耳机/外接模式彻底关闭） ----
        out.deEsserEnabled = !externalRoute && cfg.deEsser;
        out.mbcBands = new ArrayList<>();
        if (!externalRoute && cfg.mbcEnabled) {
            if (!cfg.customMbc.isEmpty()) {
                out.mbcBands.addAll(cfg.customMbc);
            } else if ("night".equals(cfg.mbcMode)) {
                // 夜间均衡：收窄动态范围，低声对白听得清、突发爆炸/重鼓不吵人
                out.mbcBands.add(new float[]{280f,   -26.0f, 3.6f, 5.0f,  90.0f, 10.0f, 0f, 1.2f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{900f,   -28.0f, 3.8f, 6.0f, 100.0f, 10.0f, 0f, 0.6f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{3600f,  -26.0f, 3.8f, 4.0f,  85.0f, 12.0f, 0f, 2.6f + driveMk * 0.5f});
                out.mbcBands.add(new float[]{6800f,  -27.0f, 4.2f, 2.0f,  60.0f,  8.0f, 0f, 0.4f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{24000f, -28.0f, 3.5f, 3.0f,  75.0f,  8.0f, 0f, 0.6f + driveMk * 0.2f});
            } else if ("cinema".equals(cfg.mbcMode)) {
                // 影院对白：突出 900-3600Hz 电影人声，10ms 放过低频冲击同时稳住大动态峰值
                out.mbcBands.add(new float[]{280f,   -19.5f, 3.0f, 10.0f, 85.0f,  8.0f, 0f, 2.2f + driveMk * 0.6f});
                out.mbcBands.add(new float[]{900f,   -23.5f, 2.8f,  7.0f, 85.0f,  9.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{3600f,  -21.0f, 2.6f,  4.5f, 80.0f, 11.0f, 0f, 3.4f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{6800f,  -20.0f, 3.2f,  2.2f, 50.0f,  7.0f, 0f, 0.8f + driveMk * 0.3f});
                out.mbcBands.add(new float[]{24000f, -22.0f, 2.4f,  3.5f, 65.0f,  8.0f, 0f, 1.2f + driveMk * 0.4f});
            } else if ("bass".equals(cfg.preset)) {
                // 澎湃低音专用 5 段 MBC：低频 8ms 放过鼓头瞬态 + +2.8dB 弹性补偿
                out.mbcBands.add(new float[]{280f,   -16.5f, 2.3f, 8.0f, 70.0f,  8.0f, 0f, 2.8f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{900f,   -22.0f, 2.5f, 8.0f, 80.0f,  8.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{3600f,  -16.5f, 2.0f, 6.0f, 75.0f, 10.0f, 0f, 1.8f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{6800f,  -19.0f, 2.8f, 2.5f, 45.0f,  6.0f, 0f, 0.8f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{24000f, -21.0f, 2.0f, 4.0f, 60.0f,  8.0f, 0f, 1.0f + driveMk * 0.5f});
            } else if ("k1_evo".equals(cfg.preset)) {
                // K1 进化版保留原版人声/高频推力 MBC 染色
                out.mbcBands.add(new float[]{280f,   -17.0f, 2.2f, 6.0f, 65.0f,  8.0f, 0f, 1.8f + driveMk * 0.7f});
                out.mbcBands.add(new float[]{900f,   -22.0f, 2.5f, 8.0f, 80.0f,  8.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{3600f,  -16.5f, 2.0f, 6.0f, 75.0f, 10.0f, 0f, 2.2f + driveMk * 1.0f});
                out.mbcBands.add(new float[]{6800f,  -19.0f, 2.8f, 2.5f, 45.0f,  6.0f, 0f, 1.0f + driveMk * 0.5f});
                out.mbcBands.add(new float[]{24000f, -21.0f, 2.0f, 4.0f, 60.0f,  8.0f, 0f, 1.5f + driveMk * 0.6f});
            } else {
                // 非 K1 预设：中性透明 5 段软拐点 MBC（仅做动态稳态与去齿音，不叠 K1 音色偏置）
                out.mbcBands.add(new float[]{280f,   -17.0f, 2.2f, 6.0f, 65.0f,  8.0f, 0f, 0.5f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{920f,   -22.0f, 2.4f, 8.0f, 80.0f,  8.0f, 0f, 0.0f + driveMk * 0.3f});
                out.mbcBands.add(new float[]{3600f,  -16.5f, 2.0f, 6.0f, 75.0f, 10.0f, 0f, 0.4f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{6800f,  -19.0f, 2.8f, 2.5f, 45.0f,  6.0f, 0f, 0.0f + driveMk * 0.3f});
                out.mbcBands.add(new float[]{24000f, -21.0f, 2.0f, 4.0f, 60.0f,  8.0f, 0f, 0.4f + driveMk * 0.4f});
            }
            out.mbcEnabled = !out.mbcBands.isEmpty();
        } else {
            out.mbcEnabled = false;
        }

        // ---- 4. PreEq & PostEq ----
        boolean rawCustom = isCustomPreset(cfg.preset) && !cfg.customIsPeq && !cfg.smoothCustom && cfg.customFreq.length > 0;
        if (rawCustom) {
            // 原版硬台阶直通模式（便于与 v1.2 A/B 盲听对比）
            out.rawStaircase = true;
            int n = cfg.customFreq.length;
            out.bandCount = n;
            out.binWidthHz = 48000f / ((cfg.frameMs <= 12) ? 512f : (cfg.frameMs >= 30 ? 2048f : 1024f));
            out.cutoffs = Arrays.copyOf(cfg.customFreq, n);
            out.centers = Arrays.copyOf(cfg.customFreq, n);
            out.preCh0 = new float[n];
            out.preCh1 = new float[n];
            out.postCh0 = Arrays.copyOf(cfg.customGain, n);
            out.postCh1 = Arrays.copyOf(cfg.customGain, n);
            if (externalRoute) {
                out.effectiveHpfHz = 0f;
                float maxBoost = 0f;
                for (int i = 0; i < n; i++) {
                    if (out.postCh0[i] > maxBoost) maxBoost = out.postCh0[i];
                    if (out.postCh1[i] > maxBoost) maxBoost = out.postCh1[i];
                }
                float preamp = (maxBoost > 0.05f) ? -clamp(maxBoost, 0f, 14f) : 0f;
                out.hpPreampDb = preamp;
                out.inputGainDb = preamp;
                out.inputGainDbCh0 = preamp;
                out.inputGainDbCh1 = preamp;
            }
            return out;
        }

        out.rawStaircase = false;
        FreqGrid grid = new FreqGrid(cfg.frameMs);
        int n = grid.bandCount;
        out.bandCount = n;
        out.binWidthHz = grid.binWidthHz;
        out.cutoffs = grid.cutoffHz;
        out.centers = grid.centerHz;
        out.preCh0 = new float[n];
        out.preCh1 = new float[n];
        out.postCh0 = new float[n];
        out.postCh1 = new float[n];

        float[] customInterp = null;
        if (isCustomPreset(cfg.preset) && cfg.customFreq.length > 0) {
            if (cfg.customIsPeq) {
                customInterp = evalPeqCurve(cfg.customFreq, cfg.customGain, cfg.customQ, cfg.customType, grid.centerHz);
            } else {
                customInterp = buildPchipLogCurve(cfg.customFreq, cfg.customGain, grid.centerHz);
            }
        }

        // 决定 Ch0 与 Ch1 对应的物理喇叭（0=对称/外接, 1=上扬1012, 2=下扬1115E）
        int modeCh0 = (externalRoute || !cfg.asym) ? 0 : (out.swapped ? 2 : 1);
        int modeCh1 = (externalRoute || !cfg.asym) ? 0 : (out.swapped ? 1 : 2);
        out.modeCh0 = modeCh0;
        out.modeCh1 = modeCh1;
        out.canUseNative = !externalRoute && !(isCustomPreset(cfg.preset) && !cfg.customIsPeq && cfg.customFreq.length > 0);
        out.biquadsCh0 = new ArrayList<>();
        out.biquadsCh1 = new ArrayList<>();
        if (!externalRoute && (customInterp == null || cfg.asym)) {
            appendPreEqBiquads(out.biquadsCh0, modeCh0, cfg.preset);
            appendPreEqBiquads(out.biquadsCh1, modeCh1, cfg.preset);
        }
        List<float[]> sharedPost = new ArrayList<>();
        if (customInterp != null && cfg.customIsPeq) {
            for (int i = 0; i < cfg.customFreq.length; i++) {
                sharedPost.add(new float[]{cfg.customFreq[i], cfg.customGain[i], cfg.customQ[i], (float) cfg.customType[i]});
            }
        } else if (customInterp == null) {
            appendPostPresetBiquads(sharedPost, cfg.preset);
        }
        boolean isK1 = "k1_evo".equals(cfg.preset);
        float adaptLoF = isK1 ? 185f : ("bass".equals(cfg.preset) ? 180f : 210f);
        float adaptHiF = isK1 ? 8200f : 9000f;
        float adaptCutLoF = isK1 ? 175f : ("bass".equals(cfg.preset) ? 170f : 200f);
        float adaptCutHiF = isK1 ? 8000f : 9000f;
        if (lowFactor > 0f) {
            sharedPost.add(new float[]{adaptLoF, lowFactor * ("bass".equals(cfg.preset) ? 2.2f : 2.5f), 1.1f, 0f});
            sharedPost.add(new float[]{adaptHiF, lowFactor * 1.4f, 1.2f, 0f});
        } else if (hiFactor > 0f) {
            sharedPost.add(new float[]{adaptCutLoF, -hiFactor * ("bass".equals(cfg.preset) ? 2.8f : 2.2f), 1.1f, 0f});
            sharedPost.add(new float[]{adaptCutHiF, -hiFactor * 1.6f, 1.35f, 0f});
            sharedPost.add(new float[]{3000f, -hiFactor * (isK1 ? 1.4f : 1.1f), 1.9f, 0f});
        }
        // PJZ110 双扬 250 Hz 定频实测，高音量时减少三次谐波。
        if (!externalRoute && cfg.volAdapt && isBuiltinPreset(cfg.preset)) {
            float limit = "airy".equals(cfg.preset) ? 1.5f : "vocal".equals(cfg.preset) ? 2f :
                    "balanced".equals(cfg.preset) ? 5f : 6f;
            out.bassCutDb = limit * clamp((v160 - 72f) / 48f, 0f, 1f);
            if (out.bassCutDb > 0f) sharedPost.add(new float[]{250f, -out.bassCutDb, 1.8f, 0f});
        }
        if (Math.abs(cfg.bassTrim) > 0.01f) sharedPost.add(new float[]{190f, cfg.bassTrim, 1.05f, 0f});
        if (Math.abs(cfg.midTrim) > 0.01f) sharedPost.add(new float[]{2200f, cfg.midTrim, 0.85f, 0f});
        if (Math.abs(cfg.trebleTrim) > 0.01f) sharedPost.add(new float[]{6500f, cfg.trebleTrim, 1.0f, 6f});
        // Never omit a user's filter, a channel correction or the high-volume attenuation.
        if (Math.max(out.biquadsCh0.size(),out.biquadsCh1.size()) + sharedPost.size() > NATIVE_MAX_BIQUADS
                || (out.mbcEnabled && out.mbcBands.size() > NATIVE_MAX_MBC)) out.canUseNative = false;
        for (float[] b : sharedPost) {
            if (out.biquadsCh0.size() < NATIVE_MAX_BIQUADS) out.biquadsCh0.add(b);
            if (out.biquadsCh1.size() < NATIVE_MAX_BIQUADS) out.biquadsCh1.add(b);
        }

        for (int i = 0; i < n; i++) {
            double f = grid.centerHz[i];

            // PreEq：物理喇叭校正（耳机/外接模式完全直通 0 dB；扬声器下开启校准时自定义槽位同样接入双麦校准）
            if (externalRoute) {
                out.preCh0[i] = 0f;
                out.preCh1[i] = 0f;
            } else if (customInterp != null && !cfg.asym) {
                double hp = clamp((float) hpfDb(f, effHpf), -24f, 12f);
                out.preCh0[i] = (float) hp;
                out.preCh1[i] = (float) hp;
            } else {
                out.preCh0[i] = (float) clamp((float) preEqPhysicalDb(f, modeCh0, effHpf, cfg.preset), -24f, 12f);
                out.preCh1[i] = (float) clamp((float) preEqPhysicalDb(f, modeCh1, effHpf, cfg.preset), -24f, 12f);
            }

            // PostEq：音乐调音 + ISO-226 音量自适应 + 三频快调
            double post = (customInterp != null) ? customInterp[i] : postEqPresetDb(f, cfg.preset);
            post -= bell(f, 250.0, out.bassCutDb, 1.8);
            if (lowFactor > 0f) {
                post += lowFactor * (bell(f, adaptLoF, "bass".equals(cfg.preset) ? 2.2 : 2.5, 1.1)
                        + bell(f, adaptHiF, 1.4, 1.2));
            } else if (hiFactor > 0f) {
                post -= hiFactor * (bell(f, adaptCutLoF, "bass".equals(cfg.preset) ? 2.8 : 2.2, 1.1)
                        + bell(f, adaptCutHiF, 1.6, 1.35)
                        + bell(f, 3000.0, isK1 ? 1.4 : 1.1, 1.9));
            }
            if (Math.abs(cfg.bassTrim) > 0.01f) {
                post += bell(f, 190.0, cfg.bassTrim, 1.05);
            }
            if (Math.abs(cfg.midTrim) > 0.01f) {
                post += bell(f, 2200.0, cfg.midTrim, 0.85);
            }
            if (Math.abs(cfg.trebleTrim) > 0.01f) {
                post += highShelf(f, 6500.0, cfg.trebleTrim, 1.0);
            }
            float pf = (float) clamp((float) post, -18f, 14f);
            out.postCh0[i] = pf;
            out.postCh1[i] = pf;
        }
        // 耳机/外接纯净模式：自动前级防削波余量（正增益峰值自动给负 preamp，纯衰减曲线保持 0 dB 零损失）
        if (externalRoute) {
            float maxBoost = 0f;
            for (int i = 0; i < n; i++) {
                if (out.postCh0[i] > maxBoost) maxBoost = out.postCh0[i];
                if (out.postCh1[i] > maxBoost) maxBoost = out.postCh1[i];
            }
            float preamp = (maxBoost > 0.05f) ? -clamp(maxBoost, 0f, 14f) : 0f;
            out.hpPreampDb = preamp;
            out.inputGainDb = preamp;
            out.inputGainDbCh0 = preamp;
            out.inputGainDbCh1 = preamp;
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // DynamicsProcessing 构建与零爆音热更新（含优先级阶梯接管与段数降级兼容）
    // -------------------------------------------------------------------------
    static final class CompatAttachResult {
        final DynamicsProcessing dp;
        final ComputedDsp effectiveDsp;
        final int priority;
        CompatAttachResult(DynamicsProcessing dp, ComputedDsp effectiveDsp, int priority) {
            this.dp = dp;
            this.effectiveDsp = effectiveDsp;
            this.priority = priority;
        }
    }

    static ComputedDsp resampleBandsForCompat(ComputedDsp src, int targetBands) {
        if (src == null || targetBands <= 0 || src.bandCount <= targetBands) return src;
        int n = Math.max(2, targetBands);
        ComputedDsp c = new ComputedDsp();
        c.frameMs = src.frameMs;
        c.bandCount = n;
        c.binWidthHz = src.binWidthHz;
        c.cutoffs = new float[n];
        c.centers = (src.centers != null && src.centers.length == src.bandCount) ? new float[n] : null;
        c.preCh0 = new float[n];
        c.preCh1 = new float[n];
        c.postCh0 = new float[n];
        c.postCh1 = new float[n];
        int lastSrc = src.bandCount - 1;
        for (int i = 0; i < n; i++) {
            int idx = (i == n - 1) ? lastSrc : Math.round((float) i * lastSrc / (n - 1));
            c.cutoffs[i] = src.cutoffs[idx];
            if (c.centers != null) c.centers[i] = src.centers[idx];
            c.preCh0[i] = src.preCh0[idx];
            c.preCh1[i] = src.preCh1[idx];
            c.postCh0[i] = src.postCh0[idx];
            c.postCh1[i] = src.postCh1[idx];
        }
        c.inputGainDb = src.inputGainDb;
        c.inputGainDbCh0 = src.inputGainDbCh0;
        c.inputGainDbCh1 = src.inputGainDbCh1;
        c.effectiveHpfHz = src.effectiveHpfHz;
        c.mbcEnabled = src.mbcEnabled;
        c.mbcBands = src.mbcBands;
        c.limEnabled = src.limEnabled;
        c.limThresholdDb = src.limThresholdDb;
        c.limAttackMs = src.limAttackMs;
        c.limReleaseMs = src.limReleaseMs;
        c.limRatio = src.limRatio;
        c.hiFactor = src.hiFactor;
        c.lowFactor = src.lowFactor;
        c.swapped = src.swapped;
        c.isLandscape = src.isLandscape;
        c.externalRoute = src.externalRoute;
        c.modeCh0 = src.modeCh0;
        c.modeCh1 = src.modeCh1;
        c.canUseNative = src.canUseNative;
        c.rawStaircase = src.rawStaircase;
        c.biquadsCh0 = src.biquadsCh0;
        c.biquadsCh1 = src.biquadsCh1;
        c.bassCutDb = src.bassCutDb;
        c.deEsserEnabled = src.deEsserEnabled;
        c.hpPreampDb = src.hpPreampDb;
        return c;
    }

    static DynamicsProcessing buildEffect(ComputedDsp d) {
        return buildEffectWithPriority(d, 0);
    }

    static DynamicsProcessing buildEffectWithPriority(ComputedDsp d, int priority) {
        int bands = Math.max(1, Math.min(MAX_ENGINE_BANDS, d.bandCount));
        int mbcN = d.mbcEnabled ? d.mbcBands.size() : 0;

        DynamicsProcessing.Config.Builder bb = new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                CHANNELS,
                true, bands,
                mbcN > 0, mbcN,
                true, bands,
                d.limEnabled);
        bb.setPreferredFrameDuration((float) d.frameMs);

        for (int c = 0; c < CHANNELS; c++) {
            float chInGain = (c == 0) ? d.inputGainDbCh0 : d.inputGainDbCh1;
            DynamicsProcessing.Channel ch = new DynamicsProcessing.Channel(
                    chInGain, true, bands, mbcN > 0, mbcN, true, bands, d.limEnabled);

            float[] pre = (c == 0) ? d.preCh0 : d.preCh1;
            float[] post = (c == 0) ? d.postCh0 : d.postCh1;
            ch.getPreEq().setEnabled(true);
            ch.getPostEq().setEnabled(true);
            for (int i = 0; i < bands; i++) {
                ch.getPreEq().setBand(i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], pre[i]));
                ch.getPostEq().setBand(i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], post[i]));
            }
            if (mbcN > 0) {
                ch.getMbc().setEnabled(true);
                for (int i = 0; i < mbcN; i++) {
                    float[] m = d.mbcBands.get(i);
                    ch.getMbc().setBand(i, new DynamicsProcessing.MbcBand(
                            true, m[0], m[3], m[4], m[2], m[1],
                            m[5], -70f, 1f, m[6], m[7]));
                }
            }
            if (d.limEnabled) {
                ch.getLimiter().setEnabled(true);
                ch.getLimiter().setLinkGroup(0); // 立体声联动，防声像偏移
                ch.getLimiter().setAttackTime(d.limAttackMs);
                ch.getLimiter().setReleaseTime(d.limReleaseMs);
                ch.getLimiter().setRatio(d.limRatio);
                ch.getLimiter().setThreshold(d.limThresholdDb);
                ch.getLimiter().setPostGain(0f);
            }
            bb.setChannelTo(c, ch);
        }
        return new DynamicsProcessing(priority, SESSION, bb.build());
    }

    /** 兼容引擎创建：优先按 priority 0 -> 100 -> Integer.MAX_VALUE 接管控制权，若 HAL 拒参则自动降级段数 */
    static CompatAttachResult attachCompatEffect(ComputedDsp d, int preferredBandCap) {
        ComputedDsp base = (preferredBandCap > 0 && d.bandCount > preferredBandCap)
                ? resampleBandsForCompat(d, preferredBandCap) : d;
        int[] prios = new int[] { 0, 100, Integer.MAX_VALUE };
        Throwable lastErr = null;

        // 第一轮：保持完整段数，按优先级阶梯尝试抢回 session 0 控制权（解决 C17 系统音效占用 priority>0）
        for (int prio : prios) {
            DynamicsProcessing cand = null;
            try {
                cand = buildEffectWithPriority(base, prio);
                int rc = cand.setEnabled(true);
                if (rc != AudioEffect.SUCCESS) {
                    boolean ctrl = false;
                    try { ctrl = cand.hasControl(); } catch (Throwable ignored) {}
                    try { cand.release(); } catch (Throwable ignored) {}
                    throw new UnsupportedOperationException("setEnabled=" + rc + " hasControl=" + ctrl);
                }
                return new CompatAttachResult(cand, base, prio);
            } catch (Throwable t) {
                lastErr = t;
                if (cand != null) {
                    try { cand.release(); } catch (Throwable ignored) {}
                }
            }
        }

        // 第二轮：若仍失败（例如新版 HAL 收紧最大段数），自动降级段数 32 -> 16 重试
        int[] fallbackBands = new int[] { 32, 16 };
        for (int fb : fallbackBands) {
            if (base.bandCount <= fb) continue;
            ComputedDsp down = resampleBandsForCompat(d, fb);
            for (int prio : new int[] { Integer.MAX_VALUE, 0 }) {
                DynamicsProcessing cand = null;
                try {
                    cand = buildEffectWithPriority(down, prio);
                    int rc = cand.setEnabled(true);
                    if (rc != AudioEffect.SUCCESS) {
                        try { cand.release(); } catch (Throwable ignored) {}
                        throw new UnsupportedOperationException("setEnabled=" + rc);
                    }
                    return new CompatAttachResult(cand, down, prio);
                } catch (Throwable t) {
                    lastErr = t;
                    if (cand != null) {
                        try { cand.release(); } catch (Throwable ignored) {}
                    }
                }
            }
        }

        if (lastErr instanceof RuntimeException) throw (RuntimeException) lastErr;
        throw new RuntimeException(lastErr != null ? lastErr.getMessage() : "attachCompatEffect failed", lastErr);
    }

    /** 同结构下原地热更新变化参数（差分发送，无需 release/new，完全无爆音中断） */
    static void updateEffectInPlace(DynamicsProcessing dp, ComputedDsp prev, ComputedDsp d) {
        int bands = d.bandCount;
        int mbcN = d.mbcEnabled ? d.mbcBands.size() : 0;
        for (int c = 0; c < CHANNELS; c++) {
            float chIn = (c == 0) ? d.inputGainDbCh0 : d.inputGainDbCh1;
            float pIn = (prev == null) ? Float.NaN : ((c == 0) ? prev.inputGainDbCh0 : prev.inputGainDbCh1);
            if (prev == null || Math.abs(pIn - chIn) > 0.01f) {
                dp.setInputGainbyChannel(c, chIn);
            }
            float[] pre = (c == 0) ? d.preCh0 : d.preCh1;
            float[] post = (c == 0) ? d.postCh0 : d.postCh1;
            float[] pPre = (prev == null) ? null : ((c == 0) ? prev.preCh0 : prev.preCh1);
            float[] pPost = (prev == null) ? null : ((c == 0) ? prev.postCh0 : prev.postCh1);
            for (int i = 0; i < bands; i++) {
                if (pPre == null || Math.abs(pPre[i] - pre[i]) > 0.02f || Math.abs(prev.cutoffs[i] - d.cutoffs[i]) > 0.5f) {
                    dp.setPreEqBandByChannelIndex(c, i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], pre[i]));
                }
                if (pPost == null || Math.abs(pPost[i] - post[i]) > 0.02f || Math.abs(prev.cutoffs[i] - d.cutoffs[i]) > 0.5f) {
                    dp.setPostEqBandByChannelIndex(c, i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], post[i]));
                }
            }
            for (int i = 0; i < mbcN; i++) {
                float[] m = d.mbcBands.get(i);
                float[] pm = (prev != null && prev.mbcBands != null && i < prev.mbcBands.size()) ? prev.mbcBands.get(i) : null;
                boolean mbcDiff = (pm == null);
                if (!mbcDiff) {
                    for (int k = 0; k < m.length; k++) {
                        if (Math.abs(pm[k] - m[k]) > 0.02f) { mbcDiff = true; break; }
                    }
                }
                if (mbcDiff) {
                    dp.setMbcBandByChannelIndex(c, i, new DynamicsProcessing.MbcBand(
                            true, m[0], m[3], m[4], m[2], m[1],
                            m[5], -70f, 1f, m[6], m[7]));
                }
            }
            if (d.limEnabled && (prev == null || Math.abs(prev.limThresholdDb - d.limThresholdDb) > 0.02f
                    || Math.abs(prev.limRatio - d.limRatio) > 0.05f)) {
                dp.setLimiterByChannelIndex(c, new DynamicsProcessing.Limiter(
                        true, true, 0, d.limAttackMs, d.limReleaseMs,
                        d.limRatio, d.limThresholdDb, 0f));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 原生 C++ 时域低延迟 AIDL 引擎桥接 (libspkeqaidl.so, 1.5 ms 前瞻限幅)
    // -------------------------------------------------------------------------
    static final class FlowGuard {
        String sample;
        long changedAt, nextCheck;
        boolean attempted;
        void clear() { sample=null; attempted=false; }
        void reattached() { sample=null; attempted=true; }
        boolean stalled(String frames, long now) {
            if (frames==null) { sample=null; return false; }
            if (!frames.equals(sample)) {
                if (sample!=null) attempted=false;
                sample=frames; changedAt=now;
                return false;
            }
            return !attempted && now-changedAt>=3200 && now>=nextCheck;
        }
        static boolean recoverable(String route) {
            // route.awk only emits a positive IO for a single active media output.
            return route!=null && route.contains("\"mixer\":1") && route.contains("\"spatThread\":0")
                && route.matches(".*\"io\":[1-9][0-9]*,.*");
        }

    }

    static final class NativeBackend {
        final FlowGuard flow = new FlowGuard();
        String counterPath, lastSkipped;
        Process flowCheck;
        long nextSample, nextScan;
        static String flowStatus="idle";
        static String readCounter(String path) {
            try (BufferedReader r = new BufferedReader(new FileReader(path))) {
                String v=r.readLine();
                return v!=null && v.startsWith("SpkEq:") && v.length()==14 ? v.substring(6) : null;
            } catch (Exception ignored) { return null; }
        }
        String sample(long now) {
            if (counterPath!=null) {
                String v=readCounter(counterPath);
                if (v!=null) return v;
                counterPath=null;
            }
            if (now<nextScan) return null;
            nextScan=now+10000;
            String pid=getSystemProp("init.svc_debug_pid.vendor.audio-hal-aidl","");
            if (pid.isEmpty()) return null;
            File[] tasks=new File("/proc/"+pid+"/task").listFiles();
            if (tasks!=null) for (File task:tasks) {
                String path=task+"/comm", v=readCounter(path);
                if(v!=null){ counterPath=path; return v; }
            }
            return null;
        }
        boolean stalled(Object manager) {
            long now=System.nanoTime()/1000000L;
            if (now<nextSample) return false;
            nextSample=now+1000;
            try {
                if (manager==null || !((android.media.AudioManager)manager).isMusicActive()) {
                    cancelCheck(); flow.clear(); flowStatus="idle"; return false;
                }
                String frames=sample(now);
                boolean moving=frames!=null && flow.sample!=null && !frames.equals(flow.sample);
                if (!flow.stalled(frames,now)) {
                    cancelCheck();
                    flowStatus=frames==null ? "unknown" : moving ? "processing" :
                        now-flow.changedAt>=3200 ? "stalled" : "monitoring";
                    return false;
                }
                flowStatus="stalled";
                // Never block the route/volume loop on a dumpsys binder transaction.
                if (flowCheck==null) {
                    flowCheck=new ProcessBuilder("/system/bin/sh","/data/adb/modules/spk_eq_master/bin/spkeq","route-check").start();
                    return false;
                }
                if(flowCheck.isAlive() && now-flow.changedAt<8500) return false;
                flow.nextCheck=now+12000;
                if(flowCheck.isAlive() || flowCheck.exitValue()!=0) { cancelCheck(); return false; }
                String route;
                try(BufferedReader r=new BufferedReader(new InputStreamReader(flowCheck.getInputStream()))) {
                    route=r.readLine();
                }
                cancelCheck();
                if (!frames.equals(sample(now))) return false;
                if (!FlowGuard.recoverable(route)) {
                    if (route!=null && !route.equals(lastSkipped)) {
                        log("IIR 计数停滞，非单路 MIXER，未重挂 "+route);
                        lastSkipped=route;
                    }
                    return false;
                }
                flow.attempted=true;
                flow.nextCheck=now+60000;
                log("IIR 帧计数停滞，单路媒体播放中，重挂一次 "+route);
                return true;
            } catch(Exception ignored) { cancelCheck(); return false; }
        }
        void cancelCheck() {
            if (flowCheck!=null) { flowCheck.destroy(); flowCheck=null; }
        }

        AudioEffect effect = null;
        int seq = 0;
        int failStreak = 0;
        long lastQueryMs = 0;
        boolean cachedRegistered = false;
        long retryAfterMs = 0;
        String lastError = "";

        boolean isRegistered(boolean force) {
            long now = System.currentTimeMillis();
            if (!force && now - lastQueryMs < 8000L) return cachedRegistered;
            lastQueryMs = now;
            try {
                AudioEffect.Descriptor[] list = AudioEffect.queryEffects();
                boolean found = false;
                if (list != null) {
                    for (AudioEffect.Descriptor d : list) {
                        if (d != null && NATIVE_IMPL_UUID.equals(d.uuid)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (found != cachedRegistered) {
                    cachedRegistered = found;
                    if (found) {
                        failStreak = 0;
                        retryAfterMs = 0;
                    }
                }
            } catch (Throwable t) {
                cachedRegistered = false;
            }
            return cachedRegistered;
        }

        static int fnv1a32(byte[] data, int len) {
            int h = 0x811c9dc5;
            for (int i = 0; i < len; i++) {
                h ^= (data[i] & 0xff);
                h *= 0x01000193;
            }
            return h;
        }

        static byte[] encodeParams(EngineConfig cfg, ComputedDsp d, int seqNum) {
            ByteBuffer bb = ByteBuffer.allocate(NATIVE_PARAM_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            int flags = 1; // SPKEQ_FLAG_ENABLED
            if (d.mbcEnabled && d.mbcBands != null && !d.mbcBands.isEmpty()) flags |= (1 << 1);
            if (d.limEnabled) flags |= (1 << 2);
            if (d.isLandscape) flags |= (1 << 3);
            if (d.deEsserEnabled) flags |= (1 << 4); // SPKEQ_FLAG_DEESSER

            bb.putInt(0x53504B33); // "SPK3"
            bb.putInt(1);          // version
            bb.putInt(seqNum);
            bb.putInt(flags);

            bb.putFloat(d.inputGainDbCh0);
            bb.putFloat(d.inputGainDbCh1);
            float hpL = (d.effectiveHpfHz > 1f && d.modeCh0 == 1) ? (d.effectiveHpfHz + 10f) : d.effectiveHpfHz;
            float hpR = (d.effectiveHpfHz > 1f && d.modeCh1 == 1) ? (d.effectiveHpfHz + 10f) : d.effectiveHpfHz;
            bb.putFloat(hpL);
            bb.putFloat(hpR);

            float vb = clamp(cfg.vbass / 100f, 0f, 1f);
            // 高音量自动轻微收敛虚拟低音，防止小喇叭在 140+/160 过载
            if (d.hiFactor > 0f) vb *= (1f - 0.35f * d.hiFactor);
            bb.putFloat(vb);
            bb.putFloat(d.isLandscape ? clamp(cfg.width / 100f, 0f, 1f) : 0f);
            bb.putFloat(d.limThresholdDb);
            bb.putFloat(d.limAttackMs);
            bb.putFloat(d.limReleaseMs);
            bb.putFloat(d.limRatio);

            List<float[]> eqL = (d.biquadsCh0 != null) ? d.biquadsCh0 : Collections.emptyList();
            List<float[]> eqR = (d.biquadsCh1 != null) ? d.biquadsCh1 : Collections.emptyList();
            int nL = Math.min(eqL.size(), NATIVE_MAX_BIQUADS);
            int nR = Math.min(eqR.size(), NATIVE_MAX_BIQUADS);
            int nM = (d.mbcEnabled && d.mbcBands != null) ? Math.min(d.mbcBands.size(), NATIVE_MAX_MBC) : 0;
            bb.putInt(nL);
            bb.putInt(nR);
            bb.putInt(nM);
            bb.putInt(0);

            for (int i = 0; i < NATIVE_MAX_BIQUADS; i++) {
                if (i < nL) {
                    float[] b = eqL.get(i);
                    bb.putFloat(b[0]); bb.putFloat(b[1]); bb.putFloat(b[2]); bb.putInt((int) b[3]);
                } else {
                    bb.putFloat(0f); bb.putFloat(0f); bb.putFloat(1f); bb.putInt(0);
                }
            }
            for (int i = 0; i < NATIVE_MAX_BIQUADS; i++) {
                if (i < nR) {
                    float[] b = eqR.get(i);
                    bb.putFloat(b[0]); bb.putFloat(b[1]); bb.putFloat(b[2]); bb.putInt((int) b[3]);
                } else {
                    bb.putFloat(0f); bb.putFloat(0f); bb.putFloat(1f); bb.putInt(0);
                }
            }
            for (int i = 0; i < NATIVE_MAX_MBC; i++) {
                if (i < nM) {
                    float[] m = d.mbcBands.get(i);
                    for (int k = 0; k < 8; k++) bb.putFloat(m[k]);
                } else {
                    for (int k = 0; k < 8; k++) bb.putFloat(0f);
                }
            }
            byte[] arr = bb.array();
            int crc = fnv1a32(arr, NATIVE_PARAM_BYTES - 4);
            bb.putInt(crc);
            return arr;
        }

        boolean writeParams(EngineConfig cfg, ComputedDsp d) {
            try {
                File out = new File(NATIVE_PARAMS_PATH);
                File parent = out.getParentFile();
                if (parent == null || !parent.isDirectory()) {
                    lastError = "no_vendor_audio_dir";
                    return false;
                }
                int nextSeq = ++seq;
                if (nextSeq <= 0) nextSeq = seq = 1;
                byte[] payload = encodeParams(cfg, d, nextSeq);
                File tmp = new File(NATIVE_PARAMS_PATH + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(payload);
                    fos.getFD().sync();
                }
                try { android.system.Os.chmod(tmp.getAbsolutePath(), 0644); } catch (Throwable ignored) {}
                try { android.system.Os.chown(tmp.getAbsolutePath(), 1041, 1005); } catch (Throwable ignored) {}
                if (!tmp.renameTo(out)) {
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(payload);
                        fos.getFD().sync();
                    }
                    try { android.system.Os.chmod(out.getAbsolutePath(), 0644); } catch (Throwable ignored) {}
                    try { android.system.Os.chown(out.getAbsolutePath(), 1041, 1005); } catch (Throwable ignored) {}
                    tmp.delete();
                }
                return true;
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName() + ":" + t.getMessage();
                return false;
            }
        }

        boolean canAttempt(EngineConfig cfg, ComputedDsp d) {
            if (!"auto".equals(cfg.engineMode)) return false;
            if (!d.canUseNative || d.rawStaircase) return false;
            if (new File(NATIVE_DISABLED_FLAG).exists()) return false;
            if (failStreak >= 1 && System.currentTimeMillis() < retryAfterMs) return false;
            return isRegistered(effect == null && failStreak == 0);
        }

        boolean attach(EngineConfig cfg, ComputedDsp d) {
            releaseEffectOnly();
            if (!writeParams(cfg, d)) {
                recordFailure("writeParams:" + lastError);
                return false;
            }
            try {
                Constructor<AudioEffect> ctor = AudioEffect.class.getConstructor(
                        UUID.class, UUID.class, int.class, int.class);
                AudioEffect fx = ctor.newInstance(NATIVE_TYPE_UUID, NATIVE_IMPL_UUID, 0, SESSION);
                int rc = fx.setEnabled(true);
                if (rc != AudioEffect.SUCCESS) {
                    fx.release();
                    recordFailure("setEnabled=" + rc);
                    return false;
                }
                effect = fx;
                failStreak = 0;
                lastError = "";
                return true;
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                recordFailure(cause.getClass().getSimpleName() + ":" + cause.getMessage());
                return false;
            }
        }

        boolean update(EngineConfig cfg, ComputedDsp d) {
            return writeParams(cfg, d);
        }

        boolean isHealthy() {
            if (effect == null) return false;
            try {
                return effect.getEnabled() && effect.hasControl();
            } catch (Throwable t) {
                return false;
            }
        }

        void recordFailure(String msg) {
            lastError = msg;
            failStreak++;
            retryAfterMs = System.currentTimeMillis() + (failStreak >= 2 ? 30000L : 3000L);
            log("原生引擎暂不可用 (" + msg + ")，自动回退兼容 FFT 引擎");
        }

        void releaseEffectOnly() {
            cancelCheck(); counterPath=null; nextScan=0; flowStatus="idle";
            if (effect != null) {
                try { effect.setEnabled(false); } catch (Throwable ignored) {}
                try { effect.release(); } catch (Throwable ignored) {}
                effect = null;
            }
        }

        void release() {
            flow.clear();
            releaseEffectOnly();
        }
    }

    // -------------------------------------------------------------------------
    // 系统探测（路由 + 媒体音量 + 屏幕旋转 + 活跃播放应用），反射句柄全部缓存
    // -------------------------------------------------------------------------
    // The OpenSL player reports USAGE_MEDIA to AudioService on PJZ110, but
    // AudioFlinger sees USAGE_GAME. Never use the package or channel count alone.
    static final class GamePriority {
        int session;
        long until, nextCheck;
        volatile boolean active;

        static boolean eligible(int route, int mode, String policy, boolean live) {
            return live && route == 8 && mode == 0 && "direct".equals(policy);
        }

        static boolean candidate(int state, int mask, int rate) {
            return state == 2 && rate == 48000 && (mask == 0xc003f || mask == 0x3000fc);
        }

        boolean update(boolean allowed, int id, long now, java.util.function.IntPredicate confirm) {
            if (!allowed) {
                session = 0;
                nextCheck = until = 0;
                return active = false;
            }
            if (id > 0 && session != 0 && session != id) nextCheck = 0;
            if (id > 0 && now >= nextCheck) {
                // One bounded dump on entry, not continuously while games/music play.
                if (confirm.test(id)) {
                    session = id;
                    nextCheck = now + 10000;
                } else {
                    session = 0;
                    nextCheck = now + 1500;
                }
            }
            if (session != 0 && id == session) until = now + 6000;
            else if (session != 0) { session = 0; nextCheck = 0; }
            return active = now < until;
        }

        static boolean confirmed(int id) {
            try {
                Process p = new ProcessBuilder("/system/bin/sh", "-c",
                        "dumpsys -t 1 media.audio_flinger | awk -v gameSession=" + id +
                        " -f /data/adb/modules/spk_eq_master/bin/route.awk").start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    return p.waitFor(1500, TimeUnit.MILLISECONDS) && p.exitValue() == 0 && "1".equals(r.readLine());
                } finally { if (p.isAlive()) p.destroyForcibly(); }
            } catch (Exception ignored) { return false; }
        }
    }

    static final class DeviceProbe {
        android.content.Context sysContext;
        PackageManager pm;
        Object audioManager;
        Object mediaAttrs;
        Method mGetDevicesForAttr;
        Method mGetStreamVolume;
        Method mGetStreamMaxVolume;
        Method mSetStreamVolume;
        Method mGetMode;
        Method mGetActivePlaybackConfigs;
        Method mDevGetType;
        Method mApcGetClientUid;
        Method mApcGetPlayerState;
        Method mApcGetAudioAttributes;
        Method mAaGetUsage;
        boolean apcMethodsChecked = false;

        final Map<Integer, String[]> uidPkgCache = new HashMap<>();
        long lastUidCacheClearMs = 0;

        Object displayObj;
        Method mGetRotation;
        Object powerManager;
        Method mIsInteractive;
        Method mIsMusicActive;
        boolean inited = false;

        void init() {
            if (inited) return;
            inited = true;
            try { android.os.Looper.prepare(); } catch (Throwable ignored) {}
            try {
                Class<?> atCls = Class.forName("android.app.ActivityThread");
                Object at = atCls.getMethod("systemMain").invoke(null);
                android.content.Context ctx =
                        (android.content.Context) atCls.getMethod("getSystemContext").invoke(at);
                sysContext = ctx;
                try { pm = ctx.getPackageManager(); } catch (Throwable ignored) {}

                audioManager = ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
                if (audioManager != null) {
                    Class<?> aaCls = Class.forName("android.media.AudioAttributes");
                    mGetDevicesForAttr = audioManager.getClass().getMethod("getDevicesForAttributes", aaCls);
                    mGetStreamVolume = audioManager.getClass().getMethod("getStreamVolume", int.class);
                    mGetStreamMaxVolume = audioManager.getClass().getMethod("getStreamMaxVolume", int.class);
                    try {
                        mSetStreamVolume = audioManager.getClass().getMethod("setStreamVolume", int.class, int.class, int.class);
                    } catch (Throwable ignored) {}
                    try {
                        mGetMode = audioManager.getClass().getMethod("getMode");
                    } catch (Throwable ignored) {}
                    try {
                        mGetActivePlaybackConfigs = audioManager.getClass().getMethod("getActivePlaybackConfigurations");
                    } catch (Throwable ignored) {}
                    try {
                        mIsMusicActive = audioManager.getClass().getMethod("isMusicActive");
                    } catch (Throwable ignored) {}

                    Object b = Class.forName("android.media.AudioAttributes$Builder").getConstructor().newInstance();
                    b = b.getClass().getMethod("setUsage", int.class).invoke(b, 1);       // USAGE_MEDIA
                    b = b.getClass().getMethod("setContentType", int.class).invoke(b, 2); // CONTENT_TYPE_MUSIC
                    mediaAttrs = b.getClass().getMethod("build").invoke(b);
                }

                // 屏幕旋转探测（用于 180°/270° 声道自动镜像补偿）
                try {
                    Object dm = ctx.getSystemService(android.content.Context.DISPLAY_SERVICE);
                    if (dm != null) {
                        displayObj = dm.getClass().getMethod("getDisplay", int.class).invoke(dm, 0);
                        if (displayObj != null) {
                            mGetRotation = displayObj.getClass().getMethod("getRotation");
                        }
                    }
                } catch (Throwable ignored) {}
                try {
                    powerManager = ctx.getSystemService(android.content.Context.POWER_SERVICE);
                    if (powerManager != null) {
                        mIsInteractive = powerManager.getClass().getMethod("isInteractive");
                    }
                } catch (Throwable ignored) {}

                log("probe ready (AudioManager=" + (audioManager != null)
                        + ", Display=" + (displayObj != null)
                        + ", AppMatch=" + (mGetActivePlaybackConfigs != null && pm != null) + ")");
            } catch (Throwable t) {
                Throwable c = t;
                while (c.getCause() != null) c = c.getCause();
                log("probe init 失败: " + c.getClass().getSimpleName() + ": " + c.getMessage());
            }
        }

        String[] packagesForUid(int uid) {
            if (pm == null || uid <= 0) return null;
            long now = System.currentTimeMillis();
            if (now - lastUidCacheClearMs > 60000L || uidPkgCache.size() > 256) {
                uidPkgCache.clear();
                lastUidCacheClearMs = now;
            }
            if (uidPkgCache.containsKey(uid)) {
                return uidPkgCache.get(uid);
            }
            try {
                String[] pkgs = pm.getPackagesForUid(uid);
                uidPkgCache.put(uid, pkgs);
                return pkgs;
            } catch (Throwable t) {
                return null;
            }
        }

        /** 检测当前正在发声（PLAYER_STATE_STARTED=2）且命中用户规则的应用；无规则时零开销直接跳过 */
        boolean dapPlaybackSafe;
        AppRule findActiveMatchedRule(Map<String, AppRule> rules) {
            dapPlaybackSafe=false;
            if (rules == null || rules.isEmpty()) return null;
            if (!inited) init();
            if (audioManager == null || mGetActivePlaybackConfigs == null || pm == null) return null;
            try {
                List<?> configs = (List<?>) mGetActivePlaybackConfigs.invoke(audioManager);
                if (configs==null) return null;
                int mediaUid=-1;
                boolean ambiguous=false;
                AppRule primary=null, fallback=null;
                for (Object apc : configs) {
                    if (apc == null) continue;
                    if (!apcMethodsChecked) {
                        apcMethodsChecked = true;
                        Class<?> cls = apc.getClass();
                        try { mApcGetClientUid = cls.getMethod("getClientUid"); } catch (Throwable ignored) {}
                        try { mApcGetPlayerState = cls.getMethod("getPlayerState"); } catch (Throwable ignored) {}
                        try { mApcGetAudioAttributes = cls.getMethod("getAudioAttributes"); } catch (Throwable ignored) {}
                    }
                    if (mApcGetClientUid == null || mApcGetPlayerState == null) return null;
                    int state = ((Integer) mApcGetPlayerState.invoke(apc)).intValue();
                    if (state != 2) continue; // 仅匹配 PLAYER_STATE_STARTED (2)

                    int usage = -1;
                    if (mApcGetAudioAttributes != null) {
                        Object aa = mApcGetAudioAttributes.invoke(apc);
                        if (aa != null) {
                            if (mAaGetUsage == null) {
                                try { mAaGetUsage = aa.getClass().getMethod("getUsage"); } catch (Throwable ignored) {}
                            }
                            if (mAaGetUsage != null) {
                                usage = ((Integer) mAaGetUsage.invoke(aa)).intValue();
                            }
                        }
                    }
                    // 忽略短促按键音(13)、辅助提示(11)、通知提示音(5/7/8/9/10)，避免打断正在播放的音乐音效
                    if (usage == 13 || usage == 11 || usage == 5
                            || (usage >= 7 && usage <= 10)) {
                        continue;
                    }

                    int uid = ((Integer) mApcGetClientUid.invoke(apc)).intValue();
                    if (usage==1 || usage==14) {
                        if (mediaUid!=-1 && mediaUid!=uid) ambiguous=true;
                        mediaUid=uid;
                    } else if (usage<0) ambiguous=true;
                    String[] pkgs = packagesForUid(uid);
                    if (pkgs == null) continue;
                    for (String pkg : pkgs) {
                        AppRule r = rules.get(pkg);
                        if (r != null) {
                            if (usage == 1 || usage == 14) { // USAGE_MEDIA / USAGE_GAME 最高优先级
                                if (primary==null) primary=r;
                            } else if (fallback == null) fallback = r;
                        }
                    }
                }
                dapPlaybackSafe=!ambiguous && (primary!=null || (mediaUid<0 && fallback==null));
                return primary!=null ? primary : fallback;
            } catch (Throwable t) {
                return null;
            }
        }

        Method gameState, gameMask, gameRate, gameSession;
        int gameCandidate() {
            if (audioManager == null || mGetActivePlaybackConfigs == null) return 0;
            try {
                int id = 0;
                for (Object c : (List<?>)mGetActivePlaybackConfigs.invoke(audioManager)) {
                    if (gameState == null) {
                        Class<?> t = c.getClass();
                        gameMask = t.getMethod("getChannelMask");
                        gameRate = t.getMethod("getSampleRate");
                        gameSession = t.getMethod("getSessionId");
                        gameState = t.getMethod("getPlayerState");
                    }
                    if (!GamePriority.candidate((int)gameState.invoke(c), (int)gameMask.invoke(c),
                            (int)gameRate.invoke(c))) continue;
                    if (id != 0) return 0; // Ambiguous simultaneous multichannel players.
                    id = (int)gameSession.invoke(c);
                }
                return id;
            } catch (Exception ignored) { return 0; }
        }

        int routeType() {
            if (!inited) init();
            if (audioManager == null || mGetDevicesForAttr == null || mediaAttrs == null) return -1;
            try {
                List<?> devs = (List<?>) mGetDevicesForAttr.invoke(audioManager, mediaAttrs);
                if (devs == null || devs.isEmpty()) return -1;
                Object d0 = devs.get(0);
                if (mDevGetType == null) mDevGetType = d0.getClass().getMethod("getType");
                return ((Integer) mDevGetType.invoke(d0)).intValue();
            } catch (Throwable t) {
                return -1;
            }
        }

        int musicVolume() {
            if (!inited) init();
            if (audioManager == null || mGetStreamVolume == null) return 110;
            try {
                return ((Integer) mGetStreamVolume.invoke(audioManager, 3)).intValue(); // STREAM_MUSIC=3
            } catch (Throwable t) {
                return 110;
            }
        }

        int musicMaxVolume() {
            if (!inited) init();
            if (audioManager == null || mGetStreamMaxVolume == null) return 160;
            try {
                int m = ((Integer) mGetStreamMaxVolume.invoke(audioManager, 3)).intValue();
                return m > 0 ? m : 160;
            } catch (Throwable t) {
                return 160;
            }
        }

        void setMusicVolume(int idx) {
            if (!inited) init();
            if (audioManager == null || mSetStreamVolume == null) return;
            try {
                int maxV = musicMaxVolume();
                mSetStreamVolume.invoke(audioManager, 3, clampInt(idx, 0, maxV), 0);
            } catch (Throwable ignored) {}
        }

        int audioMode() {
            if (!inited) init();
            if (audioManager == null || mGetMode == null) return AUDIO_MODE_NORMAL;
            try {
                return ((Integer) mGetMode.invoke(audioManager)).intValue();
            } catch (Throwable t) {
                return AUDIO_MODE_NORMAL;
            }
        }

        int rotation() {
            if (!inited) init();
            if (displayObj == null || mGetRotation == null) return 0;
            try {
                return ((Integer) mGetRotation.invoke(displayObj)).intValue();
            } catch (Throwable t) {
                return 0;
            }
        }

        boolean isInteractive() {
            if (!inited) init();
            if (powerManager == null || mIsInteractive == null) return true;
            try {
                return ((Boolean) mIsInteractive.invoke(powerManager)).booleanValue();
            } catch (Throwable t) {
                return true;
            }
        }

        boolean isMusicActive() {
            if (!inited) init();
            if (audioManager == null || mIsMusicActive == null) return true;
            try {
                return ((Boolean) mIsMusicActive.invoke(audioManager)).booleanValue();
            } catch (Throwable t) {
                return true;
            }
        }
    }

    static boolean speakerRoute(int type) {
        return type == TYPE_BUILTIN_SPEAKER || type == TYPE_BUILTIN_SPEAKER_SAFE;
    }

    static float processingMs(String engine, ComputedDsp dsp, int frameMs) {
        if ("native_iir".equals(engine)) return dsp != null && dsp.limEnabled ? 1.5f : 0f;
        return "compat_fft".equals(engine) ? frameMs : 0f;
    }

    static String routeName(int t) {
        switch (t) {
            case -1: return "unknown";
            case 0:  return "none";
            case 1:  return "earpiece";
            case 2:  return "speaker";
            case 3:  return "wired_headset";
            case 4:  return "wired_headphones";
            case 7:  return "bt_sco";
            case 8:  return "bt_a2dp";
            case 9:  return "hdmi";
            case 11: return "usb_device";
            case 12: return "usb_accessory";
            case 22: return "usb_headset";
            case 23: return "hearing_aid";
            case 24: return "speaker_safe";
            case 26: return "ble_headset";
            case 27: return "ble_speaker";
            default: return "type" + t;
        }
    }

    // -------------------------------------------------------------------------
    // AW88461 (aw_pid_2308) 硬件 PA 推力与安全看门狗（默认完全关闭，零写入）
    // -------------------------------------------------------------------------
    static final class PaController {
        static final int STOCK_TOP_ATT = 64;   // 0xc040 (-6.00 dB)
        static final int STOCK_BOT_ATT = 48;   // 0xc030 (-4.50 dB)
        static final int LOW_BATT_FALLBACK_MV = 3720; // 与原厂 pa_vdd_gain_mapping 第一档一致
        static final int LOW_BATT_RECOVER_MV  = 3760;

        // 4 档：严格保持原厂 16 档左右差值，下扬永不低于安全红线 16
        static final int[] TOP_TIERS = {64, 48, 40, 32};
        static final int[] BOT_TIERS = {48, 32, 24, 16};
        static final float[] BOOST_DB = {0.0f, 1.50f, 2.25f, 3.00f};

        String topRwPath = "/sys/devices/platform/soc/9c0000.qcom,qupv3_i2c_geni_se/990000.i2c/i2c-4/4-0034/rw";
        String botRwPath = "/sys/devices/platform/soc/9c0000.qcom,qupv3_i2c_geni_se/990000.i2c/i2c-4/4-0035/rw";
        boolean pathsChecked = false;
        boolean hwAvailable = false;

        int topReg = -1, botReg = -1;
        int topAtt = STOCK_TOP_ATT, botAtt = STOCK_BOT_ATT;
        int errL = 0, errR = 0, vbatL = 0, vbatR = 0;
        int baseVbatL = -1, baseVbatR = -1;
        int battMv = 4000;
        boolean lowBattGuard = false;
        boolean watchdogTripped = false;
        boolean everWritten = false;
        int appliedTier = 0;
        String paStatus = "stock";
        long lastPollMs = 0;
        long lastTinymixMs = 0;

        void discoverPaths() {
            if (pathsChecked) return;
            pathsChecked = true;
            if (new File(topRwPath).exists() && new File(botRwPath).exists()) {
                hwAvailable = true;
                return;
            }
            // 动态探测备选路径
            File drv = new File("/sys/bus/i2c/drivers/aw882xx_smartpa");
            File[] kids = drv.listFiles();
            if (kids != null) {
                List<String> found = new ArrayList<>();
                for (File k : kids) {
                    File rw = new File(k, "rw");
                    if (rw.exists()) found.add(rw.getAbsolutePath());
                }
                Collections.sort(found);
                if (found.size() >= 2) {
                    topRwPath = found.get(0);
                    botRwPath = found.get(1);
                    hwAvailable = true;
                }
            }
        }

        int readReg05(String rwPath) {
            try {
                try (FileWriter w = new FileWriter(rwPath)) { w.write("0x05\n"); }
                String s = readText(rwPath);
                if (s == null) return -1;
                int eq = s.indexOf('=');
                if (eq < 0) return -1;
                String hex = s.substring(eq + 1).trim();
                if (hex.startsWith("0x") || hex.startsWith("0X")) hex = hex.substring(2);
                int sp = hex.indexOf(' ');
                if (sp > 0) hex = hex.substring(0, sp);
                return Integer.parseInt(hex, 16);
            } catch (Throwable t) {
                return -1;
            }
        }

        boolean writeReg05Att(String rwPath, int targetAtt) {
            if (targetAtt < 16 || targetAtt > 1023) return false;
            int cur = readReg05(rwPath);
            if (cur < 0) return false;
            int highBits = cur & 0xFC00; // 严格保留原厂高 6 位
            int nextVal = highBits | (targetAtt & 0x3FF);
            if (nextVal == cur) return true;
            try {
                try (FileWriter w = new FileWriter(rwPath)) {
                    w.write(String.format(Locale.US, "0x05 0x%04x\n", nextVal));
                }
                int verify = readReg05(rwPath);
                return verify == nextVal;
            } catch (Throwable t) {
                return false;
            }
        }

        int readBatteryMv() {
            String s = readText("/sys/class/power_supply/battery/voltage_now");
            if (s == null) return battMv;
            try {
                long uv = Long.parseLong(s.trim());
                return (int) (uv > 100000 ? uv / 1000 : uv);
            } catch (Throwable t) {
                return battMv;
            }
        }

        void pollTinymixHealth() {
            Process p = null;
            try {
                p = new ProcessBuilder(
                        "/system/bin/sh", "-c",
                        "tinymix -a 2>/dev/null | grep -E 'PA_ERR_CHECK_FEEDBACK|PA Vbatlow Count'"
                ).redirectErrorStream(true).start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String ln;
                    while ((ln = br.readLine()) != null) {
                        int val = parseTinymixInt(ln);
                        if (val < 0) continue;
                        if (ln.contains("SpkrLeft") && ln.contains("PA_ERR")) errL = val;
                        else if (ln.contains("SpkrRight") && ln.contains("PA_ERR")) errR = val;
                        else if (ln.contains("SpkrLeft") && ln.contains("Vbatlow")) vbatL = val;
                        else if (ln.contains("SpkrRight") && ln.contains("Vbatlow")) vbatR = val;
                    }
                }
                if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly();
                if (baseVbatL < 0) { baseVbatL = vbatL; baseVbatR = vbatR; }
            } catch (Throwable ignored) {
            } finally {
                if (p != null) {
                    try { p.destroyForcibly(); } catch (Throwable ignored) {}
                }
            }
        }

        static int parseTinymixInt(String line) {
            // 例: 294 INT 1 SpkrLeft PA_ERR_CHECK_FEEDBACK  0 (dsrange 0->255)
            int idx = line.indexOf("(dsrange");
            String sub = (idx > 0 ? line.substring(0, idx) : line).trim();
            String[] toks = sub.split("\\s+");
            if (toks.length == 0) return -1;
            try { return Integer.parseInt(toks[toks.length - 1]); } catch (Throwable t) { return -1; }
        }

        void revertToStock(String reason) {
            if (!hwAvailable) return;
            if (everWritten) {
                writeReg05Att(topRwPath, STOCK_TOP_ATT);
                writeReg05Att(botRwPath, STOCK_BOT_ATT);
                topReg = readReg05(topRwPath);
                botReg = readReg05(botRwPath);
                if (topReg >= 0) topAtt = topReg & 0x3FF;
                if (botReg >= 0) botAtt = botReg & 0x3FF;
                appliedTier = 0;
                log("PA 恢复原厂 64/48 (" + reason + ")");
            }
        }

        /** 周期调用：维护 PA 状态与安全看门狗。pa_drive==0 时只读遥测，绝不写寄存器。 */
        void tick(int desiredTier, boolean speakerActive, boolean forcePoll) {
            tick(desiredTier, speakerActive, forcePoll, true);
        }

        void tick(int desiredTier, boolean speakerActive, boolean forcePoll, boolean interactive) {
            // Even a register read selects an address via sysfs. Do not touch PA on stock.
            if (desiredTier <= 0 && !everWritten) {
                paStatus = "stock";
                return;
            }
            discoverPaths();
            long now = System.currentTimeMillis();

            // 允许 WebUI / 用户手动清除看门狗锁止
            File resetF = new File(PA_RESET_FLAG);
            if (resetF.exists()) {
                resetF.delete();
                watchdogTripped = false;
                baseVbatL = vbatL;
                baseVbatR = vbatR;
                log("PA 看门狗锁止已清除");
            }

            boolean idleStock = (desiredTier <= 0 && !everWritten && !watchdogTripped);
            if (!forcePoll && idleStock && !interactive && lastPollMs > 0) return;
            long minInterval = idleStock ? 15000L : 2500L;
            if (!forcePoll && now - lastPollMs < minInterval) return;
            lastPollMs = now;

            battMv = readBatteryMv();
            if (!hwAvailable) {
                paStatus = "unavailable";
                return;
            }

            topReg = readReg05(topRwPath);
            botReg = readReg05(botRwPath);
            if (topReg >= 0) topAtt = topReg & 0x3FF;
            if (botReg >= 0) botAtt = botReg & 0x3FF;

            // 低压保护滞回
            if (battMv > 0 && battMv < LOW_BATT_FALLBACK_MV) lowBattGuard = true;
            else if (battMv >= LOW_BATT_RECOVER_MV) lowBattGuard = false;

            // 仅在启用硬件推力或首次检查时读取 tinymix 错误计数（降低开销）
            if (desiredTier > 0 || baseVbatL < 0 || (forcePoll && now - lastTinymixMs > 4000)) {
                if (now - lastTinymixMs >= 4500 || baseVbatL < 0 || forcePoll) {
                    lastTinymixMs = now;
                    pollTinymixHealth();
                }
            }

            // 看门狗判定：任意 PA 错误或 Vbatlow 递增 → 立即回滚并锁止
            if (errL > 0 || errR > 0 || (baseVbatL >= 0 && (vbatL > baseVbatL || vbatR > baseVbatR))) {
                if (!watchdogTripped) {
                    watchdogTripped = true;
                    log("WATCHDOG 触发！PA_ERR=" + errL + "/" + errR
                            + " Vbatlow=" + vbatL + "/" + vbatR + "，立即回滚原厂保护喇叭");
                }
                revertToStock("watchdog");
                paStatus = "watchdog_tripped";
                return;
            }

            if (watchdogTripped) {
                paStatus = "watchdog_tripped";
                return;
            }

            if (desiredTier <= 0 || !speakerActive) {
                if (everWritten && (topAtt != STOCK_TOP_ATT || botAtt != STOCK_BOT_ATT)) {
                    revertToStock(desiredTier <= 0 ? "tier=0" : "bypass");
                }
                appliedTier = 0;
                paStatus = (desiredTier <= 0) ? "stock" : "standby_bypass";
                return;
            }

            if (lowBattGuard) {
                revertToStock("low_batt=" + battMv + "mV");
                paStatus = "low_batt_fallback";
                return;
            }

            int t = clampInt(desiredTier, 1, 3);
            int wantTop = TOP_TIERS[t];
            int wantBot = BOT_TIERS[t];
            if (topAtt != wantTop || botAtt != wantBot || appliedTier != t) {
                try {
                    new File(DIR, "pa_written").createNewFile();
                } catch (IOException e) {
                    paStatus = "unavailable";
                    return;
                }
                boolean ok1 = writeReg05Att(topRwPath, wantTop);
                boolean ok2 = writeReg05Att(botRwPath, wantBot);
                everWritten = true;
                topReg = readReg05(topRwPath);
                botReg = readReg05(botRwPath);
                if (topReg >= 0) topAtt = topReg & 0x3FF;
                if (botReg >= 0) botAtt = botReg & 0x3FF;
                if (ok1 && ok2) {
                    if (appliedTier != t) {
                        log(String.format(Locale.US, "PA 推力档 %d (+%.2fdB) 已生效: 上扬=%d 下扬=%d (batt=%dmV)",
                                t, BOOST_DB[t], topAtt, botAtt, battMv));
                    }
                    appliedTier = t;
                    paStatus = "active";
                } else {
                    log("PA 写入校验未通过，保持原厂安全状态");
                    revertToStock("verify_fail");
                    paStatus = "write_failed";
                }
            } else {
                paStatus = "active";
            }
        }
    }

    // -------------------------------------------------------------------------
    // 原子写出 status.json（供 WebUI 实时绘制频响曲线与状态遥测）
    // -------------------------------------------------------------------------
    static final float[] PLOT_FREQS = {
        20, 25, 32, 40, 50, 63, 80, 95, 115, 140, 165, 190, 225, 270, 330, 400, 480,
        560, 640, 714, 758, 850, 1000, 1250, 1550, 1950, 2400, 3000, 3500,
        4200, 4600, 5350, 6200, 7200, 8000, 9500, 11500, 14000, 17000, 20000
    };

    static float sampleNetDb(ComputedDsp d, boolean ch0, float freq) {
        if (d == null || d.bandCount == 0) return 0f;
        float[] pre = ch0 ? d.preCh0 : d.preCh1;
        float[] post = ch0 ? d.postCh0 : d.postCh1;
        int best = 0;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < d.bandCount; i++) {
            float dist = Math.abs(d.centers[i] - freq);
            if (dist < bestDist) { bestDist = dist; best = i; }
        }
        return pre[best] + post[best];
    }

    // -------------------------------------------------------------------------
    // 快速已安装桌面应用索引（仅扫描可启动应用 + 缓存至 apps_cache.json）
    // -------------------------------------------------------------------------
    static final class AppEntry {
        final String pkg;
        final String label;
        final boolean system;

        AppEntry(String pkg, String label, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.system = system;
        }
    }

    static int dumpLaunchableAppsJson(DeviceProbe probe, String outPath) {
        if (!probe.inited) probe.init();
        if (probe.pm == null) return -1;
        try {
            PackageManager pm = probe.pm;
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
            Map<String, AppEntry> dedup = new LinkedHashMap<>();
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || dedup.containsKey(pkg)) continue;
                    String label = "";
                    try {
                        CharSequence cs = ri.loadLabel(pm);
                        if (cs != null) label = cs.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
                    } catch (Throwable ignored) {}
                    if (label.isEmpty()) {
                        try {
                            ApplicationInfo ai = ri.activityInfo.applicationInfo;
                            if (ai != null) {
                                CharSequence cs = pm.getApplicationLabel(ai);
                                if (cs != null) label = cs.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (label.isEmpty()) label = pkg;
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    boolean isSys = false;
                    if (ai != null) {
                        boolean sysFlag = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        boolean updFlag = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                        isSys = sysFlag && !updFlag;
                    }
                    dedup.put(pkg, new AppEntry(pkg, label, isSys));
                }
            }
            List<AppEntry> list = new ArrayList<>(dedup.values());
            Collator coll = null;
            try { coll = Collator.getInstance(Locale.CHINA); } catch (Throwable ignored) {}
            final Collator finalColl = coll;
            list.sort((a, b) -> {
                if (a.system != b.system) return a.system ? 1 : -1;
                if (finalColl != null) {
                    int c = finalColl.compare(a.label, b.label);
                    if (c != 0) return c;
                }
                int c = a.label.compareToIgnoreCase(b.label);
                return c != 0 ? c : a.pkg.compareTo(b.pkg);
            });

            StringBuilder sb = new StringBuilder(Math.max(256, list.size() * 64));
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                AppEntry e = list.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"p\":\"").append(jsonEscape(e.pkg))
                  .append("\",\"n\":\"").append(jsonEscape(e.label))
                  .append("\",\"s\":").append(e.system ? "true" : "false").append('}');
            }
            sb.append("]\n");

            File outFile = new File(outPath);
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(outPath + ".tmp." + android.os.Process.myPid());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.setReadable(true, false);
            if (!tmp.renameTo(outFile)) {
                Files.write(outFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
                tmp.delete();
            }
            return list.size();
        } catch (Throwable t) {
            return -1;
        }
    }

    static boolean isCustomEmptyOrZero(EngineConfig cfg) {
        if (!isCustomPreset(cfg.preset)) return false;
        boolean az = true;
        for (int i = 0; i < cfg.customGain.length; i++) {
            if (Math.abs(cfg.customGain[i]) > 0.01f
                    || (cfg.customIsPeq && (cfg.customType[i] == 3 || cfg.customType[i] == 4))) {
                az = false;
                break;
            }
        }
        return az && !cfg.asym && !cfg.mbcEnabled && !cfg.deEsser && !cfg.volAdapt && cfg.drive <= 0
                && cfg.hpfHz <= 0f && cfg.vbass <= 0 && cfg.width <= 0
                && Math.abs(cfg.balPort) < 0.05f && Math.abs(cfg.balLand) < 0.05f
                && Math.abs(cfg.bassTrim) < 0.01f
                && Math.abs(cfg.midTrim) < 0.01f
                && Math.abs(cfg.trebleTrim) < 0.01f;
    }

    // -------------------------------------------------------------------------
    // 状态栏常驻状态通知（ColorOS 原生 system(1000) 通知 + 2.5s 自动拉起守护）
    // -------------------------------------------------------------------------
    static final class StatusNotifier {
        static final String TAG = "op13_spkeq_live";
        static final int SHELL_UID = 2000;
        static final int SHELL_NOTIF_ID = 2030;
        static final int SYS_NOTIF_ID = 2031;
        static final String SYS_CHANNEL_ID = "op13_spkeq_status";
        static final String MOD_ID = "spk_eq_master";
        static final String NOTIF_DEX_DIR = "/dev/.spkeq_dex";
        static final String NOTIF_DEX_TMP = NOTIF_DEX_DIR + "/spk-eq.dex";
        static final String LEGACY_NOTIF_DEX = "/dev/op13_spkeq_notif.dex";
        static final long DEBOUNCE_MS = 350L;
        static final long ALIVE_CHECK_MS = 15000L;
        // 96x96 纯白透明单色 5 段均衡器状态栏小图标（自适应深/浅色状态栏反色）
        static final String EQ_SMALL_B64 = ""
                + "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAABT0lEQVR42u3cQQ7CMAwF0dbq/a9cDoCE"
                + "IAQS22+WrIgnbvpNxHEAAAAAANCJM+sXv+/7flrMeaZbT1Qp/qvPCfhD8bNKiErFzygh5SOoEgQQQAAI"
                + "IACLuCTZhh1QKcmmE1AtyaYSUDHJpj0DVrPLGRSKv7bzQvHXSgjFXytBEJOECQABBICAnnyVhE00F3aA"
                + "iebCDngnTVbuhJmdH7OLX70TZne+Q3hy5xOwqPijEgiQAwgAAQSAAAJAAAEggAAQQAAIIAAEEAACCMDx"
                + "/q2HT29HEDBRwsjVlNhlJ2SXMLrea/RLvPr1v/r1xJnri112QleuXXaCtyAQQAAIIAAEENA8QP3z9bpd"
                + "B/xinkNA4hTf9g+bdknxseOiO404Yred122+FDu1f8fh3rIzwCRVECMABBBAAAggoNj4INMrbroOqJak"
                + "Uz6CJGkAAAAAwDAPvZmQul/GYx4AAAAASUVORK5CYII=";
        static final String EQ_ICON_SPEC = "data:base64," + EQ_SMALL_B64;

        String lastKey = "";
        String lastTitle = "";
        String lastBody = "";
        String lastBigText = "";
        boolean posted = false;
        boolean channelSilenced = false;
        boolean dexStaged = false;
        long lastAliveCheckMs = 0L;
        volatile boolean checkingAlive = false;
        final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "spkeq-notify");
            t.setDaemon(true);
            return t;
        });
        ScheduledFuture<?> pendingPost = null;

        private Object getNotificationManager() {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return null;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                return stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private void ensureSilentChannel() {
            if (channelSilenced) return;
            try {
                Object nm = getNotificationManager();
                if (nm == null) return;
                Method mGet = nm.getClass().getMethod("getNotificationChannelForPackage",
                        String.class, int.class, String.class, String.class, boolean.class);
                Object ch = mGet.invoke(nm, "com.android.shell", SHELL_UID, "shell_cmd", null, true);
                if (ch != null) {
                    ch.getClass().getMethod("setImportance", int.class).invoke(ch, 2);
                    ch.getClass().getMethod("setSound", android.net.Uri.class, android.media.AudioAttributes.class)
                            .invoke(ch, null, null);
                    ch.getClass().getMethod("enableVibration", boolean.class).invoke(ch, false);
                    ch.getClass().getMethod("enableLights", boolean.class).invoke(ch, false);
                    Method mUpd = nm.getClass().getMethod("updateNotificationChannelForPackage",
                            String.class, int.class, Class.forName("android.app.NotificationChannel"));
                    mUpd.invoke(nm, "com.android.shell", SHELL_UID, ch);
                    channelSilenced = true;
                }
            } catch (Throwable ignored) {}
        }

        private static String shQuote(String s) {
            return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
        }

        private static String resolveWebUiTarget(String modId) {
            String[] ksuPkgs = {
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
                "com.sukisu.ultra"
            };
            String[] roots = {"/data/user/0/", "/data/data/"};
            for (String pkg : ksuPkgs) {
                for (String root : roots) {
                    String xml = readText(root + pkg + "/shared_prefs/settings.xml");
                    if (xml == null || xml.isEmpty()) continue;
                    int idx = xml.indexOf("name=\"intent_token\"");
                    if (idx < 0) continue;
                    int gt = xml.indexOf('>', idx);
                    int lt = gt > 0 ? xml.indexOf('<', gt + 1) : -1;
                    if (gt > 0 && lt > gt + 1) {
                        String tok = xml.substring(gt + 1, lt).trim();
                        if (!tok.isEmpty()) {
                            return pkg + "|ksu://webui?id=" + modId + "&token=" + tok;
                        }
                    }
                }
            }
            return "";
        }

        private static android.app.PendingIntent buildWebUiPendingIntent(String modId, String webuiTarget) {
            try {
                try { android.os.Looper.prepare(); } catch (Throwable ignored) {}
                Class<?> atCls = Class.forName("android.app.ActivityThread");
                Object at = atCls.getMethod("systemMain").invoke(null);
                android.content.Context ctx =
                        (android.content.Context) atCls.getMethod("getSystemContext").invoke(at);
                if (ctx == null) return null;
                PackageManager pm = ctx.getPackageManager();
                Intent intent = null;
                if (webuiTarget != null && !webuiTarget.isEmpty()) {
                    int sep = webuiTarget.indexOf('|');
                    if (sep > 0 && sep + 1 < webuiTarget.length()) {
                        String pkg = webuiTarget.substring(0, sep);
                        String uri = webuiTarget.substring(sep + 1);
                        Intent cand = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
                        cand.setPackage(pkg);
                        cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        if (pm == null || pm.resolveActivity(cand, 0) != null) {
                            intent = cand;
                        }
                    }
                }
                if (intent == null) {
                    Intent cand = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("ksu://webui/" + modId));
                    cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    if (pm != null && pm.resolveActivity(cand, 0) != null) {
                        intent = cand;
                    }
                }
                if (intent == null) {
                    String[][] fallbacks = {
                        {"io.github.a13e300.ksuwebui", "io.github.a13e300.ksuwebui.WebUIActivity"},
                        {"com.dergoogler.mmrl.wx", "com.dergoogler.mmrl.wx.ui.activity.webui.WebUIActivity"},
                        {"me.bmax.apatch", "me.bmax.apatch.ui.WebUIActivity"},
                        {"me.weishu.kernelsu", "me.weishu.kernelsu.ui.webui.WebUIActivity"},
                    };
                    for (String[] fb : fallbacks) {
                        Intent cand = new Intent();
                        cand.setClassName(fb[0], fb[1]);
                        cand.putExtra("id", modId);
                        cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        if (pm != null && pm.resolveActivity(cand, 0) != null) {
                            intent = cand;
                            break;
                        }
                    }
                }
                if (intent == null) return null;
                int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE;
                return android.app.PendingIntent.getActivity(ctx, SYS_NOTIF_ID, intent, flags);
            } catch (Throwable ignored) {
                return null;
            }
        }

        static boolean postNativeAsSystem(String title, String body, String webuiTarget) {
            return postNativeAsSystem(title, body, "", webuiTarget);
        }

        static boolean postNativeAsSystem(String title, String body, String bigText, String webuiTarget) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return false;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                Object nm = stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
                if (nm == null) return false;

                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        SYS_CHANNEL_ID, "一加13 音效状态", 2);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.enableLights(false);
                Class<?> plsCls = Class.forName("android.content.pm.ParceledListSlice");
                Object slice = plsCls.getConstructor(List.class).newInstance(Collections.singletonList(ch));
                nm.getClass().getMethod("createNotificationChannels", String.class, plsCls)
                        .invoke(nm, "android", slice);

                byte[] smallBytes = android.util.Base64.decode(EQ_SMALL_B64, android.util.Base64.DEFAULT);
                android.graphics.drawable.Icon smallIcon =
                        android.graphics.drawable.Icon.createWithData(smallBytes, 0, smallBytes.length);

                android.app.Notification n = new android.app.Notification();
                n.when = System.currentTimeMillis();
                n.visibility = android.app.Notification.VISIBILITY_PUBLIC;
                n.flags = android.app.Notification.FLAG_ONGOING_EVENT
                        | android.app.Notification.FLAG_NO_CLEAR
                        | android.app.Notification.FLAG_ONLY_ALERT_ONCE;
                java.lang.reflect.Field fIcon = android.app.Notification.class.getDeclaredField("mSmallIcon");
                fIcon.setAccessible(true);
                fIcon.set(n, smallIcon);
                java.lang.reflect.Field fCh = android.app.Notification.class.getDeclaredField("mChannelId");
                fCh.setAccessible(true);
                fCh.set(n, SYS_CHANNEL_ID);
                if (n.extras == null) n.extras = new android.os.Bundle();
                n.extras.putString("android.title", title);
                n.extras.putString("android.text", body);
                if (bigText != null && !bigText.isEmpty()) {
                    n.extras.putCharSequence("android.bigText", bigText);
                    n.extras.putString("android.template", "android.app.Notification$BigTextStyle");
                }
                n.extras.putString("android.substName", "一加13 音效");
                android.app.PendingIntent pi = buildWebUiPendingIntent(MOD_ID, webuiTarget);
                if (pi != null) n.contentIntent = pi;

                nm.getClass().getMethod("enqueueNotificationWithTag",
                        String.class, String.class, String.class, int.class,
                        android.app.Notification.class, int.class)
                        .invoke(nm, "android", "android", TAG, SYS_NOTIF_ID, n, 0);
                return true;
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                System.err.println("postNativeAsSystem err: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }

        private synchronized void ensureNotifDex() {
            if (dexStaged && new File(NOTIF_DEX_TMP).isFile()) return;
            try {
                new File(LEGACY_NOTIF_DEX).delete();
                String cp = System.getenv("CLASSPATH");
                if (cp == null || cp.isEmpty()) cp = "/data/adb/modules/spk_eq_master/spk-eq.dex";
                File src = new File(cp);
                if (!src.isFile()) return;
                File dir = new File(NOTIF_DEX_DIR);
                if (!dir.isDirectory()) dir.mkdirs();
                dir.setReadable(true, false);
                dir.setExecutable(true, false);
                dir.setWritable(false, false);
                dir.setWritable(true, true);
                File tmp = new File(NOTIF_DEX_TMP + ".tmp." + android.os.Process.myPid());
                File dst = new File(NOTIF_DEX_TMP);
                try (FileInputStream fis = new FileInputStream(src);
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
                }
                tmp.setWritable(false, false);
                tmp.setWritable(true, true);
                tmp.setReadable(true, false);
                tmp.setExecutable(false, false);
                if (!tmp.renameTo(dst)) {
                    Files.move(tmp.toPath(), dst.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                }
                dexStaged = true;
            } catch (Throwable ignored) {}
        }

        static boolean cancelNativeAsSystem() {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return false;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                Object nm = stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
                if (nm == null) return false;
                Method mCancel = nm.getClass().getMethod("cancelNotificationWithTag",
                        String.class, String.class, String.class, int.class, int.class);
                mCancel.invoke(nm, "android", "android", TAG, SYS_NOTIF_ID, 0);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private void postAsShell(String title, String body, String bigText) {
            try {
                ensureNotifDex();
                String webuiTarget = resolveWebUiTarget(MOD_ID);
                String cmdStr = "CLASSPATH=" + NOTIF_DEX_TMP
                        + " /system/bin/app_process /system/bin DynEqService --post-notif "
                        + shQuote(title) + " " + shQuote(body)
                        + " " + shQuote(webuiTarget)
                        + ((bigText != null && !bigText.isEmpty()) ? (" " + shQuote(bigText)) : "");
                ProcessBuilder pb = new ProcessBuilder("su", "1000", "-c", cmdStr);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                StringBuilder out = new StringBuilder();
                try {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) out.append(line).append(' ');
                    }
                    if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
                } finally {
                    if (p.isAlive()) p.destroyForcibly();
                }
                int rc = p.isAlive() ? -1 : p.exitValue();
                if (rc == 0 && out.toString().contains("OK_NOTIF")) return;
                // 回退到 cmd notification post
                ensureSilentChannel();
                String fb = "/system/bin/cmd notification post -i " + shQuote(EQ_ICON_SPEC)
                        + " -t " + shQuote(title) + " " + TAG + " " + shQuote(body);
                ProcessBuilder pb2 = new ProcessBuilder("su", "2000", "-c", fb);
                pb2.redirectErrorStream(true);
                Process p2 = pb2.start();
                try {
                    try (BufferedReader br2 = new BufferedReader(new InputStreamReader(p2.getInputStream(), StandardCharsets.UTF_8))) {
                        while (br2.readLine() != null) {}
                    }
                    if (!p2.waitFor(5, TimeUnit.SECONDS)) p2.destroyForcibly();
                } finally {
                    if (p2.isAlive()) p2.destroyForcibly();
                }
                ensureSilentChannel();
            } catch (Throwable err) {
                log("状态通知发送异常: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            }
        }

        private boolean isNotificationAlive() {
            Process p = null;
            try {
                ProcessBuilder pb = new ProcessBuilder("/system/bin/cmd", "notification", "list");
                pb.redirectErrorStream(true);
                p = pb.start();
                boolean found = false;
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.contains("|" + SYS_NOTIF_ID + "|" + TAG + "|")
                                || line.contains("|" + SHELL_NOTIF_ID + "|" + TAG + "|")) {
                            found = true;
                            break;
                        }
                    }
                }
                return found;
            } catch (Throwable ignored) {
                return true;
            } finally {
                if (p != null) {
                    try {
                        p.destroy();
                        if (!p.waitFor(500, TimeUnit.MILLISECONDS)) p.destroyForcibly();
                    } catch (Throwable ignored) {
                        try { p.destroyForcibly(); } catch (Throwable ignored2) {}
                    }
                }
            }
        }

        static String presetZh(String p) {
            if ("k1_evo".equals(p)) return "K1 进化版";
            if ("bass".equals(p)) return "澎湃低音";
            if ("balanced".equals(p)) return "均衡自然";
            if ("punch".equals(p)) return "高能饱满";
            if ("airy".equals(p)) return "轻盈原声";
            if ("vocal".equals(p)) return "清澈人声";
            if ("bypass".equals(p)) return "原厂直出";
            if (p != null && p.startsWith("slot:")) return "自定义(" + p.substring(5) + ")";
            return "自定义";
        }

        static String routeZh(int rt) {
            switch (rt) {
                case 8:  return "蓝牙耳机";
                case 26: return "蓝牙 LE 耳机";
                case 7:  return "蓝牙通话";
                case 11: return "USB 解码";
                case 22: return "USB 耳机";
                case 4:  return "有线耳机";
                case 3:  return "有线耳麦";
                case 1:  return "听筒";
                case 2:
                case 24: return "扬声器";
                default: return "外接音频";
            }
        }

        static String dolbyProfileZh(int p) {
            switch (p) {
                case 0: return "智能";
                case 1: return "电影";
                case 2: return "音乐";
                case 3: return "自定义";
                case 4: return "移动";
                case 5: return "随行";
                case 6: return "通勤";
                case 7: return "旅途";
                default: return "模式" + p;
            }
        }

        private static String joinDot(List<String> items) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(items.get(i));
            }
            return sb.toString();
        }

        private static String formatKhz(int sr) {
            if (sr <= 0) return "";
            if (sr % 1000 == 0) return (sr / 1000) + "k";
            return String.format(Locale.US, "%.1fk", sr / 1000.0);
        }

        static String[] formatNotification(boolean active, String reason, String activeEngine,
                                           EngineConfig cfg, EngineConfig effCfg, ComputedDsp dsp,
                                           DolbyController dolby, BtCodecProbe btCodec, int spatState,
                                           int routeType, int vol, int maxVol, int rotation) {
            boolean isExternal = (routeType > 0 && !speakerRoute(routeType));
            if (isExternal) {
                String dev = (btCodec != null && btCodec.deviceName != null && !btCodec.deviceName.isEmpty())
                        ? btCodec.deviceName : routeZh(routeType);
                if (dev.length() > 22) dev = dev.substring(0, 21) + "…";

                String suffix;
                if ("MASTER_OFF".equals(reason)) {
                    suffix = "总开关已关";
                } else if ("CALL_MODE".equals(reason)) {
                    suffix = "通话旁路";
                } else if (btCodec != null && btCodec.codec != null && !btCodec.codec.isEmpty()) {
                    String khz = formatKhz(btCodec.sampleRate);
                    suffix = khz.isEmpty() ? btCodec.codec : (btCodec.codec + " " + khz);
                } else if ("MUSIC_DIRECT".equals(reason)) {
                    suffix = "音乐推荐";
                } else if (active && cfg != null && cfg.hpEqOn) {
                    suffix = "纯净 EQ";
                } else if (active && cfg != null && cfg.allDevices) {
                    suffix = "全设备 EQ";
                } else {
                    suffix = "耳机场景";
                }
                String title = dev + " · " + suffix;

                boolean spatOn = (dolby != null && dolby.spatEnabled) || spatState > 0;
                boolean ht = dolby != null && dolby.headTrackingActive;
                boolean atmos = dolby != null && dolby.atmosRenderer;
                String spatZh = (atmos ? "杜比全景声" : "空间音频") + ":" +
                        (!spatOn ? "关" : spatState == 2 ? (ht ? "头追生效中" : "生效中") : (ht ? "待机(头追)" : "待机"));

                boolean isBt = (routeType == 8 || routeType == 26 || routeType == 27 || routeType == 30);
                boolean btSpatConflict = isBt && dolby != null && dolby.available && dolby.dsOn && dolby.spatEnabled && !dolby.stereoVerified;
                String dolbyZh;
                if (dolby == null || !dolby.available) {
                    dolbyZh = "杜比:未就绪";
                } else if (cfg != null && cfg.bypassMusicDap(false) && !dolby.dsOn) {
                    dolbyZh = "杜比:音乐暂停";
                } else if (!dolby.dsOn) {
                    dolbyZh = "杜比:关";
                } else {
                    dolbyZh = "杜比:" + dolbyProfileZh(dolby.profile) + (btSpatConflict ? "(空间优先)" : "");
                }

                List<String> feats = new ArrayList<>();
                if (cfg != null && cfg.musicRecommend && !cfg.forceOff) {
                    String hm = cfg.effectiveMusicHpMode();
                    if ("spatial".equals(hm)) feats.add("音乐推荐(虚拟环绕)");
                    else if ("direct".equals(hm)) feats.add("音乐推荐(多声道空间)");
                    else feats.add("音乐推荐");
                }
                if (active && cfg != null && cfg.hpEqOn) {
                    if (dsp != null && dsp.hpPreampDb < -0.05f) {
                        feats.add(String.format(Locale.US, "纯净EQ(防削波%.1fdB)", dsp.hpPreampDb));
                    } else {
                        feats.add("纯净EQ");
                    }
                } else if (active && cfg != null && cfg.allDevices && effCfg != null) {
                    feats.add("全设备EQ(" + presetZh(effCfg.preset) + ")");
                }
                if (dolby != null && dolby.available) {
                    if (dolby.gameDapEnabled) feats.add("GameDAP");
                    if (dolby.dsOn) {
                        if (dolby.hvEnabled) feats.add("耳机环绕");
                        DolbyScene pvs = dolby.preVoiceScene;
                        if (pvs != null) feats.add(pvs.podcastRestore ? "播客" : "语音");
                        else if (dolby.nightMode) feats.add("夜间");
                        if (dolby.geqEnabled) feats.add("20段GEQ");
                        if (dolby.ieqPreset > 0) feats.add("智能均衡");
                        if (dolby.deEnabled) feats.add("对白增强");
                        if (dolby.vlEnabled) feats.add("音量平衡");
                        if (dolby.beEnabled || dolby.vbEnabled) feats.add("低音增强");
                    }
                }

                String line1 = spatZh + (atmos && spatOn && !dolby.dsOn ? "" : " · " + dolbyZh);
                String featPrefix = "已开启: ";
                if (feats.isEmpty()) {
                    featPrefix = "状态: ";
                    if ("CALL_MODE".equals(reason)) feats.add("通话自动旁路");
                    else if ("MASTER_OFF".equals(reason)) feats.add("DSP 已暂停");
                    else if (spatState==2) feats.add("多声道双耳渲染");
                    else if (dolby!=null && dolby.stereoVerified) feats.add("双声道 DAP");
                    else if (spatOn) feats.add("等待多声道");
                    else if (dolby!=null && dolby.dsOn) feats.add("DAP 已开启");
                    else feats.add("原声直通");
                }
                String featStr = joinDot(feats);
                String body = line1 + " · " + featStr;
                String bigText = line1 + "\n" + featPrefix + featStr + " | 音量 " + vol + "/" + maxVol;
                return new String[]{ title, body, bigText };
            }

            int deg = (rotation & 3) * 90;
            boolean isLand = (rotation == 1 || rotation == 3);
            String orientZh = deg + "° " + (isLand ? (rotation == 3 ? "横屏镜像" : "横屏") : (rotation == 2 ? "倒置竖屏" : "竖屏"));
            String stateZh;
            if (active && cfg != null && cfg.musicRecommend) {
                stateZh = "音乐推荐 · " + presetZh(effCfg.preset);
            } else if (active) {
                stateZh = "音效生效 · " + presetZh(effCfg.preset);
            } else if ("CALL_MODE".equals(reason)) {
                stateZh = "通话/语音自动旁路";
            } else if ("MUSIC_DIRECT".equals(reason)) {
                stateZh = "音乐推荐 · 耳机 EQ 旁路";
            } else if ("ROUTE_OFF".equals(reason)) {
                stateZh = "已旁路(" + routeName(routeType) + ")";
            } else if ("MASTER_OFF".equals(reason)) {
                stateZh = "模块总开关已关闭";
            } else if ("APP_BYPASS".equals(reason)) {
                stateZh = "应用已旁路 DSP";
            } else {
                stateZh = "已旁路(" + reason + ")";
            }
            String title = stateZh + " · " + orientZh;
            String engZh = "native_iir".equals(activeEngine) ? (dsp != null && dsp.limEnabled ? "原生1.5ms" : "原生 IIR")
                    : ("compat_fft".equals(activeEngine) ? ("兼容" + effCfg.frameMs + "ms") : "待机");
            String dbTag = (dolby != null && dolby.available && dolby.dsOn)
                    ? (" · 杜比:" + dolbyProfileZh(dolby.profile)) : "";
            String widthZh = (active && "native_iir".equals(activeEngine) && effCfg.width > 0)
                    ? (isLand ? " · 横屏拓宽" : " · 竖屏收回") : "";
            String line1 = "引擎:" + engZh + " | 音量:" + vol + "/" + maxVol + dbTag;
            String body = line1 + widthZh;

            List<String> spkFeats = new ArrayList<>();
            if (active && effCfg != null) {
                if (effCfg.asym) spkFeats.add("双扬校准");
                if (dsp != null && dsp.mbcEnabled) spkFeats.add("多段压缩");
                if (dsp != null && dsp.deEsserEnabled) spkFeats.add("去齿音");
                if ("native_iir".equals(activeEngine) && effCfg.vbass > 0) spkFeats.add("虚拟低音" + effCfg.vbass + "%");
                if ("native_iir".equals(activeEngine) && effCfg.width > 0 && isLand) spkFeats.add("横屏拓宽");
                if (effCfg.volAdapt) spkFeats.add("音量自适应");
                if (cfg != null && cfg.paDrive > 0) spkFeats.add("硬件增压" + cfg.paDrive + "档");
            }
            if (dolby != null && dolby.available && dolby.dsOn && dolby.svEnabled) spkFeats.add("扬声器环绕");
            String bigText = spkFeats.isEmpty() ? "" : (line1 + "\n已开启: " + joinDot(spkFeats));
            return new String[]{ title, body, bigText };
        }

        void update(boolean enabled, boolean active, String reason, String activeEngine,
                    EngineConfig cfg, EngineConfig effCfg, ComputedDsp dsp,
                    DolbyController dolby, BtCodecProbe btCodec,
                    int routeType, int vol, int maxVol, int rotation) {
            update(enabled, active, reason, activeEngine, cfg, effCfg, dsp, dolby, btCodec,
                    routeType, vol, maxVol, rotation, true);
        }

        void update(boolean enabled, boolean active, String reason, String activeEngine,
                    EngineConfig cfg, EngineConfig effCfg, ComputedDsp dsp,
                    DolbyController dolby, BtCodecProbe btCodec,
                    int routeType, int vol, int maxVol, int rotation, boolean checkAlive) {
            if (!enabled) {
                if (posted) {
                    posted = false;
                    lastKey = "";
                    clearAsync();
                }
                return;
            }
            int spatState = 0;
            try {
                String sp = "running".equals(getSystemProp("init.svc.mio-dolby-spat",""))
                        ? getSystemProp("debug.mio.dolby.render", getSystemProp("debug.mio.dolby.spat","0")) : "0";
                if (sp != null && !sp.isEmpty()) spatState = Integer.parseInt(sp.trim());
            } catch (Throwable ignored) {}
            String[] fmt = formatNotification(active, reason, activeEngine, cfg, effCfg, dsp,
                    dolby, btCodec, spatState, routeType, vol, maxVol, rotation);
            String title = fmt[0];
            String body = fmt[1];
            String bigText = fmt[2];
            String key = title + "\n" + body + "\n" + bigText;
            lastTitle = title;
            lastBody = body;
            lastBigText = bigText;
            if (key.equals(lastKey)) {
                long now = System.currentTimeMillis();
                if (checkAlive && posted && !checkingAlive && (now - lastAliveCheckMs >= ALIVE_CHECK_MS)) {
                    lastAliveCheckMs = now;
                    checkingAlive = true;
                    final String rTitle = lastTitle;
                    final String rBody = lastBody;
                    final String rBig = lastBigText;
                    exec.execute(() -> {
                        try {
                            if (!isNotificationAlive()) {
                                postAsShell(rTitle, rBody, rBig);
                            }
                        } finally {
                            checkingAlive = false;
                        }
                    });
                }
                return;
            }
            lastKey = key;
            lastAliveCheckMs = System.currentTimeMillis();
            boolean firstPost = !posted;
            posted = true;
            final String fTitle = title;
            final String fBody = body;
            final String fBig = bigText;
            if (pendingPost != null) pendingPost.cancel(false);
            pendingPost = exec.schedule(() -> postAsShell(fTitle, fBody, fBig),
                    firstPost ? 0L : DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }

        void clearAsync() {
            if (pendingPost != null) pendingPost.cancel(false);
            exec.execute(this::clearSync);
        }

        void shutdown() {
            if (pendingPost != null) pendingPost.cancel(false);
            exec.shutdownNow();
        }

        void clearSync() {
            Process p = null;
            try {
                ensureNotifDex();
                ProcessBuilder pb = new ProcessBuilder("su", "1000", "-c",
                        "CLASSPATH=" + NOTIF_DEX_TMP + " /system/bin/app_process /system/bin DynEqService --cancel-notif");
                pb.redirectErrorStream(true);
                p = pb.start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    while (br.readLine() != null) {}
                }
                if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
            } catch (Throwable ignored) {
            } finally {
                if (p != null && p.isAlive()) {
                    try { p.destroyForcibly(); } catch (Throwable ignored) {}
                }
            }
        }
    }

    static final class DolbyScene {
        boolean on;
        int profile;
        int ieq;
        int ieqAmt = 5;
        boolean deOn;
        int deAmt;
        int deDuck;
        boolean vlOn;
        int vlAmt;
        int vlInTarget = -256;
        int vlOutTarget = -256;
        boolean svOn;
        boolean hvOn;
        boolean beOn;
        boolean vbOn;
        int vssd = 4;
        boolean geqOn;
        int[] gains; // absent in v4.0.6 and earlier: retain the engine's curve
        boolean rrOn;
        int rrAmt;
        boolean gameDapOn;

        static DolbyScene speakerPreset(String name) {
            DolbyScene s=new DolbyScene();
            s.on=true;
            // Leave the saved GEQ bands intact and use the calibrated native EQ.
            switch(name) {
                case "spk_music": s.profile=2; break;
                case "spk_movie": s.profile=1; s.svOn=true; s.deOn=true; s.deAmt=4; break;
                case "spk_dialog": s.profile=3; s.deOn=true; s.deAmt=7; break;
                default: throw new IllegalArgumentException(name);
            }
            return s;
        }

        static DolbyScene defaultHeadphone() {
            // 蓝牙/有线耳机默认：零频响染色 + 透明杜比耳机空间虚拟环绕
            DolbyScene s = new DolbyScene();
            s.on = true;
            s.profile = 2; // Music
            s.ieq = 0;     // Off（零 EQ 染色）
            s.ieqAmt = 5;
            s.deOn = false; s.deAmt = 0; s.deDuck = 0;
            s.vlOn = false; s.vlAmt = 0; s.vlInTarget = -256; s.vlOutTarget = -256;
            s.svOn = false;
            s.hvOn = true;  // 耳机空间虚拟环绕开
            s.beOn = false;
            s.vbOn = false;
            s.vssd = 4;
            s.geqOn = false;
            s.rrOn = false; s.rrAmt = 0;
            s.gameDapOn = false;
            return s;
        }

        /** 音乐推荐（杜比空间环绕）：手机端零染色杜比耳机虚拟环绕（明确归平 20 段 GEQ，关 +6 dB 低音增压与压缩） */
        static DolbyScene musicSpatialHeadphone() {
            DolbyScene s = defaultHeadphone();
            s.gains = new int[20];
            return s;
        }

        // Only the rollback snapshot carries this marker, never an engine parameter.
        boolean podcastRestore;
        void tunePodcast(boolean headphones) {
            on=true; deOn=true; deAmt=headphones?4:6; deDuck=0;
            vlOn=true; vlAmt=4; vlInTarget=vlOutTarget=-288;
            svOn=hvOn=beOn=vbOn=gameDapOn=false;
            ieq=0;
        }

        String encode() {
            StringBuilder tail = new StringBuilder();
            if (gains != null) for (int g : gains) tail.append(',').append(g);
            return (podcastRestore ? "podcast:" : "") + (on ? "1" : "0") + "," + profile + "," + ieq + ","
                    + (deOn ? "1" : "0") + "," + deAmt + ","
                    + (vlOn ? "1" : "0") + "," + vlAmt + ","
                    + (svOn ? "1" : "0") + "," + (hvOn ? "1" : "0") + ","
                    + (beOn ? "1" : "0") + "," + (rrOn ? "1" : "0") + "," + rrAmt + ","
                    + ieqAmt + "," + deDuck + "," + (vbOn ? "1" : "0") + ","
                    + vssd + "," + (geqOn ? "1" : "0") + "," + (gameDapOn ? "1" : "0")
                    + "," + vlInTarget + "," + vlOutTarget + tail;
        }

        static DolbyScene decode(String line) {
            if (line == null || line.trim().isEmpty()) return null;
            line=line.trim();
            boolean podcast=line.startsWith("podcast:");
            if (podcast) line=line.substring("podcast:".length());
            String[] p = line.split(",");
            if (p.length < 12) return null;
            try {
                DolbyScene s = new DolbyScene();
                s.podcastRestore=podcast;
                s.on = "1".equals(p[0]);
                s.profile = Integer.parseInt(p[1]);
                if (s.profile < 0 || s.profile > 7 || (p.length > 20 && p.length != 40)) return null;
                if (p.length == 40) {
                    s.gains = new int[20];
                    for (int i=0;i<20;i++) s.gains[i] = clampInt(Integer.parseInt(p[20+i]), -576, 576);
                }
                s.ieq = clampInt(Integer.parseInt(p[2]), 0, 3);
                s.deOn = "1".equals(p[3]);
                s.deAmt = clampInt(Integer.parseInt(p[4]), 0, 16);
                s.vlOn = "1".equals(p[5]);
                s.vlAmt = clampInt(Integer.parseInt(p[6]), 0, 10);
                s.svOn = "1".equals(p[7]);
                s.hvOn = "1".equals(p[8]);
                s.beOn = "1".equals(p[9]);
                s.rrOn = "1".equals(p[10]);
                s.rrAmt = clampInt(Integer.parseInt(p[11]), 0, 10);
                if (p.length >= 13) s.ieqAmt = clampInt(Integer.parseInt(p[12]), 0, 16);
                if (p.length >= 14) s.deDuck = clampInt(Integer.parseInt(p[13]), 0, 16);
                if (p.length >= 15) s.vbOn = "1".equals(p[14]);
                if (p.length >= 16) s.vssd = clampInt(Integer.parseInt(p[15]), 4, 160);
                if (p.length >= 17) s.geqOn = "1".equals(p[16]);
                if (p.length >= 18) s.gameDapOn = "1".equals(p[17]);
                if (p.length >= 19) s.vlInTarget = clampInt(Integer.parseInt(p[18]), -640, 0);
                if (p.length >= 20) s.vlOutTarget = clampInt(Integer.parseInt(p[19]), -640, 0);
                return s;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    static final class DolbyController {
        static final int DAP_PARAM_ENABLE = 0x0;
        static final int DAP_PARAM_CPDP_VALUES = 0x5;
        static final int DAP_PARAM_SET_PROF = 0x01000000;
        static final int DAP_PARAM_GET_PROF = 0x01000005;
        static final int DAP_PARAM_PROFILE = 0x0a000000;
        static final int DAP_PARAM_RESET_PROF = 0x0c000000;

        static final int DS_HV = 0x65;
        static final int DS_SV = 0x66;
        static final int DS_VL_EN = 0x67;
        static final int DS_IEQ = 0x68;
        static final int DS_DE_EN = 0x69;
        static final int DS_GEON = 0x6a;   // 106: 20段图形均衡开关
        static final int DS_IEA = 0x6b;    // 107: 智能均衡强度 (0..16)
        static final int DS_DE_AMT = 0x6c; // 108: 对白增强强度 (0..16)
        static final int DS_DED = 0x6d;    // 109: 对白闪避 (0..16)
        static final int DS_GEBG = 0x6e;   // 110: 20段图形均衡增益 (-576..576, 1/16 dB)
        static final int DS_BE_EN = 0x6f;  // 111: 低音增强
        static final int DS_VBON = 0x70;   // 112: 杜比虚拟低音
        static final int DS_VSSD = 0x71;   // 113: 虚拟声源距离 VSSD (4..160)
        static final int DS_VL_IN = 0x72;  // 114: 音量均衡输入参考电平 (-640..0, 1/16 dB)
        static final int DS_VL_OUT = 0x73; // 115: 音量均衡输出目标响度 (-640..0, 1/16 dB)
        static final int DS_VL_AMT = 0x74; // 116: 音量均衡强度 (0..10)

        static final UUID TYPE_GAMEDAP = UUID.fromString("12ea851f-0e12-4bde-a5e5-71f5651e9f96");
        static final UUID UUID_GAMEDAP = UUID.fromString("3783c334-d3a0-4d13-874f-0032e5fb80e2");
        static final UUID TYPE_VQE     = UUID.fromString("733fefa3-667e-44e4-a1a5-4a3d4c980f50");
        static final UUID UUID_VQE     = UUID.fromString("64a0f614-7fa4-48b8-b081-d59dc954616f");

        Object dax = null;
        volatile boolean rawAudioEffectMode = false; // 一体包/无 DolbyAudioEffect Java 类时走原生 AudioEffect 直连
        volatile boolean rawDapParamSupported = false; // 是否支持原生 DAP setParameter/getParameter 完整参数协议
        boolean elevatedPriority = false; // 写入时临时提权至 200，写完立即让回 0
        boolean quietReinit = false;
        volatile boolean available = false;
        volatile boolean dsOn = false;
        volatile boolean dapEngineEnabled, dapParamEnabled;
        // An opt-in insert for one active stereo media session on the spatial output.
        // IMS is already binaural and cannot be identified from a PCM mask alone.
        AudioEffect stereoFx;
        int stereoId;
        long nextStereoCheck;
        volatile boolean stereoVerified;

        void releaseStereo() {
            stereoVerified=false;
            if (stereoFx!=null) {
                try { stereoFx.release(); } catch (Throwable ignored) {}
                stereoFx=null;
            }
            stereoId=0;
        }

        int stereoCandidate() throws Exception {
            Process p=new ProcessBuilder("/system/bin/sh","-c",
                    "(dumpsys -t 1 media.player && echo PLAYER_OK; dumpsys -t 2 media.audio_flinger) | awk -v guard=1 -v candidate=1 -f /data/adb/modules/spk_eq_master/bin/route.awk")
                    .redirectErrorStream(true).start();
            try (BufferedReader r=new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                if (!p.waitFor(3,TimeUnit.SECONDS) || p.exitValue()!=0) return 0;
                String line = r.readLine();
                return line != null ? Integer.parseInt(line.trim()) : 0;
            } finally {
                if (p.isAlive()) p.destroyForcibly(); else p.destroy();
            }
        }

        boolean stereoParamsMatch() throws Exception {
            int[] keys={DS_IEQ,DS_IEA,DS_DE_EN,DS_DE_AMT,DS_DED,DS_VL_EN,DS_VL_AMT,
                    DS_VL_IN,DS_VL_OUT,DS_SV,DS_HV,DS_BE_EN,DS_VBON,DS_VSSD,DS_GEON,DS_GEBG};
            for (int id:keys) {
                int key=(id<<16)+(profile<<8)+DAP_PARAM_GET_PROF;
                int size=id==DS_GEBG ? 80 : 4;
                byte[] main=new byte[Math.max(12,size)], local=new byte[main.length];
                int a=(Integer)mAeGetParam.invoke(dax,key,main);
                int b=(Integer)mAeGetParam.invoke(stereoFx,key,local);
                if (a<size || b!=a || a>main.length) return false;
                for (int i=0;i<size;i++) if (main[i]!=local[i]) return false;
            }
            return true;
        }

        void syncStereo(boolean allow, Object manager) {
            try {
                android.media.AudioManager am=(android.media.AudioManager)manager;
                if (!allow || !available || !spatEnabled || !powerMatches(true)
                        || !"1".equals(getSystemProp("debug.mio.dolby.render",""))
                        || !"running".equals(getSystemProp("init.svc.mio-dolby-spat",""))
                        || !("\n"+readText("/data/adb/spk-eq/dolby_stack.conf")+"\n").contains("\nSTEREO_DAP=1\n")
                        || am==null || !am.isMusicActive() || am.getMode()!=0) {
                    releaseStereo();
                    nextStereoCheck=0;
                    return;
                }
                long now=android.os.SystemClock.elapsedRealtime();
                if (now<nextStereoCheck) return;
                nextStereoCheck=now+2000;
                int id=stereoCandidate();
                // Negative means that the matching session already has an enabled DAP.
                if (id<0 && -id==stereoId && stereoFx!=null && stereoFx.getEnabled()) {
                    if (!stereoFx.hasControl() || dapRead(stereoFx,DAP_PARAM_ENABLE)!=1
                            || dapRead(stereoFx,DAP_PARAM_PROFILE)!=profile || !stereoParamsMatch()) {
                        throw new IllegalStateException("session DAP state mismatch");
                    }
                    stereoVerified=true;
                    return;
                }
                boolean failed=id>0 && id==stereoId;
                releaseStereo();
                if (failed) { nextStereoCheck=now+30000; return; }
                if (id<=0) return;
                Constructor<AudioEffect> ctor=AudioEffect.class.getConstructor(UUID.class,UUID.class,int.class,int.class);
                stereoFx=ctor.newInstance(UUID.fromString("46d279d9-9be7-453d-9d7c-ef937f675587"),
                        UUID.fromString("9d4921da-8225-4f29-aefa-39537a04bcaa"),0,id);
                stereoId=id;
                if (!stereoFx.hasControl() || stereoFx.setEnabled(true)!=AudioEffect.SUCCESS) {
                    releaseStereo();
                    nextStereoCheck=now+30000;
                } else nextStereoCheck=now+400;
            } catch (Throwable t) {
                releaseStereo();
                nextStereoCheck=android.os.SystemClock.elapsedRealtime()+30000;
                log("Stereo DAP unavailable: "+t.getClass().getSimpleName());
            }
        }

        int manualRecoveries;
        long nextManualRecovery;
        boolean powerMatches(boolean on) {
            return rawDapParamSupported ? completeRead && dapEngineEnabled==on && dapParamEnabled==on : dsOn==on;
        }
        boolean reconcileDapAttachment(DolbyScene saved, long now) {
            if (!rawDapParamSupported || !dapParamEnabled || dapEngineEnabled || saved==null || !saved.on) {
                manualRecoveries=0;
                return false;
            }
            if (manualRecoveries>=3 || now<nextManualRecovery || !hasControl()) return false;
            nextManualRecovery=now+(2000L << manualRecoveries++);
            try {
                power(true);
                awaitRead(() -> powerMatches(true));
                log("DAP 已恢复系统挂载，保留当前场景");
                return true;
            } catch(Exception e) { log("DAP 挂载未恢复 "+e); return false; }
        }
        volatile int profile = 0;
        volatile String profileName = "Dynamic";
        volatile int ieqPreset = 0;
        volatile int ieqAmount = 5;
        volatile boolean deEnabled = false;
        volatile int deAmount = 0;
        volatile int deDuck = 0;
        volatile boolean vlEnabled = false;
        volatile int vlAmount = 0;
        volatile int vlInTarget = -256;
        volatile int vlOutTarget = -256;
        volatile boolean svEnabled = false;
        volatile boolean hvEnabled = false;
        volatile boolean beEnabled = false;
        volatile boolean vbEnabled = false;
        volatile int stereoWidening = 4;
        volatile boolean geqEnabled = false;
        volatile boolean geqValid, completeRead;
        volatile int[] geqGains = new int[20];
        volatile boolean rrEnabled = false;
        volatile int rrAmount = 0;
        volatile boolean nightMode = false;
        DolbyScene preNightScene = null;
        AudioEffect gameDapFx = null;
        volatile boolean gameDapAvailable = false;
        volatile boolean gameDapEnabled = false;
        volatile boolean vqeAvailable = false;
        volatile AudioEffect vqeFx;
        boolean vqeAllowed;
        int vqeRoute=-1;
        boolean vqeEnabled(){
            AudioEffect fx=vqeFx;
            try { return fx!=null && fx.hasControl() && fx.getEnabled(); }
            catch (Throwable ignored) {return false;}
        }
        void stopVqe(){
            AudioEffect fx=vqeFx;
            vqeFx=null;
            if(fx==null) return;
            try {fx.setEnabled(false);}catch(Throwable ignored){}
            try {fx.release();}catch(Throwable ignored){}
        }
        void setVqe(boolean on) throws Exception {
            if(!on){stopVqe();return;}
            if(!vqeAllowed) throw new UnsupportedOperationException("当前路由或音频模式不支持语音降噪");
            if(vqeEnabled())return;
            stopVqe();
            probeAuxEffects();
            if(!vqeAvailable)throw new UnsupportedOperationException("VQE 未注册");
            Constructor<AudioEffect> ctor=AudioEffect.class.getDeclaredConstructor(UUID.class,UUID.class,int.class,int.class);
            ctor.setAccessible(true);
            vqeFx=ctor.newInstance(TYPE_VQE,UUID_VQE,0,SESSION);
            try {
                if(vqeFx.setEnabled(true)!=AudioEffect.SUCCESS || !vqeEnabled())
                    throw new IllegalStateException("VQE enable failed");
            } finally {if(!vqeEnabled())stopVqe();}
        }
        volatile boolean spatAvailable = false;
        volatile boolean spatEnabled = false;
        volatile boolean atmosRenderer;
        String rendererPid = "";
        void detectRenderer() {
            String pid = getSystemProp("init.svc_debug_pid.vendor.audio-hal-aidl", "");
            if (pid.isEmpty() || pid.equals(rendererPid)) return;
            try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader("/proc/"+pid+"/maps"))) {
                String line;
                while ((line = r.readLine()) != null) {
                    boolean atmos = line.endsWith("/libswspatializeraidl.so");
                    if (atmos || line.endsWith("/libOplusSpatializerAidl_DKY.so")) {
                        atmosRenderer = atmos;
                        rendererPid = pid;
                        return;
                    }
                }
            } catch (java.io.IOException ignored) {}
        }
        volatile boolean headTrackerAvailable = false;
        volatile boolean headTrackingActive;
        volatile String version = "";
        long lastPollMs = 0L;
        long lastInitTryMs = 0L;

        volatile String activeScene = "speaker"; // speaker | headphone
        boolean sceneInitialized = false;
        DolbyScene speakerScene = null;
        DolbyScene headphoneScene = null;

        Method mGetDsOn, mSetDsOn, mGetProfile, mSetProfile, mGetProfileName;
        Method mGetIeq, mSetIeq, mGetDeEn, mSetDeEn, mGetDeAmt, mSetDeAmt;
        Method mGetVlEn, mSetVlEn, mGetVlAmt, mSetVlAmt;
        Method mGetSvEn, mSetSvEn, mGetHvEn, mSetHvEn, mGetBeEn, mSetBeEn;
        Method mGetRrEn, mSetRrEn, mGetRrAmt, mSetRrAmt;
        Method mGetDsVer, mResetProf, mRelease, mHasControl;
        Method mAeSetParam, mAeGetParam;

        static void putLeInt32(int v, byte[] dst, int off) {
            dst[off]     = (byte) (v & 0xff);
            dst[off + 1] = (byte) ((v >>> 8) & 0xff);
            dst[off + 2] = (byte) ((v >>> 16) & 0xff);
            dst[off + 3] = (byte) ((v >>> 24) & 0xff);
        }

        static int getLeInt32(byte[] src, int off) {
            return (src[off] & 0xff)
                    | ((src[off + 1] & 0xff) << 8)
                    | ((src[off + 2] & 0xff) << 16)
                    | ((src[off + 3] & 0xff) << 24);
        }

        static String dapProfileName(int p) {
            switch (p) {
                case 0: return "Dynamic";
                case 1: return "Movie";
                case 2: return "Music";
                case 3: return "Custom";
                case 4: return "Mobility";
                case 5: return "OnTheGo";
                case 6: return "Commute";
                case 7: return "Travel";
                default: return "Profile " + p;
            }
        }

        int dapGetInt(int param) throws Exception {
            return dapRead(dax,param);
        }

        int dapRead(Object effect, int param) throws Exception {
            if (effect == null || mAeGetParam == null) throw new IllegalStateException("no getParameter");
            byte[] buf = new byte[12];
            putLeInt32(param, buf, 0);
            int st = ((Integer) mAeGetParam.invoke(effect, param + DAP_PARAM_CPDP_VALUES, buf)).intValue();
            if (st < 4) throw new IllegalStateException("getParameter err=" + st);
            return getLeInt32(buf, 0);
        }

        void dapSetInt(int param, int val) throws Exception {
            if (dax == null || mAeSetParam == null) throw new IllegalStateException("no setParameter");
            byte[] buf = new byte[12];
            putLeInt32(param, buf, 0);
            putLeInt32(1, buf, 4);
            putLeInt32(val, buf, 8);
            int st = ((Integer) mAeSetParam.invoke(dax, DAP_PARAM_CPDP_VALUES, buf)).intValue();
            if (st != 0) throw new IllegalStateException("setParameter err=" + st);
        }

        int dapGetProfInt(int dsParamId, int prof) throws Exception {
            if (dax == null || mAeGetParam == null) throw new IllegalStateException("no getParameter");
            byte[] buf = new byte[12];
            int key = (dsParamId << 16) + (prof << 8) + DAP_PARAM_GET_PROF;
            int st = ((Integer) mAeGetParam.invoke(dax, key, buf)).intValue();
            if (st < 4) throw new IllegalStateException("getDapParam err=" + st);
            return getLeInt32(buf, 0);
        }

        void dapSetProfInt(int dsParamId, int val, int prof) throws Exception {
            if (dax == null || mAeSetParam == null) throw new IllegalStateException("no setParameter");
            byte[] buf = new byte[20];
            putLeInt32(DAP_PARAM_SET_PROF, buf, 0);
            putLeInt32(2, buf, 4);
            putLeInt32(prof, buf, 8);
            putLeInt32(dsParamId, buf, 12);
            putLeInt32(val, buf, 16);
            int st = ((Integer) mAeSetParam.invoke(dax, DAP_PARAM_CPDP_VALUES, buf)).intValue();
            if (st != 0) throw new IllegalStateException("setDapParam err=" + st);
        }

        int[] dapGetProfIntArray(int dsParamId, int prof, int count) throws Exception {
            if (dax == null || mAeGetParam == null) throw new IllegalStateException("no getParameter");
            byte[] buf = new byte[count * 4];
            int key = (dsParamId << 16) + (prof << 8) + DAP_PARAM_GET_PROF;
            int st = ((Integer) mAeGetParam.invoke(dax, key, buf)).intValue();
            if (st != count * 4) throw new IllegalStateException("getDapParamArr err=" + st);
            int got = Math.min(count, st / 4);
            int[] out = new int[count];
            for (int i = 0; i < got; i++) out[i] = getLeInt32(buf, i * 4);
            return out;
        }

        void dapSetProfIntArray(int dsParamId, int[] vals, int prof) throws Exception {
            if (dax == null || mAeSetParam == null) throw new IllegalStateException("no setParameter");
            int n = (vals != null) ? vals.length : 0;
            byte[] buf = new byte[16 + n * 4];
            putLeInt32(DAP_PARAM_SET_PROF, buf, 0);
            putLeInt32(1 + n, buf, 4);
            putLeInt32(prof, buf, 8);
            putLeInt32(dsParamId, buf, 12);
            for (int i = 0; i < n; i++) putLeInt32(vals[i], buf, 16 + i * 4);
            int st = ((Integer) mAeSetParam.invoke(dax, DAP_PARAM_CPDP_VALUES, buf)).intValue();
            if (st != 0) throw new IllegalStateException("setDapParamArr err=" + st);
        }

        void probeAuxEffects() {
            gameDapAvailable = false;
            vqeAvailable = false;
            try {
                AudioEffect.Descriptor[] list = AudioEffect.queryEffects();
                if (list == null) return;
                for (AudioEffect.Descriptor d : list) {
                    if (d == null || d.uuid == null) continue;
                    if (UUID_GAMEDAP.equals(d.uuid)) gameDapAvailable = true;
                    if (UUID_VQE.equals(d.uuid)) vqeAvailable = true;
                }
            } catch (Throwable ignored) {}
        }

        synchronized boolean setGameDapEnabled(boolean en) {
            if (!en) {
                if (gameDapFx != null) {
                    try { gameDapFx.setEnabled(false); } catch (Throwable ignored) {}
                    try { gameDapFx.release(); } catch (Throwable ignored) {}
                    gameDapFx = null;
                }
                gameDapEnabled = false;
                return true;
            }
            if (!gameDapAvailable) probeAuxEffects();
            if (!gameDapAvailable) return false;
            try {
                boolean healthy = false;
                if (gameDapFx != null) {
                    try { healthy = gameDapFx.getEnabled() && gameDapFx.hasControl(); } catch (Throwable ignored) {}
                }
                if (!healthy) {
                    if (gameDapFx != null) {
                        try { gameDapFx.release(); } catch (Throwable ignored) {}
                        gameDapFx = null;
                    }
                    Constructor<AudioEffect> ctor = AudioEffect.class.getDeclaredConstructor(
                            UUID.class, UUID.class, int.class, int.class);
                    ctor.setAccessible(true);
                    AudioEffect fx = ctor.newInstance(TYPE_GAMEDAP, UUID_GAMEDAP, 0, SESSION);
                    gameDapFx = fx;
                    int rc = fx.setEnabled(true);
                    if (rc != AudioEffect.SUCCESS || !fx.getEnabled() || !fx.hasControl()) {
                        throw new IllegalStateException("GameDAP setEnabled=" + rc);
                    }
                }
                gameDapEnabled = true;
                return true;
            } catch (Throwable t) {
                setGameDapEnabled(false);
                Throwable c = t.getCause() != null ? t.getCause() : t;
                log("DOLBY_GAMEDAP 启用失败: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }

        static Object getAudioService() {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "audio");
                if (binder == null) return null;
                Class<?> stub = Class.forName("android.media.IAudioService$Stub");
                return stub.getMethod("asInterface", android.os.IBinder.class).invoke(null, binder);
            } catch (Throwable ignored) {
                return null;
            }
        }

        // -1 unknown or ambiguous route, 0 no sensor, 1 disabled, 2 enabled.
        volatile int trackerSetting=-1;
        Object trackerDevice(Object svc) throws Exception {
            android.media.AudioAttributes media=new android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA).build();
            java.util.List<?> routes=(java.util.List<?>)svc.getClass()
                    .getMethod("getDevicesForAttributes",android.media.AudioAttributes.class).invoke(svc,media);
            if (routes.size()!=1) return null;
            Object device=routes.get(0);
            int type=(Integer)device.getClass().getMethod("getType").invoke(device);
            return type==8 || type==26 || type==3 || type==4 || type==22 ? device : null;
        }
        int readTrackerSetting(Object svc,Object device) throws Exception {
            if (device==null) return -1;
            Class<?> attr=Class.forName("android.media.AudioDeviceAttributes");
            if (!Boolean.TRUE.equals(svc.getClass().getMethod("hasHeadTracker",attr).invoke(svc,device))) return 0;
            return Boolean.TRUE.equals(svc.getClass().getMethod("isHeadTrackerEnabled",attr).invoke(svc,device)) ? 2 : 1;
        }
        void setTracker(boolean on) throws Exception {
            Object svc=getAudioService();
            if (svc==null) throw new UnsupportedOperationException("audio service");
            Object device=trackerDevice(svc);
            int prior=readTrackerSetting(svc,device);
            if (prior<1 || !Boolean.TRUE.equals(svc.getClass().getMethod("isSpatializerEnabled").invoke(svc)))
                throw new UnsupportedOperationException("请开启空间音频并连接支持头追的耳机");
            if (prior!=(on?2:1)) {
                svc.getClass().getMethod("setHeadTrackerEnabled",boolean.class,
                        Class.forName("android.media.AudioDeviceAttributes")).invoke(svc,on,device);
                Thread.sleep(120);
            }
            pollSpatializerState();
            if (!device.equals(trackerDevice(svc)) || trackerSetting!=(on?2:1))
                throw new UnsupportedOperationException("耳机切换或头追开关回读失败");
        }

        void pollSpatializerState() {
            headTrackerAvailable=false;
            trackerSetting=-1;
            detectRenderer();
            headTrackingActive=false;
            try {
                Object svc = getAudioService();
                if (svc == null) return;
                try {
                    Object av = svc.getClass().getMethod("isSpatializerAvailable").invoke(svc);
                    if (av instanceof Boolean) spatAvailable = ((Boolean) av).booleanValue();
                } catch (Throwable ignored) {}
                try {
                    Object en = svc.getClass().getMethod("isSpatializerEnabled").invoke(svc);
                    if (en instanceof Boolean) spatEnabled = ((Boolean) en).booleanValue();
                } catch (Throwable ignored) {}
                try {
                    trackerSetting=readTrackerSetting(svc,trackerDevice(svc));
                } catch (Throwable ignored) {}
                try {
                    Object ht = svc.getClass().getMethod("isHeadTrackerAvailable").invoke(svc);
                    if (ht instanceof Boolean) headTrackerAvailable = ((Boolean) ht).booleanValue();
                    if (headTrackerAvailable && spatEnabled) {
                        Object mode=svc.getClass().getMethod("getActualHeadTrackingMode").invoke(svc);
                        headTrackingActive=Integer.valueOf(1).equals(mode) || Integer.valueOf(2).equals(mode);
                    }
                } catch (Throwable ignored) {}
            } catch (Throwable ignored) {}
        }

        boolean setSpatializerEnabled(boolean on) {
            try {
                Object svc = getAudioService();
                if (svc == null) return false;
                Method m = svc.getClass().getMethod("setSpatializerEnabled", boolean.class);
                m.invoke(svc, on);
                pollSpatializerState();
                log("SPATIALIZER 手机端空间音频开关 -> " + on + " (生效=" + spatEnabled + ", 头部追踪=" + headTrackerAvailable + ")");
                return true;
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                log("SPATIALIZER 开关失败: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }

        /** 调用系统官方 Spatializer.recenterHeadTracker() 归正耳机空间声场（无需 3D 模型 APK） */
        static boolean recenterSpatializer() {
            try {
                Object svc = getAudioService();
                if (svc == null) return false;
                Method m = svc.getClass().getMethod("recenterHeadTracker");
                m.invoke(svc);
                log("SPATIALIZER 一键归中成功 (recenterHeadTracker)");
                return true;
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                log("SPATIALIZER 归中跳过: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }

        boolean hasNonZeroGeq() {
            if (geqGains == null) return false;
            for (int v : geqGains) {
                if (v != 0) return true;
            }
            return false;
        }

        EngineConfig guardSpeaker(EngineConfig cfg) {
            if (!cfg.speakerDapGuard || !available || !dsOn || !completeRead || !"speaker".equals(activeScene)) return cfg;
            boolean bass=(beEnabled || vbEnabled) && cfg.vbass>0;
            boolean width=svEnabled && cfg.width>0;
            if (!bass && !width) return cfg;
            EngineConfig out=cfg.deriveWith(cfg.preset,cfg.frameMs,cfg.mbcMode);
            if (bass) out.vbass=0;
            if (width) out.width=0;
            return out;
        }

        String evaluateSynergy(EngineConfig cfg, boolean externalRoute) {
            if (!available || !dsOn || externalRoute) {
                return "";
            }
            List<String> notes = new ArrayList<>();
            if ((beEnabled || vbEnabled) && cfg.vbass > 0) {
                notes.add("杜比低音/虚拟低音与外放虚拟低音叠加");
            }
            if (ieqPreset != 0 && ieqAmount >= 6) {
                notes.add("杜比智能均衡可能覆盖扬声器校准曲线");
            }
            if (geqEnabled && hasNonZeroGeq()) {
                notes.add("杜比 20 段图形均衡与扬声器校准曲线叠加");
            }
            if (vlEnabled && cfg.mbcEnabled) {
                notes.add("杜比音量平衡与引擎多段动态压缩叠加");
            }
            if (svEnabled && cfg.width > 20) {
                notes.add("杜比扬声器虚拟环绕与引擎立体声拓宽叠加");
            }
            return String.join("；", notes);
        }

        // Each row stores the active settings and the pre-voice/pre-night snapshots.
        final Map<String,DolbyScene[]> hpScenes = new LinkedHashMap<>();
        volatile String hpGroup="";
        static String headphoneGroup(boolean split, String route) {
            if (!split) return "";
            switch(route) {
                case "bt_a2dp": case "ble_headset": case "ble_speaker": case "type30": return "bluetooth";
                case "usb_device": case "usb_accessory": case "usb_headset": return "usb";
                case "wired_headset": case "wired_headphones": return "wired";
                default: return "";
            }
        }
        static String btGroup(String addr) {
            if (addr==null || !addr.matches("(?i)([a-f0-9]{2}:){5}[a-f0-9]{2}") ||
                    addr.equals("00:00:00:00:00:00") || addr.equals("02:00:00:00:00:00") ||
                    addr.equalsIgnoreCase("FF:FF:FF:FF:FF:FF")) return "bluetooth";
            try {
                byte[] digest=java.security.MessageDigest.getInstance("SHA-256")
                    .digest(addr.toUpperCase(Locale.US).getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                StringBuilder id=new StringBuilder("bt");
                for (int i=0;i<12;i++) id.append(Integer.toHexString(256+(digest[i]&255)).substring(1));
                return id.toString();
            } catch (java.security.NoSuchAlgorithmException e) { return "bluetooth"; }
        }
        String activeBtGroup(int route) {
            try {
                Object dev=trackerDevice(getAudioService());
                if (dev!=null && (Integer)dev.getClass().getMethod("getType").invoke(dev)==route)
                    return btGroup((String)dev.getClass().getMethod("getAddress").invoke(dev));
            } catch (Exception ignored) {}
            return "bluetooth";
        }
        DolbyScene hpValue(int slot) {
            return hpValue(hpGroup, slot);
        }
        DolbyScene hpValue(String group, int slot) {
            String g = (group != null) ? group : "";
            DolbyScene[] row = hpScenes.get(g);
            if ((row == null || row[0] == null) && g.startsWith("bt")) row = hpScenes.get("bluetooth");
            if (row != null && row[0] != null) return row[slot];
            return slot == 0 ? headphoneScene : slot == 1 ? voiceHeadphone : nightHeadphone;
        }
        void storeHp(DolbyScene current, DolbyScene voice, DolbyScene night) {
            storeHp(hpGroup, current, voice, night);
        }
        void storeHp(String group, DolbyScene current, DolbyScene voice, DolbyScene night) {
            String g = (group != null) ? group : "";
            if (g.isEmpty()) {
                headphoneScene = current;
                voiceHeadphone = voice;
                nightHeadphone = night;
            } else hpScenes.put(g, new DolbyScene[]{current, voice, night});
        }
        void loadScenes() {
            String txt = readText(DOLBY_SCENES_CONF);
            if (txt == null) return;
            for (String raw : txt.split("\n")) {
                String line = raw.trim();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if ("musicPreSpat".equals(k)) {
                    if ("0".equals(v)) musicPreSpat = 0;
                    else if ("1".equals(v)) musicPreSpat = 1;
                    continue;
                }
                DolbyScene sc = DolbyScene.decode(v);
                if (sc == null) continue;
                if (k.matches("hp_(bluetooth|usb|wired|bt[0-9a-f]{24})_[012]")) {
                    String group=k.substring(3,k.length()-2);
                    hpScenes.computeIfAbsent(group,unused->new DolbyScene[3])[k.charAt(k.length()-1)-'0']=sc;
                }
                else if ("manualVoice".equals(k)) manualVoice=sc;
                else if ("manualNight".equals(k)) manualNight=sc;
                else if ("manualApplied".equals(k)) manualApplied=sc;
                else if ("voiceSpeaker".equals(k)) voiceSpeaker = sc;
                else if ("voiceHeadphone".equals(k)) voiceHeadphone = sc;
                else if ("nightSpeaker".equals(k)) nightSpeaker = sc;
                else if ("nightHeadphone".equals(k)) nightHeadphone = sc;
                else if ("speaker".equals(k)) speakerScene = sc;
                else if ("headphone".equals(k)) headphoneScene = sc;
            }
        }

        void saveScenes() {
            try {
                StringBuilder sb = new StringBuilder();
                if (manualVoice != null) sb.append("manualVoice=").append(manualVoice.encode()).append('\n');
                if (manualNight != null) sb.append("manualNight=").append(manualNight.encode()).append('\n');
                if (manualApplied != null) sb.append("manualApplied=").append(manualApplied.encode()).append('\n');
                if (voiceSpeaker != null) sb.append("voiceSpeaker=").append(voiceSpeaker.encode()).append('\n');
                if (voiceHeadphone != null) sb.append("voiceHeadphone=").append(voiceHeadphone.encode()).append('\n');
                if (nightSpeaker != null) sb.append("nightSpeaker=").append(nightSpeaker.encode()).append('\n');
                if (nightHeadphone != null) sb.append("nightHeadphone=").append(nightHeadphone.encode()).append('\n');
                if (speakerScene != null) sb.append("speaker=").append(speakerScene.encode()).append('\n');
                if (headphoneScene != null) sb.append("headphone=").append(headphoneScene.encode()).append('\n');
                for (String group:hpScenes.keySet()) {
                    DolbyScene[] row=hpScenes.get(group);
                    for(int i=0;i<3;i++) if(row[i]!=null)
                        sb.append("hp_").append(group).append('_').append(i).append('=').append(row[i].encode()).append('\n');
                }
                if (musicPreSpat != null) sb.append("musicPreSpat=").append(musicPreSpat).append('\n');
                File tmp = new File(DOLBY_SCENES_CONF + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                tmp.setReadable(true, false);
                if (!tmp.renameTo(new File(DOLBY_SCENES_CONF))) throw new IOException("scene rename");
            } catch (IOException e) { throw new IllegalStateException("scene save failed", e); }
        }

        DolbyScene captureCurrent() {
            DolbyScene s = new DolbyScene();
            s.on = dsOn;
            s.profile = profile;
            s.ieq = ieqPreset;
            s.ieqAmt = ieqAmount;
            s.deOn = deEnabled; s.deAmt = deAmount; s.deDuck = deDuck;
            s.vlOn = vlEnabled; s.vlAmt = vlAmount; s.vlInTarget = vlInTarget; s.vlOutTarget = vlOutTarget;
            s.svOn = svEnabled; s.hvOn = hvEnabled;
            s.beOn = beEnabled;
            s.vbOn = vbEnabled;
            s.vssd = stereoWidening;
            s.geqOn = geqEnabled;
            if (geqValid) s.gains = geqGains.clone();
            s.rrOn = rrEnabled; s.rrAmt = rrAmount;
            s.gameDapOn = gameDapEnabled;
            return s;
        }

        // With auto switching off, the DAP control state follows the shared engine.
        // Keep temporary overlays separate from the two saved endpoint scenes.
        boolean manualMode;
        DolbyScene manualVoice, manualNight, manualApplied;

        void selectOverlay(DolbyScene voice, DolbyScene night) {
            preVoiceScene=voice;
            preNightScene=voice==null ? night : null;
            nightMode=preNightScene!=null;
        }

        void rememberManualOverlay() {
            manualVoice=preVoiceScene;
            manualNight=preNightScene;
            manualApplied=(manualVoice!=null || manualNight!=null) ? captureCurrent() : null;
        }

        boolean sameOverlay(DolbyScene saved) {
            if (saved==null) return false;
            if (matches(saved)) return true;
            // AudioEffect is recreated disabled after process restart. DAP's internal
            // switch and the complete profile must still match before recovering.
            return available && rawDapParamSupported && completeRead && saved.on &&
                    dapParamEnabled && !dapEngineEnabled && profile==saved.profile &&
                    !saved.gameDapOn && !gameDapEnabled &&
                    Arrays.equals(sceneValues(saved),sceneValues(captureCurrent())) &&
                    (saved.gains==null || Arrays.equals(saved.gains,geqGains));
        }

        void enterManual(boolean first, boolean speaker) {
            if (manualMode) return;
            manualMode=true;
            if (first) {
                // Recover a saved baseline only for the exact overlay still in the engine.
                if (sameOverlay(manualApplied)) selectOverlay(manualVoice,manualNight);
                else {
                    DolbyScene endpoint=speaker ? speakerScene : hpValue(0);
                    if (sameOverlay(endpoint)) {
                        selectOverlay(speaker ? voiceSpeaker : hpValue(1),speaker ? nightSpeaker : hpValue(2));
                    } else selectOverlay(null,null);
                }
            }
            boolean hadManual=manualApplied!=null || manualVoice!=null || manualNight!=null;
            if (!(first && sameOverlay(manualApplied))) rememberManualOverlay();
            if (hadManual || manualApplied!=null) saveScenes();
        }

        void saveCurrentToActiveScene() {
            if (!available || (rawDapParamSupported && !completeRead)) throw new IllegalStateException("incomplete scene");
            if (manualMode) {
                boolean hadManual=manualApplied!=null;
                rememberManualOverlay();
                if (hadManual || manualApplied!=null) saveScenes();
                return;
            }
            DolbyScene cur = captureCurrent();
            if ("headphone".equals(activeScene)) storeHp(cur,preVoiceScene,preNightScene);
            else {
                nightSpeaker=preNightScene;
                voiceSpeaker=preVoiceScene;
                speakerScene=cur;
            }
            saveScenes();
        }

        boolean hasControl() {
            if (dax == null) return false;
            if (mHasControl == null) return true;
            try {
                return ((Boolean) mHasControl.invoke(dax)).booleanValue();
            } catch (Throwable t) {
                return false;
            }
        }

        void ensureControl() {
            ensureInit();
            if (dax == null) return;
            if (hasControl()) return;
            quietReinit = true;
            releaseDaxOnly(true);
            lastInitTryMs = 0L;
            ensureInit(200);
            quietReinit = false;
            if (dax == null) {
                rawAudioEffectMode = false;
                rawDapParamSupported = false;
                available = completeRead = geqValid = false;
            }
            elevatedPriority = dax != null;
        }

        void yieldControlIfElevated() {
            if (!elevatedPriority) return;
            elevatedPriority = false;
            quietReinit = true;
            releaseDaxOnly(true);
            lastInitTryMs = 0L;
            ensureInit(0);
            quietReinit = false;
            if (dax == null) {
                rawAudioEffectMode = false;
                rawDapParamSupported = false;
                available = completeRead = geqValid = false;
            }
        }

        void power(boolean on) throws Exception {
            if (rawDapParamSupported) dapSetInt(DAP_PARAM_ENABLE, on ? 1 : 0);
            if (mSetDsOn == null) throw new UnsupportedOperationException("power");
            Object rc = mSetDsOn.invoke(dax, on);
            if (rc instanceof Integer && ((Integer)rc) != AudioEffect.SUCCESS)
                throw new IllegalStateException("power rc=" + rc);
            if (!on) setGameDapEnabled(false);
        }

        // Order matters: write curve before its enable bit. DE and ducking are independent.
        static final int[] SCENE_IDS = {DS_IEQ, DS_IEA, DS_DE_AMT, DS_DED, DS_DE_EN,
            DS_VL_IN, DS_VL_OUT, DS_VL_AMT, DS_VL_EN, DS_SV, DS_HV, DS_BE_EN,
            DS_VBON, DS_VSSD, DS_GEON};
        static int[] sceneValues(DolbyScene s) {
            return new int[]{s.ieq,s.ieqAmt,s.deAmt,s.deDuck,s.deOn?1:0,
                s.vlInTarget,s.vlOutTarget,s.vlAmt,s.vlOn?1:0,s.svOn?1:0,s.hvOn?1:0,
                s.beOn?1:0,s.vbOn?1:0,s.vssd,s.geqOn?1:0};
        }
        boolean matches(DolbyScene s) {
            if (!available || !powerMatches(s.on) || profile != s.profile
                    || gameDapEnabled != (s.on && s.gameDapOn)) return false;
            if (!rawDapParamSupported) {
                if (rawAudioEffectMode) return true;
                return ieqPreset==s.ieq && deEnabled==s.deOn && deAmount==s.deAmt
                    && vlEnabled==s.vlOn && vlAmount==s.vlAmt && svEnabled==s.svOn && hvEnabled==s.hvOn
                    && beEnabled==s.beOn && rrEnabled==s.rrOn && rrAmount==s.rrAmt;
            }
            return completeRead && Arrays.equals(sceneValues(s),sceneValues(captureCurrent()))
                && (s.gains == null || Arrays.equals(s.gains,geqGains));
        }
        void writeScene(DolbyScene s) throws Exception {
            if (s.gameDapOn && s.on && !gameDapAvailable) throw new UnsupportedOperationException("GameDAP");
            if (!s.on && !powerMatches(false)) {
                power(false);
                awaitRead(() -> powerMatches(false));
            }
            if (rawDapParamSupported) {
                if (profile != s.profile) {
                    dapSetInt(DAP_PARAM_PROFILE,s.profile);
                    awaitRead(() -> profile == s.profile);
                }
                // Avoid rewriting unmodified endpoint-specific factory settings.
                int[] vals=sceneValues(s);
                if (s.gains != null && !Arrays.equals(s.gains,dapGetProfIntArray(DS_GEBG,s.profile,20)))
                    dapSetProfIntArray(DS_GEBG,s.gains,s.profile);
                for (int i=0;i<SCENE_IDS.length;i++) {
                    int id=SCENE_IDS[i];
                    if (dapGetProfInt(id,s.profile)!=vals[i]) dapSetProfInt(id,vals[i],s.profile);
                }
            } else if (!rawAudioEffectMode) {
                if (mSetProfile != null) mSetProfile.invoke(dax,s.profile);
                if (mSetIeq != null) mSetIeq.invoke(dax,s.ieq);
                if (mSetDeEn != null) mSetDeEn.invoke(dax,s.deOn);
                if (mSetDeAmt != null) mSetDeAmt.invoke(dax,s.deAmt);
                if (mSetVlEn != null) mSetVlEn.invoke(dax,s.vlOn);
                if (mSetVlAmt != null) mSetVlAmt.invoke(dax,s.vlAmt);
                if (mSetSvEn != null) mSetSvEn.invoke(dax,s.svOn);
                if (mSetHvEn != null) mSetHvEn.invoke(dax,s.hvOn);
                if (mSetBeEn != null) mSetBeEn.invoke(dax,s.beOn);
                if (mSetRrEn != null) mSetRrEn.invoke(dax,s.rrOn);
                if (mSetRrAmt != null) mSetRrAmt.invoke(dax,s.rrAmt);
            }
            if (s.on && !dsOn) power(true);
            if (!setGameDapEnabled(s.on && s.gameDapOn)) throw new IllegalStateException("GameDAP unavailable");
            awaitRead(() -> matches(s));
        }

        boolean applyScene(DolbyScene s) {
            try {
                ensureControl();
                if (dax == null) return false;
                poll(true);
                if (!available || (rawDapParamSupported && !completeRead)) return false;
                if (!matches(s)) writeScene(s);
                return true;
            } catch (Exception e) {
                log("DOLBY_SCENE "+activeScene+" "+e);
                return false;
            } finally { yieldControlIfElevated(); }
        }

        DolbyScene nightSpeaker, nightHeadphone;
        DolbyScene voiceSpeaker, voiceHeadphone;
        volatile DolbyScene preVoiceScene;
        Integer musicPreSpat = null; // 音乐推荐修改 Spatializer 前的原始状态 (0|1)
        String lastRouteName = "";
        String failedSyncKey = "";
        long guardAt;
        long retryAt;
        int retryCount;
        boolean autoWasOn;
        final GamePriority gamePriority = new GamePriority();
        String musicPolicyActive = "none"; // none | spatial | direct
        // Suspend power only. Do not persist the temporary off state into the scene.
        boolean suspendMusicDap() {
            if (powerMatches(false) && !gameDapEnabled) return true;
            try {
                ensureControl();
                if (dax==null || !hasControl()) return false;
                power(false);
                awaitRead(() -> powerMatches(false) && !gameDapEnabled);
                return !dsOn && !gameDapEnabled;
            } catch (Exception e) {
                log("MUSIC DAP bypass failed "+e);
                return false;
            } finally { yieldControlIfElevated(); }
        }

        boolean ensureMusicSpatializer(boolean wantSpat) {
            pollSpatializerState();
            if (!spatAvailable) return true;
            if (musicPreSpat == null) {
                musicPreSpat = spatEnabled ? 1 : 0;
                saveScenes();
            }
            if (spatEnabled == wantSpat) return true;
            if (!setSpatializerEnabled(wantSpat)) return false;
            try { Thread.sleep(120); } catch (InterruptedException ignored) {}
            pollSpatializerState();
            return spatEnabled == wantSpat;
        }

        boolean restoreMusicSpatializerIfSaved() {
            if (musicPreSpat == null) return true;
            boolean orig = (musicPreSpat == 1);
            pollSpatializerState();
            boolean ok = true;
            if (spatAvailable && spatEnabled != orig) {
                ok = setSpatializerEnabled(orig);
                try { Thread.sleep(120); } catch (InterruptedException ignored) {}
                pollSpatializerState();
                if (spatEnabled != orig) ok = false;
            }
            if (ok) {
                musicPreSpat = null;
                saveScenes();
            }
            return ok;
        }

        boolean syncRouteScene(boolean isSpeaker, String rName, boolean sceneAuto, String musicPolicy, String group) {
            if (musicPolicy == null) musicPolicy = "none";
            if (group == null) group = "";
            if (!available || (rawDapParamSupported && !completeRead)) { autoWasOn=false; return false; }
            String target = isSpeaker ? "speaker" : "headphone";
            boolean first = !sceneInitialized;
            if (first) loadScenes();
            boolean managed = !"none".equals(musicPolicy);
            boolean groupChanged = !group.equals(hpGroup);
            boolean game = gamePriority.active && !isSpeaker && "direct".equals(musicPolicy);
            String syncKey = target + "|" + rName + "|" + sceneAuto + "|" + musicPolicy + "|" + group + "|" + game;
            if (!syncKey.equals(failedSyncKey)) {
                failedSyncKey = "";
                retryAt = 0;
                retryCount = 0;
            }
            boolean switched = first || groupChanged || !target.equals(activeScene) || (manualMode && sceneAuto);
            boolean leaving = (!"none".equals(musicPolicyActive) || musicPreSpat != null) && !managed;
            boolean policyChanged = !musicPolicy.equals(musicPolicyActive);
            boolean suspendDap = managed && (isSpeaker || "direct".equals(musicPolicy));
            boolean applyMusicSpatial = managed && !isSpeaker && "spatial".equals(musicPolicy);
            boolean wantHpSpat = managed && !isSpeaker && "direct".equals(musicPolicy);
            boolean externalDrift = false;
            if (suspendDap && managed && !policyChanged) {
                externalDrift = !powerMatches(false) || gameDapEnabled || (wantHpSpat && spatAvailable && spatEnabled == game);
            } else if (applyMusicSpatial && !policyChanged) {
                externalDrift = !dsOn || gameDapEnabled || !matches(DolbyScene.musicSpatialHeadphone())
                        || (spatAvailable && spatEnabled);
            }
            boolean restore = switched || !rName.equals(lastRouteName) || !autoWasOn || policyChanged || leaving || externalDrift;
            long now = System.currentTimeMillis();
            boolean retryDue = retryAt > 0 && now >= retryAt && retryCount < 5;
            if (!sceneAuto && !leaving) {
                hpGroup = group;
                activeScene = target;
                lastRouteName = rName;
                sceneInitialized = true;
                autoWasOn = false;
                musicPolicyActive = "none";
                guardAt = 0;
                failedSyncKey = "";
                retryAt = 0;
                retryCount = 0;
                enterManual(first, isSpeaker);
                return reconcileDapAttachment(manualApplied != null ? manualApplied :
                        (isSpeaker ? speakerScene : hpValue(group, 0)), now) || switched;
            }
            if (syncKey.equals(failedSyncKey) && retryCount > 0) {
                if (!retryDue) return false;
            }
            // Restore the original profile before selecting another one so temporary
            // GEQ and dialogue values cannot leak into an inactive DAP profile.
            if (sceneAuto && (manualMode || first) && manualApplied != null) {
                DolbyScene prior = manualVoice != null ? manualVoice : manualNight;
                if (prior != null && sameOverlay(manualApplied) && !applyScene(prior)) {
                    failedSyncKey = syncKey;
                    guardAt = 0L;
                    retryCount++;
                    retryAt = (retryCount < 5) ? (now + 2000L * retryCount) : 0L;
                    return false;
                }
                manualVoice = manualNight = manualApplied = null;
                selectOverlay(null, null);
                saveScenes();
            }
            if (!managed && !restore && !retryDue && (guardAt == 0 || now < guardAt)) {
                return reconcileDapAttachment(isSpeaker ? speakerScene : hpValue(group, 0), now);
            }
            if (!restore && !retryDue && (guardAt == 0 || now < guardAt)) {
                autoWasOn = sceneAuto;
                return false;
            }
            // The new endpoint is already active. Never save its values into the previous scene.
            DolbyScene next = isSpeaker ? speakerScene : hpValue(group, 0);
            if (next == null) {
                poll(true);
                if (!available || (rawDapParamSupported && !completeRead)) {
                    failedSyncKey = syncKey;
                    retryCount++;
                    retryAt = (retryCount < 5) ? (now + 2000L * retryCount) : 0L;
                    return false;
                }
                next = isSpeaker ? captureCurrent() : DolbyScene.defaultHeadphone();
                if (isSpeaker) { next.on = false; next.gameDapOn = false; speakerScene = next; }
                else storeHp(group, next, null, null);
                saveScenes();
            }
            boolean ok;
            if (applyMusicSpatial) {
                // 先关闭多声道 Spatializer（解除 ColorOS 17 蓝牙立体声绕过 DAP），再应用零染色杜比耳机虚拟环绕
                boolean spOk = ensureMusicSpatializer(false);
                boolean dapOk = applyScene(DolbyScene.musicSpatialHeadphone());
                ok = spOk && dapOk;
            } else if (suspendDap) {
                boolean spOk = isSpeaker ? restoreMusicSpatializerIfSaved() : ensureMusicSpatializer(!game);
                boolean dapOk = suspendMusicDap();
                ok = spOk && dapOk;
            } else {
                boolean spOk = restoreMusicSpatializerIfSaved();
                boolean dapOk = applyScene(next);
                ok = spOk && dapOk;
            }
            log("DOLBY_SCENE route=" + rName + " policy=" + musicPolicy + " restored=" + ok);
            if (ok) {
                hpGroup = group;
                musicPolicyActive = musicPolicy;
                activeScene = target;
                lastRouteName = rName;
                sceneInitialized = true;
                autoWasOn = sceneAuto;

                manualMode = false;
                if (managed) selectOverlay(null, null);
                else if (switched || leaving || restore) {
                    selectOverlay(isSpeaker ? voiceSpeaker : hpValue(group, 1), isSpeaker ? nightSpeaker : hpValue(group, 2));
                }
                if (!sceneAuto) enterManual(false, isSpeaker);
                guardAt = restore ? now + 1400L : 0L;
                failedSyncKey = "";
                retryAt = 0L;
                retryCount = 0;
            } else {
                failedSyncKey = syncKey;
                guardAt = 0L;
                retryCount++;
                retryAt = (retryCount < 5) ? (now + 2000L * retryCount) : 0L;
            }
            return true;
        }

        private static Class<?> cachedDolbyClass = null;
        private static boolean dolbyClassScanned = false;

        /** 动态发现跨 ROM 杜比 Java 接口类（先查默认 BOOTCLASSPATH，再扫描第三方 ROM / 移植模块框架与 APK） */
        private static Class<?> findDolbyAudioEffectClass() {
            if (cachedDolbyClass != null) return cachedDolbyClass;
            try {
                cachedDolbyClass = Class.forName("com.dolby.dax.DolbyAudioEffect");
                return cachedDolbyClass;
            } catch (Throwable ignored) {}
            if (dolbyClassScanned) return null;
            dolbyClassScanned = true;

            List<String> candidates = new ArrayList<>();
            String[] fwDirs = {
                "/vendor/framework", "/system_ext/framework", "/product/framework",
                "/system/framework", "/odm/framework"
            };
            for (String d : fwDirs) {
                File dir = new File(d);
                File[] files = dir.listFiles();
                if (files == null) continue;
                for (File f : files) {
                    if (!f.isFile()) continue;
                    String n = f.getName().toLowerCase(Locale.US);
                    if ((n.contains("dolby") || n.contains("dax")) && (n.endsWith(".jar") || n.endsWith(".apk"))) {
                        candidates.add(f.getAbsolutePath());
                    }
                }
            }
            String[] appDirs = {
                "/system/priv-app", "/system_ext/priv-app", "/product/priv-app", "/vendor/priv-app",
                "/system/app", "/system_ext/app", "/product/app", "/vendor/app"
            };
            for (String d : appDirs) {
                File dir = new File(d);
                File[] sub = dir.listFiles();
                if (sub == null) continue;
                for (File s : sub) {
                    if (!s.isDirectory()) continue;
                    String n = s.getName().toLowerCase(Locale.US);
                    if (!n.contains("dolby") && !n.contains("dax")) continue;
                    File[] apks = s.listFiles();
                    if (apks == null) continue;
                    for (File a : apks) {
                        if (a.isFile() && a.getName().toLowerCase(Locale.US).endsWith(".apk")) {
                            candidates.add(a.getAbsolutePath());
                        }
                    }
                }
            }
            ClassLoader parent = DolbyController.class.getClassLoader();
            for (String path : candidates) {
                try {
                    dalvik.system.PathClassLoader cl = new dalvik.system.PathClassLoader(path, parent);
                    Class<?> cls = cl.loadClass("com.dolby.dax.DolbyAudioEffect");
                    cachedDolbyClass = cls;
                    log("DolbyAudioEffect 跨 ROM 动态加载成功: " + path);
                    return cls;
                } catch (Throwable ignored) {}
            }
            return null;
        }

        /** 底层兜底：通过 AudioEffect.queryEffects() 动态发现系统内任意 Dolby/DAP 音效节点（不写死厂商/ROM） */
        private AudioEffect.Descriptor findNativeDolbyDescriptor() {
            try {
                AudioEffect.Descriptor[] list = AudioEffect.queryEffects();
                if (list == null) return null;
                AudioEffect.Descriptor fallback = null;
                for (AudioEffect.Descriptor d : list) {
                    if (d == null) continue;
                    String type = d.type != null ? d.type.toString().toLowerCase(Locale.US) : "";
                    String uuid = d.uuid != null ? d.uuid.toString().toLowerCase(Locale.US) : "";
                    String name = d.name != null ? d.name.toLowerCase(Locale.US) : "";
                    String impl = d.implementor != null ? d.implementor.toLowerCase(Locale.US) : "";
                    if ("9d4921da-8225-4f29-aefa-39537a04bcaa".equals(uuid)
                            || "46d279d9-9be7-453d-9d7c-ef937f675587".equals(type)) {
                        return d;
                    }
                    if (fallback == null && (impl.contains("dolby") || name.contains("dolby")
                            || name.equals("dap") || name.contains("dax"))) {
                        fallback = d;
                    }
                }
                return fallback;
            } catch (Throwable ignored) {
                return null;
            }
        }

        void ensureInit() {
            ensureInit(0);
        }

        void ensureInit(int priority) {
            if (dax != null) return;
            long now = System.currentTimeMillis();
            if (now - lastInitTryMs < 5000L) return;
            lastInitTryMs = now;
            if (!quietReinit) {
                rawAudioEffectMode = false;
                rawDapParamSupported = false;
            }
            mGetDsOn = mSetDsOn = mGetProfile = mSetProfile = mGetProfileName = null;
            mGetIeq = mSetIeq = mGetDeEn = mSetDeEn = mGetDeAmt = mSetDeAmt = null;
            mGetVlEn = mSetVlEn = mGetVlAmt = mSetVlAmt = null;
            mGetSvEn = mSetSvEn = mGetHvEn = mSetHvEn = mGetBeEn = mSetBeEn = null;
            mGetRrEn = mSetRrEn = mGetRrAmt = mSetRrAmt = null;
            mGetDsVer = mResetProf = mRelease = mHasControl = null;
            mAeSetParam = mAeGetParam = null;

            Class<?> cls = findDolbyAudioEffectClass();
            if (cls != null) {
                try {
                    Constructor<?> ctor = cls.getConstructor(int.class, int.class);
                    dax = ctor.newInstance(priority, 0);
                    mGetDsOn = cls.getMethod("getDsOn");
                    mSetDsOn = cls.getMethod("setDsOn", boolean.class);
                    try { mGetProfile = cls.getMethod("getProfile"); mSetProfile = cls.getMethod("setProfile", int.class); } catch (Throwable ignored) {}
                    try { mGetProfileName = cls.getMethod("getProfileName", int.class); } catch (Throwable ignored) {}
                    try { mGetIeq = cls.getMethod("getIeqPreset"); mSetIeq = cls.getMethod("setIeqPreset", int.class); } catch (Throwable ignored) {}
                    try { mGetDeEn = cls.getMethod("getDialogEnhancerEnabled"); mSetDeEn = cls.getMethod("setDialogEnhancerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetDeAmt = cls.getMethod("getDialogEnhancerAmount"); mSetDeAmt = cls.getMethod("setDialogEnhancerAmount", int.class); } catch (Throwable ignored) {}
                    try { mGetVlEn = cls.getMethod("getVolumeLevelerEnabled"); mSetVlEn = cls.getMethod("setVolumeLevelerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetVlAmt = cls.getMethod("getVolumeLevelerAmount"); mSetVlAmt = cls.getMethod("setVolumeLevelerAmount", int.class); } catch (Throwable ignored) {}
                    try { mGetSvEn = cls.getMethod("getSpeakerVirtualizerEnabled"); mSetSvEn = cls.getMethod("setSpeakerVirtualizerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetHvEn = cls.getMethod("getHeadphoneVirtualizerEnabled"); mSetHvEn = cls.getMethod("setHeadphoneVirtualizerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetBeEn = cls.getMethod("getBassEnhancerEnabled"); mSetBeEn = cls.getMethod("setBassEnhancerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try {
                        mGetRrEn = cls.getMethod("getReverbReductionEnabled");
                        mSetRrEn = cls.getMethod("setReverbReductionEnabled", boolean.class);
                        mGetRrAmt = cls.getMethod("getReverbReductionAmount");
                        mSetRrAmt = cls.getMethod("setReverbReductionAmount", int.class);
                    } catch (Throwable ignored) {}
                    try { mGetDsVer = cls.getMethod("getDsVersion"); } catch (Throwable ignored) {}
                    try { mResetProf = cls.getMethod("resetProfileSpecificSettings", int.class); } catch (Throwable ignored) {}
                    try { mRelease = cls.getMethod("release"); } catch (Throwable ignored) {}
                    try { mHasControl = cls.getMethod("hasControl"); } catch (Throwable ignored) {}
                    rawAudioEffectMode = false;
                    rawDapParamSupported = false;
                    available = true;
                    poll(true);
                    log("DolbyAudioEffect 已连接 (ver=" + version + ", on=" + dsOn + ", profile=" + profile + "/" + profileName + ", hv=" + hvEnabled + ")");
                    return;
                } catch (Throwable t) {
                    dax = null;
                    available = false;
                }
            }

            // 兜底：无 DolbyAudioEffect Java 类时（例如精简类原生第三方杜比移植模块），直接挂载底层 DAP AudioEffect
            AudioEffect.Descriptor desc = findNativeDolbyDescriptor();
            if (desc != null && desc.type != null && desc.uuid != null) {
                try {
                    Constructor<AudioEffect> aeCtor = AudioEffect.class.getDeclaredConstructor(
                            java.util.UUID.class, java.util.UUID.class, int.class, int.class);
                    aeCtor.setAccessible(true);
                    AudioEffect ae = aeCtor.newInstance(desc.type, desc.uuid, priority, 0);
                    dax = ae;
                    mGetDsOn = AudioEffect.class.getMethod("getEnabled");
                    mSetDsOn = AudioEffect.class.getMethod("setEnabled", boolean.class);
                    mHasControl = AudioEffect.class.getMethod("hasControl");
                    mRelease = AudioEffect.class.getMethod("release");
                    boolean paramSupported = false;
                    try {
                        mAeSetParam = AudioEffect.class.getDeclaredMethod("setParameter", int.class, byte[].class);
                        mAeSetParam.setAccessible(true);
                        mAeGetParam = AudioEffect.class.getDeclaredMethod("getParameter", int.class, byte[].class);
                        mAeGetParam.setAccessible(true);
                        int testProf = dapGetInt(DAP_PARAM_PROFILE);
                        if (testProf >= 0 && testProf <= 16) {
                            paramSupported = true;
                        }
                    } catch (Throwable ignored) {
                        paramSupported = false;
                    }
                    rawAudioEffectMode = true;
                    rawDapParamSupported = paramSupported;
                    version = (paramSupported ? "DAP-AIDL (" : "DAP-Native (")
                            + (desc.name != null ? desc.name : desc.uuid.toString()) + ")";
                    profileName = paramSupported ? dapProfileName(profile) : "DAP Native";
                    probeAuxEffects();
                    available = true;
                    poll(true);
                    if (!quietReinit) {
                        log("Dolby 底层直连成功: " + version + " fullParam=" + rawDapParamSupported
                                + " gameDap=" + gameDapAvailable + " vqe=" + vqeAvailable
                                + " uuid=" + desc.uuid + " on=" + dsOn + " profile=" + profile + "/" + profileName);
                    }
                } catch (Throwable t) {
                    dax = null;
                    rawAudioEffectMode = false;
                    rawDapParamSupported = false;
                    available = false;
                }
            }
        }

        void releaseDaxOnly(boolean keepPublishedState) {
            if (dax != null && mRelease != null) {
                try { mRelease.invoke(dax); } catch (Throwable ignored) {}
            }
            dax = null;
            if (!keepPublishedState) {
                rawAudioEffectMode = false;
                rawDapParamSupported = false;
                available = completeRead = geqValid = false;
            }
        }

        void release() {
            stopVqe();
            releaseStereo();
            releaseDaxOnly(false);
        }

        boolean poll(boolean force) {
            ensureInit();
            if (dax == null) return false;
            long now = System.currentTimeMillis();
            if (!force && now - lastPollMs < 2000L) return false;
            lastPollMs = now;
            try {
                String before = captureCurrent().encode();
                if (gameDapFx != null) {
                    try { gameDapEnabled=gameDapFx.hasControl() && gameDapFx.getEnabled(); }
                    catch (Throwable ignored) { gameDapEnabled=false; }
                    if (!gameDapEnabled) setGameDapEnabled(false);
                }
                boolean pOn = dsOn;
                int pProf = profile;
                boolean pHv = hvEnabled;
                boolean pSpat = spatEnabled;
                boolean pHt = headTrackerAvailable, pActive=headTrackingActive;
                int pTracker=trackerSetting;
                if (rawAudioEffectMode && rawDapParamSupported) {
                    boolean okRead = true;
                    boolean gValid = false;
                    boolean enAe = (mGetDsOn != null) && ((Boolean) mGetDsOn.invoke(dax)).booleanValue();
                    dapEngineEnabled = enAe;
                    try {
                        dapParamEnabled = dapGetInt(DAP_PARAM_ENABLE) == 1;
                        dsOn = enAe && dapParamEnabled;
                    } catch (Throwable ignored) { okRead = false; dsOn = enAe; dapParamEnabled = false; }
                    // Profile is mandatory. Drop a stale AudioEffect after audioserver death.
                    int newProfile = dapGetInt(DAP_PARAM_PROFILE);
                    if (newProfile < 0 || newProfile > 7) throw new IllegalStateException("invalid DAP profile");
                    profile = newProfile;
                    profileName = dapProfileName(newProfile);
                    try { ieqPreset = dapGetProfInt(DS_IEQ, newProfile); } catch (Throwable ignored) { okRead = false; }
                    try { ieqAmount = clampInt(dapGetProfInt(DS_IEA, newProfile), 0, 16); } catch (Throwable ignored) { okRead = false; }
                    try { deEnabled = dapGetProfInt(DS_DE_EN, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { deAmount = clampInt(dapGetProfInt(DS_DE_AMT, newProfile), 0, 16); } catch (Throwable ignored) { okRead = false; }
                    try { deDuck = clampInt(dapGetProfInt(DS_DED, newProfile), 0, 16); } catch (Throwable ignored) { okRead = false; }
                    try { vlEnabled = dapGetProfInt(DS_VL_EN, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { vlAmount = clampInt(dapGetProfInt(DS_VL_AMT, newProfile), 0, 10); } catch (Throwable ignored) { okRead = false; }
                    try { vlInTarget = clampInt(dapGetProfInt(DS_VL_IN, newProfile), -640, 0); } catch (Throwable ignored) { okRead = false; }
                    try { vlOutTarget = clampInt(dapGetProfInt(DS_VL_OUT, newProfile), -640, 0); } catch (Throwable ignored) { okRead = false; }
                    try { svEnabled = dapGetProfInt(DS_SV, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { hvEnabled = dapGetProfInt(DS_HV, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { beEnabled = dapGetProfInt(DS_BE_EN, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { vbEnabled = dapGetProfInt(DS_VBON, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try { stereoWidening = clampInt(dapGetProfInt(DS_VSSD, newProfile), 4, 160); } catch (Throwable ignored) { okRead = false; }
                    try { geqEnabled = dapGetProfInt(DS_GEON, newProfile) != 0; } catch (Throwable ignored) { okRead = false; }
                    try {
                        int[] gg = dapGetProfIntArray(DS_GEBG, newProfile, 20);
                        geqGains = gg; gValid = true;
                    } catch (Throwable ignored) { okRead = false; }
                    geqValid = gValid;
                    completeRead = okRead;
                } else {
                    if (mGetDsOn != null) dsOn = ((Boolean) mGetDsOn.invoke(dax)).booleanValue();
                    if (!rawAudioEffectMode) {
                        if (mGetProfile != null) profile = ((Integer) mGetProfile.invoke(dax)).intValue();
                        if (mGetProfileName != null) {
                            try {
                                Object pn = mGetProfileName.invoke(dax, profile);
                                profileName = (pn != null) ? String.valueOf(pn) : ("Profile " + profile);
                            } catch (Throwable ignored) {}
                        }
                        if (mGetIeq != null) ieqPreset = ((Integer) mGetIeq.invoke(dax)).intValue();
                        if (mGetDeEn != null) deEnabled = ((Boolean) mGetDeEn.invoke(dax)).booleanValue();
                        if (mGetDeAmt != null) deAmount = ((Integer) mGetDeAmt.invoke(dax)).intValue();
                        if (mGetVlEn != null) vlEnabled = ((Boolean) mGetVlEn.invoke(dax)).booleanValue();
                        if (mGetVlAmt != null) vlAmount = ((Integer) mGetVlAmt.invoke(dax)).intValue();
                        if (mGetSvEn != null) svEnabled = ((Boolean) mGetSvEn.invoke(dax)).booleanValue();
                        if (mGetHvEn != null) hvEnabled = ((Boolean) mGetHvEn.invoke(dax)).booleanValue();
                        if (mGetBeEn != null) beEnabled = ((Boolean) mGetBeEn.invoke(dax)).booleanValue();
                        if (mGetRrEn != null) rrEnabled = ((Boolean) mGetRrEn.invoke(dax)).booleanValue();
                        if (mGetRrAmt != null) rrAmount = ((Integer) mGetRrAmt.invoke(dax)).intValue();
                        if (version.isEmpty() && mGetDsVer != null) {
                            Object v = mGetDsVer.invoke(dax);
                            if (v != null) version = String.valueOf(v);
                        }
                    }
                }
                pollSpatializerState();
                available = true;
                return (!before.equals(captureCurrent().encode()) || pOn != dsOn || pProf != profile || pHv != hvEnabled || pSpat != spatEnabled || pHt != headTrackerAvailable || pActive!=headTrackingActive || pTracker!=trackerSetting);
            } catch (Throwable t) {
                release();
                autoWasOn=false;
                return false;
            }
        }

        void awaitRead(java.util.function.BooleanSupplier verified) throws Exception {
            // The adapter acknowledges writes before its endpoint cache has settled.
            for (int ms : new int[]{55,80,150,240}) {
                Thread.sleep(ms);
                poll(true);
                if (available && (!rawDapParamSupported || completeRead) && verified.getAsBoolean()) return;
            }
            throw new IllegalStateException("readback mismatch");
        }

        static int parseRange(String k, String v, int lo, int hi) {
            int n = Integer.parseInt(v);
            if (n < lo || n > hi) throw new IllegalArgumentException(k + " out of range");
            return n;
        }

        void executeCommand(String k, String v) throws Exception {
            boolean bv = "1".equals(v) || "true".equals(v) || "on".equals(v);
            if ("vqe_on".equals(k)) {
                if(!v.matches("0|1|true|false|on|off"))throw new IllegalArgumentException(k);
                setVqe(bv);return;
            }
            if ("head_tracking".equals(k)) {
                if (!v.matches("0|1|true|false|on|off")) throw new IllegalArgumentException(k);
                setTracker(bv);
                return;
            }
            if ("recenter_spatializer".equals(k)) {
                pollSpatializerState();
                if (!headTrackingActive || !recenterSpatializer()) throw new UnsupportedOperationException("head tracker");
                return;
            }
            if ("spatializer_on".equals(k)) {
                if (!setSpatializerEnabled(bv)) throw new UnsupportedOperationException(k);
                Thread.sleep(100);
                pollSpatializerState();
                if (spatEnabled != bv) throw new IllegalStateException("spatializer readback");
                return;
            }
            ensureControl();
            poll(true);
            if (dax==null || !hasControl() || (rawDapParamSupported && !completeRead))
                throw new IllegalStateException("DAP unavailable");
            // Restore temporary tuning before leaving its underlying DAX profile.
            boolean leave = k.equals("profile") || k.equals("scene_preset") || k.equals("reset")
                || (k.equals("on") && !bv);
            boolean podcast=k.equals("podcast_mode");
            boolean speech=podcast || k.equals("voice_mode");
            if (leave || (bv && (speech || k.equals("night_mode")))) {
                if (preVoiceScene!=null && (!speech || preVoiceScene.podcastRestore!=podcast)) {
                    writeScene(preVoiceScene);
                    preVoiceScene=null;
                    saveCurrentToActiveScene();
                }
                if (nightMode && !k.equals("night_mode")) {
                    writeScene(preNightScene);
                    preNightScene=null; nightMode=false;
                    saveCurrentToActiveScene();
                }
            }
            DolbyScene s=captureCurrent();
            switch (k) {
                case "podcast_mode":
                case "voice_mode":
                    if (!rawDapParamSupported) throw new UnsupportedOperationException(k);
                    if (bv && preVoiceScene==null) {
                        // SM8650 Voice endpoint controls, not an extra profile in this DAX build.
                        boolean hp="headphone".equals(activeScene);
                        DolbyScene prior=captureCurrent();
                        if (podcast) s.tunePodcast(hp);
                        else {
                            s.on=true; s.ieq=1; s.ieqAmt=hp?8:5; s.deOn=true; s.deAmt=hp?6:9;
                            s.deDuck=0; s.vlOn=true; s.vlAmt=0; s.vlInTarget=s.vlOutTarget=-256;
                            s.beOn=false; s.vbOn=!hp; s.svOn=s.hvOn=false; s.vssd=4;
                            s.gameDapOn=false; s.geqOn=true; s.gains=new int[20];
                        }
                        try { writeScene(s); }
                        catch (Exception e) { writeScene(prior); throw e; }
                        prior.podcastRestore=podcast;
                        preVoiceScene=prior;
                    } else if (!bv && preVoiceScene!=null && preVoiceScene.podcastRestore==podcast) {
                        writeScene(preVoiceScene);
                        preVoiceScene=null;
                    }
                    break;
                case "vl_tune":
                    if (!rawDapParamSupported) throw new UnsupportedOperationException(k);
                    s.vlInTarget=-256;
                    s.vlOutTarget=s.vlAmt==0 ? -320 : -256;
                    writeScene(s);
                    break;
                case "on":
                    power(bv);
                    awaitRead(() -> powerMatches(bv));
                    break;
                case "profile": {
                    int pid = parseRange(k, v, 0, 7);
                    if (rawDapParamSupported) dapSetInt(DAP_PARAM_PROFILE, pid);
                    else if (mSetProfile != null) mSetProfile.invoke(dax, pid);
                    else throw new UnsupportedOperationException(k);
                    awaitRead(() -> profile == pid);
                    break;
                }
                case "reset": {
                    int pid = v.isEmpty() ? profile : parseRange(k, v, 0, 7);
                    if (rawDapParamSupported) dapSetInt(DAP_PARAM_RESET_PROF, pid);
                    else if (mResetProf != null) mResetProf.invoke(dax, pid);
                    else throw new UnsupportedOperationException(k);
                    awaitRead(() -> true);
                    break;
                }
                case "gamedap_on":
                    if (bv && !dsOn) throw new IllegalStateException("DAP must be enabled for GameDAP");
                    if (!setGameDapEnabled(bv)) throw new UnsupportedOperationException(k);
                    break;
                case "night_mode":
                    if (bv && !nightMode) {
                        DolbyScene prior=captureCurrent();
                        s.on=true; s.vlOn=true; s.vlAmt=7;
                        s.deOn=true; s.deAmt=5; s.beOn=false; s.vbOn=false;
                        try { writeScene(s); }
                        catch (Exception e) { writeScene(prior); throw e; }
                        preNightScene=prior; nightMode=true;
                    } else if (!bv && nightMode) {
                        writeScene(preNightScene);
                        preNightScene=null; nightMode=false;
                    }
                    break;
                case "scene_preset": {
                    if (v.startsWith("spk_")) {
                        DolbyScene prior=captureCurrent();
                        try { writeScene(DolbyScene.speakerPreset(v)); }
                        catch (Exception e) { writeScene(prior); throw e; }
                        break;
                    }
                    DolbyScene sp = DolbyScene.defaultHeadphone();
                    if ("hp_direct".equals(v)) {
                        sp.on = false;
                        sp.hvOn = false;
                    } else if ("hp_cinema".equals(v)) {
                        sp.on = true; sp.profile = 1; sp.ieq = 0;
                        sp.hvOn = true; sp.deOn = true; sp.deAmt = 4;
                        sp.vlOn = true; sp.vlAmt = 3; sp.beOn = false;
                    } else if ("hp_game".equals(v)) {
                        sp.on = true; sp.profile = 3; sp.ieq = 0;
                        sp.hvOn = true; sp.deOn = true; sp.deAmt = 3;
                        sp.vlOn = false; sp.beOn = false; sp.gameDapOn = true;
                    } else if ("hp_spatial".equals(v)) {
                        // defaultHeadphone() already matches hp_spatial
                    } else if ("hp_commute".equals(v)) {
                        sp.on = true; sp.profile = 6; sp.ieq = 0;
                        sp.hvOn = false; sp.deOn = true; sp.deAmt = 4;
                        sp.vlOn = true; sp.vlAmt = 6;
                    } else {
                        throw new IllegalArgumentException("unknown scene_preset: " + v);
                    }
                    if ("hp_direct".equals(v)) {
                        power(false);
                        awaitRead(() -> powerMatches(false));
                    } else writeScene(sp);
                    break;
                }
                default:
                    if (!rawDapParamSupported && rawAudioEffectMode) throw new UnsupportedOperationException(k);
                    switch (k) {
                        case "ieq": s.ieq = parseRange(k, v, 0, 3); break;
                        case "de_on": s.deOn = bv; break;
                        case "de_amt": s.deAmt = parseRange(k, v, 0, 16); break;
                        case "vl_on": s.vlOn = bv; break;
                        case "vl_amt": s.vlAmt = parseRange(k, v, 0, 10); break;
                        case "sv_on": s.svOn = bv; break;
                        case "hv_on": s.hvOn = bv; break;
                        case "be_on": s.beOn = bv; break;
                        case "rr_on":
                            if (mSetRrEn == null) throw new UnsupportedOperationException(k);
                            s.rrOn = bv; break;
                        case "rr_amt":
                            if (mSetRrAmt == null) throw new UnsupportedOperationException(k);
                            s.rrAmt = parseRange(k, v, 0, 10); break;
                        default:
                            if (!rawDapParamSupported) throw new UnsupportedOperationException(k);
                            switch (k) {
                                case "ieq_amt": s.ieqAmt = parseRange(k, v, 0, 16); break;
                                case "de_duck": s.deDuck = parseRange(k, v, 0, 16); break;
                                case "vl_in_target": s.vlInTarget = parseRange(k, v, -640, 0); break;
                                case "vl_out_target": s.vlOutTarget = parseRange(k, v, -640, 0); break;
                                case "vb_on": s.vbOn = bv; break;
                                case "vssd": s.vssd = parseRange(k, v, 4, 160); break;
                                case "geq_on": s.geqOn=bv; break;
                                case "geq_flat": s.gains=new int[20]; break;
                                case "geq_gains":
                                    String[] parts=v.split(",");
                                    if (parts.length!=20) throw new IllegalArgumentException("20 GEQ bands required");
                                    s.gains=new int[20];
                                    for(int i=0;i<20;i++) {
                                        int g=Integer.parseInt(parts[i]);
                                        if(g < -576 || g > 576) throw new IllegalArgumentException("GEQ range");
                                        s.gains[i]=g;
                                    }
                                    s.geqOn=true; break;
                                case "synergy_align":
                                    s.beOn=s.vbOn=s.geqOn=s.svOn=s.vlOn=false; s.ieq=0; break;
                                default: throw new UnsupportedOperationException(k);
                            }
                    }
                    writeScene(s);
            }
            saveCurrentToActiveScene();
        }

        String runRequest(String line) {
            int sep=line.indexOf('=');
            if (sep<=0) return "ERR invalid request";
            String key=line.substring(0,sep), val=line.substring(sep+1);
            for (int attempt=0; ;attempt++) {
                try {
                    executeCommand(key,val);
                    log("DOLBY_SET "+key+"="+val);
                    return "OK dolby "+key+"="+val;
                } catch (Exception e) {
                    Throwable cause=e.getCause()==null ? e : e.getCause();
                    if (attempt==0 && cause instanceof IllegalStateException && !key.equals("night_mode") && !key.equals("voice_mode") && !key.equals("podcast_mode")) {
                        lastInitTryMs=0;
                        continue;
                    }
                    log("DOLBY_ERROR "+key+" "+cause);
                    return "ERR "+key+" "+cause;
                } finally { yieldControlIfElevated(); }
            }
        }

        // Switch only the active profile index. Never overwrite a profile bank or saved scene.
        final File profileJournal=new File(DIR,"app_profile.pending");
        volatile int appProfile=-1;
        int appBase=-1;
        boolean journalChecked, appHeld;
        String playbackPackage="";
        void updatePlaybackPackage(String pkg) {
            if (!playbackPackage.equals(pkg)) appHeld=false;
            playbackPackage=pkg;
        }
        long appRetry;
        void readAppJournal() {
            if (journalChecked) return;
            journalChecked=true;
            String line=readText(profileJournal.getPath());
            if (line!=null && line.trim().matches("[0-7],[0-7]")) {
                appBase=line.trim().charAt(0)-'0';
                appProfile=line.trim().charAt(2)-'0';
            }
        }
        void clearAppProfile() {
            appProfile=appBase=-1;
            if (profileJournal.exists() && !profileJournal.delete()) log("DAP app restore record not removed");
        }
        void changeAppIndex(int index) throws Exception {
            ensureControl();
            try {
                if (!hasControl()) throw new IllegalStateException("DAP control");
                dapSetInt(DAP_PARAM_PROFILE,index);
                awaitRead(()->profile==index);
            } finally { yieldControlIfElevated(); }
        }
        boolean releaseAppProfile() throws Exception {
            if (appProfile<0) return false;
            if (!available || !rawDapParamSupported || !completeRead) throw new IllegalStateException("DAP unavailable");
            if (profile==appProfile && profile!=appBase) changeAppIndex(appBase);
            clearAppProfile();
            return true;
        }
        boolean syncAppProfile(int request) throws Exception {
            if (request<0) appHeld=false;
            if (!available || !rawDapParamSupported || !completeRead) return false;
            if (appProfile>=0 && profile!=appProfile) {
                // An external control changed the profile. Respect it until playback ends.
                clearAppProfile();
                appHeld=request>=0;
                return true;
            }
            if (request<0 || appHeld || nightMode || preVoiceScene!=null || gameDapEnabled ||
                    !powerMatches(true) || !"none".equals(musicPolicyActive)) return releaseAppProfile();
            if (request==appProfile || guardAt!=0 ||
                    System.currentTimeMillis()<appRetry || retryAt>0) return false;
            releaseAppProfile();
            if (request==profile) return false;
            File tmp=new File(DIR,"app_profile.pending.tmp");
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write((profile + "," + request).getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                Files.move(tmp.toPath(), profileJournal.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                appBase=profile;
                appProfile=request;
                changeAppIndex(request);
                return true;
            } catch (Exception e) {
                appRetry=System.currentTimeMillis()+10000;
                poll(true);
                releaseAppProfile();
                throw e;
            }
        }

        boolean processCommandFile(boolean knownRoute, boolean musicManaged, boolean isSpeaker) {
            File queue=new File(DIR,"dolby_queue");
            File[] jobs=queue.listFiles((d,n)->n.endsWith(".req") || n.endsWith(".ack") || n.endsWith(".run") || n.endsWith(".tmp"));
            boolean changed=false;
            if (jobs!=null && jobs.length>0) {
                Arrays.sort(jobs);
                long started=System.nanoTime();
                for(File job:jobs) {
                    if (System.nanoTime()-started>300000000L) break;
                    String name=job.getName();
                    if (!name.endsWith(".req")) {
                        long maxAge = name.endsWith(".tmp") ? 15000L : 60000L;
                        if (System.currentTimeMillis()-job.lastModified()>maxAge) job.delete();
                        continue;
                    }
                    String base=job.getPath().substring(0,job.getPath().length()-4);
                    File claimed=new File(base+".run");
                    if(!job.renameTo(claimed)) continue;
                    String line=readText(claimed.getPath());
                    String result;
                    if (line==null || System.currentTimeMillis()-claimed.lastModified()>7000) {
                        result = "ERR expired request";
                    } else if (line.trim().equals("vqe_on=0")) {
                        stopVqe();
                        result="OK dolby vqe_on=0";
                    } else if (!knownRoute) {
                        result = "ERR route unavailable";
                    } else if (line.startsWith("scene_preset=") &&
                            (isSpeaker != line.startsWith("scene_preset=spk_") ||
                             !activeScene.equals(isSpeaker ? "speaker" : "headphone"))) {
                        result = "ERR 当前输出与杜比预设不匹配";
                    } else if (musicManaged && !line.startsWith("head_tracking=") && !line.startsWith("recenter_spatializer=")
                            && (!line.startsWith("spatializer_on=") || !isSpeaker)) {
                        result = "ERR 音乐推荐正在托管杜比与空间音频，请先切为「沿用个人杜比」";
                    } else {
                        try {
                            if (!playbackPackage.isEmpty() && !line.startsWith("vqe_on=") && !line.startsWith("head_tracking=") &&
                                    !line.startsWith("spatializer_on=") && !line.startsWith("recenter_spatializer=")) {
                                releaseAppProfile();
                                appHeld=true;
                            }
                            result = runRequest(line.trim());
                        } catch (Exception e) { result="ERR 无法恢复应用切换前的杜比情景"; }
                    }
                    try {
                        Files.write(claimed.toPath(),(result+"\n").getBytes(StandardCharsets.UTF_8));
                        Files.move(claimed.toPath(),new File(base+".ack").toPath(),
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    } catch(IOException e) { log("DAP ack "+e); }
                    changed=true;
                }
            }
            // Consume commands queued by a pre-upgrade CLI only.
            File old=new File(DOLBY_CMD), batch=new File(DOLBY_CMD+".old");
            if(old.exists() && old.renameTo(batch)) {
                String txt=readText(batch.getPath());
                if(knownRoute && !musicManaged && txt!=null) for(String line:txt.split("\n")) runRequest(line.trim());
                batch.delete();
                changed=true;
            }
            return changed;
        }
    }

    // -------------------------------------------------------------------------
    // 通知栏实时状态常驻显示（原生 cmd notification 异步更新，零阻塞）
    // -------------------------------------------------------------------------

    static final class BtCodecProbe {
        static final class SelectableCodec {
            int type;
            String name;
            int srMask;
            int bitsMask;
            int prio;
        }

        static final class BtProfile {
            String addr;
            String name;
            int codecType;
            int srMask;
            int bitsMask;
            long s1;
        }

        static final String BT_PROFILES_CONF = "/data/adb/spk-eq/bt_profiles.conf";
        static final String BT_SAVE_PREF_FLAG = "/data/adb/spk-eq/bt_save_pref.flag";

        String codec = "";
        int codecType = -1;
        int sampleRate = 0;
        int sampleRateMask = 0;
        int bits = 0;
        int bitsMask = 0;
        int bitrateKbps = 0;
        long codecSpecific1 = 0L;
        String qualityMode = "";
        int localMaxSr = 0;
        boolean lhdcModActive = false;
        String deviceAddr = "";
        String deviceName = "";
        long droppedTotal = -1L;
        int droppedDelta = 0;
        int queueLen = 0;
        String linkHealth = "good";
        String savedSummary = "";
        String autoNote = "";
        long lastPollMs = 0L;
        long fastPollUntilMs = 0L;
        long btConnectedAtMs = 0L;
        String restoredAddr = "";
        String appBtOverrideMode = "";
        long appBtSavedS1 = -1L;
        long smartOrigS1 = -1L;
        int smartBadStreak = 0;
        long smartGoodSinceMs = 0L;
        long lastAutoApplyMs = 0L;
        List<SelectableCodec> selectable = new ArrayList<>();

        private static boolean isLhdcV5Type(int type) { return type == 19; }
        private static boolean isLhdcLegacyType(int type) { return type == 18 || type == 12 || type == 10 || type == 9; }

        private static String s1ShortLabel(int type, long s1) {
            if (isLhdcV5Type(type)) {
                if (s1 == 32777L) return "ABR";
                if (s1 == 32776L) return "1000k";
                if (s1 == 32775L) return "900k";
                if (s1 == 32774L) return "500k";
                if (s1 == 32773L) return "400k";
                if (s1 == 32772L) return "320k";
                if (s1 == 32771L) return "256k";
                if (s1 == 32770L) return "192k";
                if (s1 == 32769L) return "160k";
                if (s1 == 32768L) return "128k";
            } else if (isLhdcLegacyType(type)) {
                if (s1 == 32771L) return "900k";
                if (s1 == 32770L) return "500k";
                if (s1 == 32769L) return "400k";
                if (s1 == 32768L) return "256k";
                if (s1 == 32772L) return "ABR";
            } else if (type == 4) {
                if (s1 == 1000L) return "990k";
                if (s1 == 1001L) return "660k";
                if (s1 == 1002L) return "330k";
                if (s1 == 1003L) return "ABR";
            }
            return "";
        }

        private static String codecShortName(int type) {
            switch (type) {
                case 19: return "LHDC V5";
                case 18: return "LHDC V3";
                case 16: return "aptX Adaptive";
                case 12: return "LHDC V5";
                case 10: return "LHDC V3";
                case 9: return "LHDC V2";
                case 4: return "LDAC";
                case 3: return "aptX HD";
                case 2: return "aptX";
                case 1: return "AAC";
                case 0: return "SBC";
                default: return "Codec#" + type;
            }
        }

        private static String formatProfileSummary(BtProfile p) {
            if (p == null) return "";
            int sr = maxSrFromMask(p.srMask);
            String srTxt = sr > 0 ? ((sr % 1000 == 0 ? String.valueOf(sr / 1000) : String.format(Locale.US, "%.1f", sr / 1000.0)) + "kHz") : "";
            int b = (p.bitsMask & 0x04) != 0 ? 32 : ((p.bitsMask & 0x02) != 0 ? 24 : ((p.bitsMask & 0x01) != 0 ? 16 : 0));
            String q = s1ShortLabel(p.codecType, p.s1);
            StringBuilder sb = new StringBuilder(codecShortName(p.codecType));
            if (!srTxt.isEmpty()) sb.append(" · ").append(srTxt);
            if (b > 0) sb.append("/").append(b).append("bit");
            if (!q.isEmpty()) sb.append(" · ").append(q);
            return sb.toString();
        }

        private static Map<String, BtProfile> loadProfiles() {
            Map<String, BtProfile> map = new LinkedHashMap<>();
            String txt = readText(BT_PROFILES_CONF);
            if (txt == null) return map;
            for (String raw : txt.split("\n")) {
                String line = raw.replace("\r", "").trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] ps = line.split("\\|", 6);
                if (ps.length < 6) continue;
                try {
                    BtProfile p = new BtProfile();
                    p.addr = ps[0].trim();
                    p.name = ps[1].trim();
                    p.codecType = Integer.parseInt(ps[2].trim());
                    p.srMask = Integer.parseInt(ps[3].trim());
                    p.bitsMask = Integer.parseInt(ps[4].trim());
                    p.s1 = Long.parseLong(ps[5].trim());
                    if (!p.addr.isEmpty()) map.put(p.addr, p);
                } catch (Throwable ignored) {}
            }
            return map;
        }

        private static void saveProfile(BtProfile prof) {
            if (prof == null || prof.addr == null || prof.addr.isEmpty()) return;
            Map<String, BtProfile> map = loadProfiles();
            map.put(prof.addr, prof);
            StringBuilder sb = new StringBuilder();
            for (BtProfile p : map.values()) {
                String cleanName = (p.name == null ? "" : p.name).replace("|", " ").replace("\n", " ").replace("\r", "");
                sb.append(p.addr).append('|').append(cleanName).append('|')
                  .append(p.codecType).append('|').append(p.srMask).append('|')
                  .append(p.bitsMask).append('|').append(p.s1).append('\n');
            }
            try {
                File tmp = new File(BT_PROFILES_CONF + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    fos.getFD().sync();
                }
                tmp.setReadable(true, false);
                if (!tmp.renameTo(new File(BT_PROFILES_CONF))) tmp.delete();
            } catch (Throwable ignored) {}
        }

        private void applyAsyncNoSave(final int t, final int srM, final int btM, final long s1, final String note) {
            lastAutoApplyMs = System.currentTimeMillis();
            fastPollUntilMs = lastAutoApplyMs + 3000L;
            autoNote = note != null ? note : "";
            log("蓝牙自动调节: " + autoNote + " (type=" + t + " sr=" + srM + " bits=" + btM + " s1=" + s1 + ")");
            new Thread(() -> {
                try {
                    String spkeqBin = "/data/adb/modules/spk_eq_master/bin/spkeq";
                    if (!new File(spkeqBin).exists()) return;
                    Process p = new ProcessBuilder("sh", spkeqBin, "btcodec", "--nosave",
                            String.valueOf(t), String.valueOf(srM), String.valueOf(btM), String.valueOf(s1))
                            .redirectErrorStream(true).start();
                    p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS);
                    try { p.destroy(); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {}
            }, "bt-auto-codec").start();
        }

        void consumeSavePrefFlag() {
            File sf = new File(BT_SAVE_PREF_FLAG);
            if (!sf.exists()) return;
            String txt = readText(BT_SAVE_PREF_FLAG);
            try { sf.delete(); } catch (Throwable ignored) {}
            if (txt == null || deviceAddr.isEmpty()) return;
            String[] ps = txt.trim().split("\\s+");
            if (ps.length < 4) return;
            try {
                BtProfile p = new BtProfile();
                p.addr = deviceAddr;
                p.name = deviceName;
                p.codecType = Integer.parseInt(ps[0]);
                p.srMask = Integer.parseInt(ps[1]);
                p.bitsMask = Integer.parseInt(ps[2]);
                p.s1 = Long.parseLong(ps[3]);
                saveProfile(p);
                savedSummary = formatProfileSummary(p);
                smartOrigS1 = -1L;
                smartBadStreak = 0;
                autoNote = "";
                log("已记住耳机偏好 [" + (deviceName.isEmpty() ? deviceAddr : deviceName) + "] -> " + savedSummary);
            } catch (Throwable ignored) {}
        }

        void autoManage(boolean isBt, EngineConfig cfg, AppRule activeRule) {
            if (!isBt) {
                btConnectedAtMs = 0L;
                restoredAddr = "";
                appBtOverrideMode = "";
                appBtSavedS1 = -1L;
                smartOrigS1 = -1L;
                smartBadStreak = 0;
                smartGoodSinceMs = 0L;
                autoNote = "";
                return;
            }
            consumeSavePrefFlag();
            long now = System.currentTimeMillis();
            if (btConnectedAtMs == 0L) btConnectedAtMs = now;
            if (deviceAddr.isEmpty() || codecType < 0) return;

            Map<String, BtProfile> profs = loadProfiles();
            BtProfile saved = profs.get(deviceAddr);
            savedSummary = formatProfileSummary(saved);

            // 1) 重连自动恢复该耳机偏好（连接稳定 1.2s 后执行一次）
            if (cfg.btAutoRestore && saved != null && !deviceAddr.equals(restoredAddr) && (now - btConnectedAtMs >= 1200L)) {
                restoredAddr = deviceAddr;
                boolean needRestore = (saved.codecType != codecType)
                        || (saved.srMask > 0 && saved.srMask != sampleRateMask)
                        || (saved.bitsMask > 0 && saved.bitsMask != bitsMask)
                        || (saved.s1 > 0L && saved.s1 != codecSpecific1);
                if (needRestore && (now - lastAutoApplyMs >= 2500L)) {
                    applyAsyncNoSave(saved.codecType, saved.srMask, saved.bitsMask, saved.s1,
                            "已按记忆恢复：" + savedSummary);
                    return;
                }
            }

            // 2) 前台 App 规则联动蓝牙低延迟 / 高音质
            String wantBtMode = (cfg.appAuto && activeRule != null) ? activeRule.btMode : "";
            boolean isLhdcV5 = isLhdcV5Type(codecType);
            boolean isLhdc = isLhdcV5 || isLhdcLegacyType(codecType);
            boolean isLdac = (codecType == 4);
            if ((isLhdc || isLdac) && !wantBtMode.equals(appBtOverrideMode) && (now - lastAutoApplyMs >= 2500L)) {
                if ("lowlat".equals(wantBtMode)) {
                    if (appBtOverrideMode.isEmpty()) {
                        appBtSavedS1 = (smartOrigS1 > 0L) ? smartOrigS1 : codecSpecific1;
                    }
                    long lowS1 = isLhdcV5 ? 32771L : (isLhdc ? 32768L : 1002L);
                    appBtOverrideMode = "lowlat";
                    if (codecSpecific1 != lowS1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, lowS1,
                                "App 联动低延迟 (" + (activeRule != null ? activeRule.label : "") + ")");
                        return;
                    }
                } else if ("hires".equals(wantBtMode)) {
                    long lowGuard = isLhdcV5 ? 32771L : 32768L;
                    long hiS1 = (saved != null && saved.codecType == codecType && saved.s1 > 0L && saved.s1 != lowGuard && saved.s1 != 1002L)
                            ? saved.s1 : (isLhdcV5 ? 32775L : (isLhdc ? 32770L : 1000L));
                    appBtOverrideMode = "hires";
                    if (codecSpecific1 != hiS1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, hiS1,
                                "App 联动高音质 (" + (activeRule != null ? activeRule.label : "") + ")");
                        return;
                    }
                } else {
                    // 退出低延迟 App，恢复先前或已保存的高音质码率
                    long restoreS1 = appBtSavedS1 > 0L ? appBtSavedS1
                            : ((saved != null && saved.codecType == codecType && saved.s1 > 0L) ? saved.s1 : -1L);
                    appBtOverrideMode = "";
                    appBtSavedS1 = -1L;
                    if (restoreS1 > 0L && restoreS1 != codecSpecific1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, restoreS1,
                                "退出游戏已恢复 " + s1ShortLabel(codecType, restoreS1));
                        return;
                    }
                }
            }

            // 3) 强干扰智能防卡顿「聪明降档」（仅降一档防掉至 256k，稳定 20s 后自动回升）
            if (!cfg.btSmartAbr || !"lowlat".equals(appBtOverrideMode)) {
                if (cfg.btSmartAbr && (isLhdc || isLdac) && (now - lastAutoApplyMs >= 4000L)) {
                    if ("poor".equals(linkHealth)) {
                        smartBadStreak++;
                        smartGoodSinceMs = 0L;
                        if (smartBadStreak >= 2) {
                            smartBadStreak = 0;
                            long stepDown = -1L;
                            if (isLhdcV5 && codecSpecific1 == 32776L) stepDown = 32775L; // 1000k -> 900k
                            else if (isLhdcV5 && codecSpecific1 == 32775L) stepDown = 32774L; // 900k -> 500k
                            else if (isLhdcV5 && codecSpecific1 == 32774L) stepDown = 32773L; // 500k -> 400k
                            else if (!isLhdcV5 && isLhdc && codecSpecific1 == 32771L) stepDown = 32770L; // 900k -> 500k
                            else if (!isLhdcV5 && isLhdc && codecSpecific1 == 32770L) stepDown = 32769L; // 500k -> 400k
                            else if (isLdac && codecSpecific1 == 1000L) stepDown = 1001L; // 990k -> 660k
                            if (stepDown > 0L) {
                                if (smartOrigS1 < 0L) smartOrigS1 = codecSpecific1;
                                applyAsyncNoSave(codecType, sampleRateMask, bitsMask, stepDown,
                                        "链路干扰已自动降一档至 " + s1ShortLabel(codecType, stepDown));
                            }
                        }
                    } else if ("good".equals(linkHealth)) {
                        smartBadStreak = 0;
                        if (smartOrigS1 > 0L && smartOrigS1 != codecSpecific1) {
                            if (smartGoodSinceMs == 0L) smartGoodSinceMs = now;
                            else if (now - smartGoodSinceMs >= 20000L) {
                                long targetUp = smartOrigS1;
                                smartOrigS1 = -1L;
                                smartGoodSinceMs = 0L;
                                applyAsyncNoSave(codecType, sampleRateMask, bitsMask, targetUp,
                                        "链路恢复已自动回升至 " + s1ShortLabel(codecType, targetUp));
                            }
                        } else {
                            smartGoodSinceMs = 0L;
                        }
                    } else {
                        smartGoodSinceMs = 0L;
                    }
                } else {
                    smartBadStreak = 0;
                    smartGoodSinceMs = 0L;
                }
            }
        }

        void checkLhdcMod() {
            lhdcModActive = new File("/data/vendor/lhdcv5/shim.so").exists()
                    || (new File("/data/adb/modules/lhdcv5-real").isDirectory()
                        && !new File("/data/adb/modules/lhdcv5-real/disable").exists());
        }

        private static String extractBetween(String s, String prefix, String endChars) {
            int idx = s.indexOf(prefix);
            if (idx < 0) return "";
            int st = idx + prefix.length();
            int ed = st;
            while (ed < s.length() && endChars.indexOf(s.charAt(ed)) < 0) ed++;
            return s.substring(st, ed).trim();
        }

        private static int parseFirstInt(String s) {
            if (s == null) return 0;
            int n = 0;
            boolean found = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') {
                    n = n * 10 + (c - '0');
                    found = true;
                } else if (found) {
                    break;
                }
            }
            return found ? n : 0;
        }

        private static int parseHexOrInt(String s) {
            if (s == null) return 0;
            s = s.trim();
            int lp = s.indexOf('(');
            if (lp >= 0) s = s.substring(0, lp).trim();
            try {
                if (s.startsWith("0x") || s.startsWith("0X")) {
                    return Integer.parseInt(s.substring(2), 16);
                }
                return Integer.parseInt(s);
            } catch (Throwable ignored) {
                return 0;
            }
        }

        private static int maxSrFromMask(int mask) {
            if ((mask & 0x20) != 0) return 192000;
            if ((mask & 0x10) != 0) return 176400;
            if ((mask & 0x08) != 0) return 96000;
            if ((mask & 0x04) != 0) return 88200;
            if ((mask & 0x02) != 0) return 48000;
            if ((mask & 0x01) != 0) return 44100;
            return 0;
        }

        private static List<SelectableCodec> parseCapsArray(String line, String key) {
            List<SelectableCodec> out = new ArrayList<>();
            int idx = line.indexOf(key);
            if (idx < 0) return out;
            int lb = line.indexOf('[', idx);
            if (lb < 0) return out;
            int rb = line.indexOf(']', lb);
            if (rb < 0) return out;
            String arr = line.substring(lb + 1, rb);
            int pos = 0;
            while (pos < arr.length()) {
                int ob = arr.indexOf('{', pos);
                if (ob < 0) break;
                int cb = arr.indexOf('}', ob);
                if (cb < 0) break;
                String item = arr.substring(ob + 1, cb);
                pos = cb + 1;
                String cn = extractBetween(item, "codecName:", ",}");
                String ctS = extractBetween(item, "mCodecType:", ",}");
                String cpS = extractBetween(item, "mCodecPriority:", ",}");
                String srS = extractBetween(item, "mSampleRate:", ",}");
                String btS = extractBetween(item, "mBitsPerSample:", ",}");
                if (cn.isEmpty() || ctS.isEmpty()) continue;
                SelectableCodec sc = new SelectableCodec();
                sc.name = cn;
                sc.type = parseHexOrInt(ctS);
                sc.prio = parseHexOrInt(cpS);
                sc.srMask = parseHexOrInt(srS);
                sc.bitsMask = parseHexOrInt(btS);
                boolean dup = false;
                for (SelectableCodec ex : out) {
                    if (ex.type == sc.type) { dup = true; break; }
                }
                if (!dup) out.add(sc);
            }
            Collections.sort(out, (a, b) -> Integer.compare(b.prio, a.prio));
            return out;
        }

        // ColorOS can emit capabilities as one brace-delimited record per line.
        // Stop at the first non-record, so a later history entry cannot leak in.
        static final class CapabilityBlock {
            private final StringBuilder items = new StringBuilder();
            private boolean reading, inactive;
            void accept(String text) {
                String line = text.trim();
                if (line.contains("A2dpStateMachine for ")) {
                    reading = false;
                    inactive = !line.contains("(Active)");
                    if (!inactive) items.setLength(0);
                } else if (!inactive && line.equals("mCodecsSelectableCapabilities:")) {
                    items.setLength(0);
                    reading = true;
                } else if (reading) {
                    int end = line.indexOf('}');
                    if (line.startsWith("{codecName:") && end > 0) {
                        items.append(line, 0, end + 1);
                    } else {
                        reading = false;
                    }
                }
            }
            List<SelectableCodec> result() {
                return parseCapsArray("caps:[" + items + "]", "caps:");
            }
        }

        static boolean isBondedHeader(String trimmed) {
            return trimmed != null && trimmed.startsWith("Bonded devices:");
        }

        static boolean parseBondedLine(String trimmed, Map<String, String[]> bondedBySuffix) {
            if (trimmed == null) return false;
            String s = trimmed.trim();
            if (s.length() < 17 || s.charAt(2) != ':' || s.charAt(5) != ':') return false;
            String mac = s.substring(0, 17).toUpperCase(Locale.US);
            int pos;
            int enc = s.indexOf("[ Encryption status", 17);
            if (enc > 0) {
                int le = s.indexOf("LE:", enc);
                int end = s.indexOf(']', le > enc ? le : enc);
                if (end > 0) {
                    pos = end + 1;
                    while (pos < s.length() && s.charAt(pos) == ']') pos++;
                } else {
                    pos = s.length();
                }
            } else {
                pos = s.indexOf('[', 17);
                if (pos < 0) pos = 17;
                while (pos < s.length()) {
                    while (pos < s.length() && s.charAt(pos) == ' ') pos++;
                    if (pos < s.length() && s.charAt(pos) == '[') {
                        int end = s.indexOf(']', pos);
                        if (end > pos) { pos = end + 1; continue; }
                    }
                    break;
                }
            }
            String nm = (pos < s.length()) ? s.substring(pos).trim() : "";
            String suf = mac.substring(mac.length() - 5);
            bondedBySuffix.put(suf, new String[]{ mac, nm });
            return true;
        }

        boolean poll(boolean isBt, boolean force) {
            return poll(isBt, force, false);
        }

        boolean poll(boolean isBt, boolean force, boolean slowPoll) {
            long now = System.currentTimeMillis();
            File rf = new File("/data/adb/spk-eq/bt_refresh.flag");
            if (rf.exists()) {
                try { rf.delete(); } catch (Throwable ignored) {}
                force = true;
                fastPollUntilMs = now + 2800L;
            }
            if (!isBt) {
                checkLhdcMod();
                if (!codec.isEmpty() || sampleRate != 0 || bits != 0 || bitrateKbps != 0 || !selectable.isEmpty()) {
                    codec = "";
                    codecType = -1;
                    sampleRate = 0;
                    sampleRateMask = 0;
                    bits = 0;
                    bitsMask = 0;
                    bitrateKbps = 0;
                    codecSpecific1 = 0L;
                    qualityMode = "";
                    localMaxSr = 0;
                    deviceAddr = "";
                    deviceName = "";
                    droppedTotal = -1L;
                    droppedDelta = 0;
                    queueLen = 0;
                    linkHealth = "good";
                    savedSummary = "";
                    selectable = new ArrayList<>();
                    lastPollMs = now;
                    return true;
                }
                return false;
            }
            long interval = (now < fastPollUntilMs) ? 450L : (slowPoll ? 15000L : 2000L);
            if (!force && now - lastPollMs < interval) return false;
            lastPollMs = now;
            checkLhdcMod();

            String pCodec = codec;
            int pType = codecType;
            int pSr = sampleRate;
            int pBits = bits;
            int pBr = bitrateKbps;
            long pS1 = codecSpecific1;
            String pQm = qualityMode;
            int pSelSz = selectable.size();

            String nCodec = "";
            int nType = -1;
            int nSr = 0;
            int nSrMask = 0;
            int nBits = 0;
            int nBitsMask = 0;
            int nBr = 0;
            long nS1 = 0L;
            String nQm = "";
            String nActiveSuffix = "";
            String nAddr = "";
            String nName = "";
            long nDropped = -1L;
            int nQueue = 0;
            boolean inBonded = false;
            Map<String, String[]> bondedBySuffix = new LinkedHashMap<>();
            boolean sectionValid = false;
            List<SelectableCodec> nSel = new ArrayList<>();
            CapabilityBlock block = new CapabilityBlock();
            List<SelectableCodec> nLoc = new ArrayList<>();
            Process proc = null;
            try {
                proc = new ProcessBuilder("dumpsys", "-t", "2", "bluetooth_manager").redirectErrorStream(true).start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String trimmed = line.trim();
                        block.accept(trimmed);
                        if (isBondedHeader(trimmed)) {
                            inBonded = true;
                            continue;
                        } else if (inBonded) {
                            if (trimmed.isEmpty()) {
                                inBonded = false;
                            } else if (parseBondedLine(trimmed, bondedBySuffix)) {
                                continue;
                            } else if (trimmed.startsWith("[")) {
                                continue; // ColorOS 17 indented [BR/EDR UUIDs] / [LE UUIDs] continuation lines
                            } else {
                                inBonded = false;
                            }
                        }
                        if (line.contains("A2dpStateMachine for ") && line.contains("(Active)")) {
                            String rawMac = extractBetween(line, "A2dpStateMachine for ", " ");
                            if (rawMac.length() >= 5) nActiveSuffix = rawMac.substring(rawMac.length() - 5).toUpperCase(Locale.US);
                        } else if (nActiveSuffix.isEmpty() && line.contains("mActiveDevice:")) {
                            String rawMac = extractBetween(line, "mActiveDevice:", " ");
                            if (rawMac.length() >= 5 && !rawMac.equalsIgnoreCase("null")) {
                                nActiveSuffix = rawMac.substring(rawMac.length() - 5).toUpperCase(Locale.US);
                            }
                        }
                        if (line.contains("mCodecConfig:") && line.contains("codecName:") && !line.contains("0x0(NONE)")) {
                            String cn = extractBetween(line, "codecName:", ",}");
                            String ctS = extractBetween(line, "mCodecType:", ",}");
                            String srParen = extractBetween(line, "mSampleRate:", ",}");
                            String btParen = extractBetween(line, "mBitsPerSample:", ",}");
                            String s1S = extractBetween(line, "mCodecSpecific1:", ",}");
                            int sr = 0;
                            int lp = srParen.indexOf('(');
                            if (lp >= 0) sr = parseFirstInt(srParen.substring(lp + 1));
                            int b = 0;
                            int bp = btParen.indexOf('(');
                            if (bp >= 0) b = parseFirstInt(btParen.substring(bp + 1));
                            if (!cn.isEmpty()) {
                                nCodec = cn;
                                if (!ctS.isEmpty()) nType = parseHexOrInt(ctS);
                                if (sr > 0) nSr = sr;
                                nSrMask = parseHexOrInt(srParen);
                                if (b > 0) nBits = b;
                                nBitsMask = parseHexOrInt(btParen);
                                if (!s1S.isEmpty()) {
                                    try { nS1 = Long.parseLong(s1S.trim()); } catch (Throwable ignored) {}
                                }
                            }
                            if (line.contains("mCodecsSelectableCapabilities:[")) {
                                List<SelectableCodec> scs = parseCapsArray(line, "mCodecsSelectableCapabilities:");
                                if (!scs.isEmpty()) nSel = scs;
                            }
                            if (line.contains("mCodecsLocalCapabilities:[")) {
                                List<SelectableCodec> lcs = parseCapsArray(line, "mCodecsLocalCapabilities:");
                                if (!lcs.isEmpty()) nLoc = lcs;
                            }
                        } else if (nCodec.isEmpty() && line.contains("Current Codec:")) {
                            String cn = line.substring(line.indexOf("Current Codec:") + 14).trim();
                            if (!cn.isEmpty() && !"NONE".equalsIgnoreCase(cn)) nCodec = cn;
                        } else if (line.startsWith("A2DP ") && line.contains(" State:")) {
                            sectionValid = false;
                        } else if (line.contains("Config: Rate=")) {
                            sectionValid = true;
                        } else if (sectionValid && line.contains("Packet counts (expected/dropped)")) {
                            int sl = line.lastIndexOf('/');
                            if (sl > 0) nDropped = parseFirstInt(line.substring(sl + 1));
                        } else if (sectionValid && line.contains("saved transmit queue length")) {
                            int col = line.indexOf(':');
                            if (col > 0) nQueue = parseFirstInt(line.substring(col + 1));
                        } else if (sectionValid && (line.contains("LHDC quality mode") || line.contains("LDAC quality mode"))) {
                            int col = line.indexOf(':');
                            if (col > 0) {
                                String qv = line.substring(col + 1).trim();
                                if (!qv.isEmpty() && !"{}".equals(qv)) nQm = qv;
                            }
                        } else if (sectionValid && line.contains("transmission bitrate (Kbps)")) {
                            int col = line.indexOf(':');
                            if (col > 0) {
                                String val = line.substring(col + 1).trim();
                                if (!val.startsWith("-")) {
                                    int k = parseFirstInt(val);
                                    if (k >= 10000) k = k / 1000; // LHDC V5 实际以 bps 输出 (400000 -> 400)
                                    if (k > 0) nBr = k;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (proc != null) {
                    try {
                        if (!proc.waitFor(1, TimeUnit.SECONDS)) proc.destroyForcibly();
                        else proc.destroy();
                    } catch (Throwable ignored) {
                        try { proc.destroyForcibly(); } catch (Throwable ignored2) {}
                    }
                }
            }
            if (!nActiveSuffix.isEmpty()) {
                String[] info = bondedBySuffix.get(nActiveSuffix);
                if (info != null) {
                    nAddr = info[0];
                    nName = info[1];
                } else {
                    nAddr = "XX:XX:XX:XX:" + nActiveSuffix;
                }
            }
            List<SelectableCodec> current = block.result();
            if (!current.isEmpty()) nSel = current;
            int nLocalMax = 0;
            for (SelectableCodec lc : nLoc) {
                if (lc.type == nType) {
                    nLocalMax = maxSrFromMask(lc.srMask);
                    break;
                }
            }
            int nDropDelta = 0;
            if (nDropped >= 0L && droppedTotal >= 0L && nDropped >= droppedTotal && nAddr.equals(deviceAddr)) {
                nDropDelta = (int) Math.min(9999L, nDropped - droppedTotal);
            }
            String nHealth = (nDropDelta >= 15 || nQueue >= 4) ? "poor"
                    : ((nDropDelta >= 4 || nQueue >= 2) ? "warn" : "good");
            String pHealth = linkHealth;
            String pAddr = deviceAddr;
            if (nQm.isEmpty() && nS1 > 0L) {
                String lbl = s1ShortLabel(nType, nS1);
                if (!lbl.isEmpty()) nQm = lbl;
            }
            codec = nCodec;
            codecType = nType;
            sampleRate = nSr;
            sampleRateMask = nSrMask;
            bits = nBits;
            bitsMask = nBitsMask;
            bitrateKbps = nBr;
            codecSpecific1 = nS1;
            qualityMode = nQm;
            localMaxSr = nLocalMax;
            deviceAddr = nAddr;
            deviceName = nName;
            droppedTotal = nDropped;
            droppedDelta = nDropDelta;
            queueLen = nQueue;
            linkHealth = nHealth;
            selectable = nSel;
            return !codec.equals(pCodec) || codecType != pType || sampleRate != pSr
                    || bits != pBits || bitrateKbps != pBr || codecSpecific1 != pS1
                    || !qualityMode.equals(pQm) || !linkHealth.equals(pHealth)
                    || !deviceAddr.equals(pAddr) || selectable.size() != pSelSz;
        }

        private static int highestBit(int mask, int[] order) {
            for (int b : order) {
                if ((mask & b) != 0) return b;
            }
            return 0;
        }

        // 以 system(1000) 身份直接通过 IBluetoothA2dp 切换当前耳机编码协议/采样率/位深（兼容 Android 14–17）
        static boolean setPreferenceAsSystem(String[] args) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object bm = Class.forName("android.bluetooth.IBluetoothManager$Stub")
                        .getMethod("asInterface", android.os.IBinder.class)
                        .invoke(null, sm.getMethod("getService", String.class).invoke(null, "bluetooth_manager"));
                if (bm == null) { System.out.println("ERR_BTCODEC no_bluetooth_manager"); return false; }

                android.os.IBinder a2dpBinder = null;
                Object legacyConn = null;
                Class<?> legacyConnIf = null;
                Object mgrCb = null;
                Class<?> mgrCbIf = null;

                // 路径 A：Android 16/17 (IBluetoothManager.registerAdapter -> IBluetooth.getProfileOneway)
                try {
                    Class<?> profCbIf = Class.forName("android.bluetooth.IBluetoothProfileCallback");
                    mgrCbIf = Class.forName("android.bluetooth.IBluetoothManagerCallback");
                    final java.util.concurrent.CountDownLatch btLatch = new java.util.concurrent.CountDownLatch(1);
                    final android.os.IBinder[] btRef = new android.os.IBinder[1];
                    android.os.Binder mgrRaw = new android.os.Binder() {
                        @Override
                        protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
                            if (code == 1) { // onBluetoothServiceUp(IBinder)
                                data.enforceInterface("android.bluetooth.IBluetoothManagerCallback");
                                btRef[0] = data.readStrongBinder();
                                btLatch.countDown();
                                return true;
                            }
                            if (code >= 2 && code <= 4) {
                                data.enforceInterface("android.bluetooth.IBluetoothManagerCallback");
                                return true;
                            }
                            return super.onTransact(code, data, reply, flags);
                        }
                    };
                    mgrCb = Class.forName("android.bluetooth.IBluetoothManagerCallback$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, mgrRaw);
                    android.os.IBinder btBinder = (android.os.IBinder) bm.getClass()
                            .getMethod("registerAdapter", mgrCbIf).invoke(bm, mgrCb);
                    if (btBinder == null) {
                        btLatch.await(2, java.util.concurrent.TimeUnit.SECONDS);
                        btBinder = btRef[0];
                    }
                    if (btBinder != null) {
                        Object ibt = Class.forName("android.bluetooth.IBluetooth$Stub")
                                .getMethod("asInterface", android.os.IBinder.class).invoke(null, btBinder);
                        final java.util.concurrent.CountDownLatch profLatch = new java.util.concurrent.CountDownLatch(1);
                        final android.os.IBinder[] ab = new android.os.IBinder[1];
                        android.os.Binder profRaw = new android.os.Binder() {
                            @Override
                            protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
                                if (code == 1) { // getProfileReply(IBinder)
                                    data.enforceInterface("android.bluetooth.IBluetoothProfileCallback");
                                    ab[0] = data.readStrongBinder();
                                    profLatch.countDown();
                                    return true;
                                }
                                return super.onTransact(code, data, reply, flags);
                            }
                        };
                        Object profCb = Class.forName("android.bluetooth.IBluetoothProfileCallback$Stub")
                                .getMethod("asInterface", android.os.IBinder.class).invoke(null, profRaw);
                        ibt.getClass().getMethod("getProfileOneway", int.class, profCbIf)
                                .invoke(ibt, 2 /* A2DP */, profCb);
                        if (profLatch.await(3, java.util.concurrent.TimeUnit.SECONDS)) {
                            a2dpBinder = ab[0];
                        }
                    }
                } catch (ClassNotFoundException ignored) {
                    // 回退至路径 B（Android 14/15）
                }

                // 路径 B：Android 14/15 (IBluetoothProfileServiceConnection)
                if (a2dpBinder == null && mgrCb == null) {
                    final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                    final android.os.IBinder[] ab = new android.os.IBinder[1];
                    android.os.Binder raw = new android.os.Binder() {
                        @Override
                        protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
                            if (code == 1) {
                                data.enforceInterface("android.bluetooth.IBluetoothProfileServiceConnection");
                                if (data.readInt() != 0) android.content.ComponentName.CREATOR.createFromParcel(data);
                                ab[0] = data.readStrongBinder();
                                latch.countDown();
                                return true;
                            }
                            return super.onTransact(code, data, reply, flags);
                        }
                    };
                    legacyConnIf = Class.forName("android.bluetooth.IBluetoothProfileServiceConnection");
                    legacyConn = Class.forName("android.bluetooth.IBluetoothProfileServiceConnection$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, raw);
                    Boolean bound = (Boolean) bm.getClass()
                            .getMethod("bindBluetoothProfileService", int.class, String.class, legacyConnIf)
                            .invoke(bm, 2, "android.bluetooth.IBluetoothA2dp", legacyConn);
                    if (Boolean.TRUE.equals(bound) && latch.await(3, java.util.concurrent.TimeUnit.SECONDS)) {
                        a2dpBinder = ab[0];
                    }
                }

                if (a2dpBinder == null) {
                    System.out.println("ERR_BTCODEC bind_a2dp_timeout");
                    return false;
                }
                try {
                    Object a2dp = Class.forName("android.bluetooth.IBluetoothA2dp$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, a2dpBinder);
                    int uid = android.os.Process.myUid();
                    android.content.AttributionSource attr = new android.content.AttributionSource.Builder(uid)
                            .setPackageName("android").build();

                    android.bluetooth.BluetoothDevice dev = null;
                    Object st = null;
                    // 优先直接同步返回值（Android 16/17），不可用时回退 SynchronousResultReceiver（Android 14/15）
                    try {
                        Method mGetAct = a2dp.getClass().getMethod("getActiveDevice", android.content.AttributionSource.class);
                        dev = (android.bluetooth.BluetoothDevice) mGetAct.invoke(a2dp, attr);
                        if (dev != null) {
                            Method mGetSt = a2dp.getClass().getMethod("getCodecStatus",
                                    android.bluetooth.BluetoothDevice.class, android.content.AttributionSource.class);
                            st = mGetSt.invoke(a2dp, dev, attr);
                        }
                    } catch (NoSuchMethodException nsme) {
                        Class<?> srr = Class.forName("com.android.bluetooth.x.com.android.modules.utils.SynchronousResultReceiver");
                        Object r1 = srr.getMethod("get").invoke(null);
                        a2dp.getClass().getMethod("getActiveDevice", android.content.AttributionSource.class, srr)
                                .invoke(a2dp, attr, r1);
                        Object v1 = srr.getMethod("awaitResultNoInterrupt", java.time.Duration.class)
                                .invoke(r1, java.time.Duration.ofSeconds(3));
                        dev = (android.bluetooth.BluetoothDevice)
                                v1.getClass().getMethod("getValue", Object.class).invoke(v1, (Object) null);
                        if (dev != null) {
                            Object r2 = srr.getMethod("get").invoke(null);
                            a2dp.getClass().getMethod("getCodecStatus", android.bluetooth.BluetoothDevice.class,
                                    android.content.AttributionSource.class, srr).invoke(a2dp, dev, attr, r2);
                            Object v2 = srr.getMethod("awaitResultNoInterrupt", java.time.Duration.class)
                                    .invoke(r2, java.time.Duration.ofSeconds(3));
                            st = v2.getClass().getMethod("getValue", Object.class).invoke(v2, (Object) null);
                        }
                    }
                    if (dev == null) { System.out.println("ERR_BTCODEC no_active_device"); return false; }
                    if (st == null) { System.out.println("ERR_BTCODEC no_codec_status"); return false; }

                    Object cur = st.getClass().getMethod("getCodecConfig").invoke(st);
                    int curType = ((Integer) cur.getClass().getMethod("getCodecType").invoke(cur)).intValue();
                    int curSr = ((Integer) cur.getClass().getMethod("getSampleRate").invoke(cur)).intValue();
                    int curBits = ((Integer) cur.getClass().getMethod("getBitsPerSample").invoke(cur)).intValue();
                    int curCh = ((Integer) cur.getClass().getMethod("getChannelMode").invoke(cur)).intValue();
                    long s1 = ((Long) cur.getClass().getMethod("getCodecSpecific1").invoke(cur)).longValue();
                    long s2 = ((Long) cur.getClass().getMethod("getCodecSpecific2").invoke(cur)).longValue();
                    long s3 = ((Long) cur.getClass().getMethod("getCodecSpecific3").invoke(cur)).longValue();
                    long s4 = ((Long) cur.getClass().getMethod("getCodecSpecific4").invoke(cur)).longValue();

                    int targetType = curType;
                    int targetSr = curSr;
                    int targetBits = curBits;
                    long reqS1 = -1L;
                    int[] srOrder = { 0x20, 0x10, 0x08, 0x04, 0x02, 0x01 };
                    int[] btOrder = { 0x04, 0x02, 0x01 };

                    if (args.length >= 2 && "best".equalsIgnoreCase(args[1])) {
                        @SuppressWarnings("unchecked")
                        List<Object> caps = (List<Object>) st.getClass().getMethod("getCodecsSelectableCapabilities").invoke(st);
                        Object bestCap = null;
                        int bestPrio = Integer.MIN_VALUE;
                        if (caps != null) {
                            for (Object c : caps) {
                                int pr = ((Integer) c.getClass().getMethod("getCodecPriority").invoke(c)).intValue();
                                if (pr > bestPrio) { bestPrio = pr; bestCap = c; }
                            }
                        }
                        if (bestCap != null) {
                            targetType = ((Integer) bestCap.getClass().getMethod("getCodecType").invoke(bestCap)).intValue();
                            int srM = ((Integer) bestCap.getClass().getMethod("getSampleRate").invoke(bestCap)).intValue();
                            int btM = ((Integer) bestCap.getClass().getMethod("getBitsPerSample").invoke(bestCap)).intValue();
                            int hSr = highestBit(srM, srOrder);
                            int hBt = highestBit(btM, btOrder);
                            if (hSr > 0) targetSr = hSr;
                            if (hBt > 0) targetBits = hBt;
                        }
                        if (isLhdcV5Type(targetType)) reqS1 = 32777L; // Oplus LHDC V5 拒绝直锁 7/8，ABR(32777) 最高可自动爬升至 1000k
                        else if (isLhdcLegacyType(targetType)) reqS1 = 32771L; // LHDC V3/旧版 900kbps 音质优先
                        else if (targetType == 4) reqS1 = 1000L; // LDAC 990kbps 音质优先
                    } else {
                        int reqType = (args.length >= 2) ? Integer.parseInt(args[1]) : -1;
                        int reqSr = (args.length >= 3) ? Integer.parseInt(args[2]) : 0;
                        int reqBits = (args.length >= 4) ? Integer.parseInt(args[3]) : 0;
                        if (args.length >= 5) reqS1 = Long.parseLong(args[4]);
                        if (reqType >= 0) targetType = reqType;
                        if (reqType >= 0 && reqType != curType && reqSr == 0 && reqBits == 0) {
                            // 切换协议时自动选该协议的最高可用采样率与位深
                            @SuppressWarnings("unchecked")
                            List<Object> caps = (List<Object>) st.getClass().getMethod("getCodecsSelectableCapabilities").invoke(st);
                            if (caps != null) {
                                for (Object c : caps) {
                                    int ct = ((Integer) c.getClass().getMethod("getCodecType").invoke(c)).intValue();
                                    if (ct == targetType) {
                                        int srM = ((Integer) c.getClass().getMethod("getSampleRate").invoke(c)).intValue();
                                        int btM = ((Integer) c.getClass().getMethod("getBitsPerSample").invoke(c)).intValue();
                                        targetSr = highestBit(srM, srOrder);
                                        targetBits = highestBit(btM, btOrder);
                                        break;
                                    }
                                }
                            }
                        } else {
                            if (reqSr > 0) targetSr = reqSr;
                            if (reqBits > 0) targetBits = reqBits;
                        }
                    }

                    boolean sameCodec = (targetType == curType);
                    int ch = sameCodec ? curCh : 2; // STEREO
                    long ns1 = (reqS1 >= 0L) ? reqS1 : (sameCodec ? s1 : 0L);
                    // 注意：不得将 getCodecConfig() 返回的只读能力位(如 LHDC V5 的 s3=0x5C000000) 回传给 setCodecConfigPreference，否则 Oplus soc_bta_av 会判定无效并忽略切换
                    long ns2 = 0L;
                    long ns3 = 0L;
                    long ns4 = 0L;

                    Class<?> ccCls = Class.forName("android.bluetooth.BluetoothCodecConfig");
                    Constructor<?> ccCtor = ccCls.getConstructor(
                            int.class, int.class, int.class, int.class, int.class,
                            long.class, long.class, long.class, long.class);
                    Object newCfg = ccCtor.newInstance(
                            targetType, 1000000 /* CODEC_PRIORITY_HIGHEST */,
                            targetSr, targetBits, ch, ns1, ns2, ns3, ns4);
                    a2dp.getClass().getMethod("setCodecConfigPreference",
                            android.bluetooth.BluetoothDevice.class, ccCls, android.content.AttributionSource.class)
                            .invoke(a2dp, dev, newCfg, attr);
                    System.out.println("OK_BTCODEC type=" + targetType + " srMask=" + targetSr + " bitsMask=" + targetBits + " s1=" + ns1);
                    return true;
                } finally {
                    if (legacyConn != null && legacyConnIf != null) {
                        try {
                            bm.getClass().getMethod("unbindBluetoothProfileService", int.class, legacyConnIf)
                                    .invoke(bm, 2, legacyConn);
                        } catch (Throwable ignored) {}
                    }
                    if (mgrCb != null && mgrCbIf != null) {
                        try {
                            bm.getClass().getMethod("unregisterAdapter", mgrCbIf).invoke(bm, mgrCb);
                        } catch (Throwable ignored) {}
                    }
                }
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                System.out.println("ERR_BTCODEC " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }
    }


    static void writeStatusJson(EngineConfig cfg, EngineConfig effCfg, AppRule activeRule,
                                ComputedDsp dsp, PaController pa,
                                DolbyController dolby, BtCodecProbe btCodec,
                                boolean active, String reason, String bypassReason, int audioMode,
                                String activeEngine, boolean nativeAvailable, boolean nativeFused,
                                int routeType, int vol, int maxVol, int rotation) {
        try {
            StringBuilder sb = new StringBuilder(2600);
            sb.append("{\n");
            sb.append("  \"version\": \"").append(VERSION).append("\",\n");
            sb.append("  \"pid\": ").append(android.os.Process.myPid()).append(",\n");
            sb.append("  \"active\": ").append(active).append(",\n");
            sb.append("  \"reason\": \"").append(jsonEscape(reason)).append("\",\n");
            sb.append("  \"bypassReason\": \"").append(jsonEscape(bypassReason)).append("\",\n");
            sb.append("  \"audioMode\": ").append(audioMode).append(",\n");
            sb.append("  \"musicRecommend\": ").append(cfg.musicRecommend).append(",\n");
            sb.append("  \"musicKeepDolby\": ").append("keep".equals(cfg.effectiveMusicHpMode())).append(",\n");
            sb.append("  \"musicHpMode\": \"").append(jsonEscape(cfg.effectiveMusicHpMode())).append("\",\n");
            sb.append("  \"musicDolbyManaged\": ").append(cfg.musicDolbyManaged()).append(",\n");
            sb.append("  \"musicBypassDap\": ").append(cfg.bypassMusicDap(speakerRoute(routeType))).append(",\n");
            sb.append("  \"notifyStatus\": ").append(cfg.notifyStatus).append(",\n");
            sb.append("  \"dolbySplitHp\": ").append(cfg.dolbySplitHp).append(",\n");
            sb.append("  \"dolbyPerBt\": ").append(cfg.dolbyPerBt).append(",\n");
            String hpg = dolby.hpGroup;
            if (hpg == null) hpg = "";
            sb.append("  \"dolbyHpGroup\": \"").append(hpg.startsWith("bt") ? "btDevice" : hpg).append("\",\n");
            sb.append("  \"dolbySceneAuto\": ").append(cfg.dolbySceneAuto).append(",\n");
            sb.append("  \"speakerDapGuard\": ").append(cfg.speakerDapGuard).append(",\n");
            sb.append("  \"speakerBassPaused\": ").append(speakerRoute(routeType) && cfg.vbass>0 && effCfg.vbass==0).append(",\n");
            sb.append("  \"speakerWidthPaused\": ").append(speakerRoute(routeType) && cfg.width>0 && effCfg.width==0).append(",\n");
            sb.append("  \"btAutoRestore\": ").append(cfg.btAutoRestore).append(",\n");
            sb.append("  \"btSmartAbr\": ").append(cfg.btSmartAbr).append(",\n");
            sb.append("  \"hpEqOn\": ").append(cfg.hpEqOn).append(",\n");
            sb.append("  \"hpPreset\": \"").append(jsonEscape(cfg.hpPreset)).append("\",\n");
            sb.append("  \"engineMode\": \"").append(jsonEscape(cfg.engineMode)).append("\",\n");
            sb.append("  \"activeEngine\": \"").append(jsonEscape(activeEngine)).append("\",\n");
            sb.append("  \"nativeFlow\": \"").append("native_iir".equals(activeEngine) ? NativeBackend.flowStatus : "idle").append("\",\n");
            sb.append("  \"nativeAvailable\": ").append(nativeAvailable).append(",\n");
            sb.append("  \"nativeFused\": ").append(nativeFused).append(",\n");
            sb.append(String.format(Locale.US, "  \"latencyMs\": %.1f,\n",
                    processingMs(activeEngine, dsp, effCfg.frameMs)));
            sb.append("  \"routeType\": ").append(routeType).append(",\n");
            sb.append("  \"routeName\": \"").append(jsonEscape(routeName(routeType))).append("\",\n");
            sb.append("  \"externalRoute\": ").append(dsp != null && dsp.externalRoute).append(",\n");
            sb.append("  \"masterOff\": ").append(cfg.forceOff).append(",\n");
            sb.append("  \"allDevices\": ").append(cfg.allDevices).append(",\n");
            sb.append("  \"preset\": \"").append(jsonEscape(cfg.preset)).append("\",\n");
            sb.append("  \"appAuto\": ").append(cfg.appAuto).append(",\n");
            String effPreset = (activeRule != null && "bypass".equals(activeRule.target))
                    ? "bypass" : effCfg.preset;
            sb.append("  \"effectivePreset\": \"").append(jsonEscape(effPreset)).append("\",\n");
            sb.append("  \"activeAppPkg\": \"").append(jsonEscape(activeRule != null ? activeRule.pkg : "")).append("\",\n");
            sb.append("  \"activeAppLabel\": \"").append(jsonEscape(activeRule != null ? activeRule.label : "")).append("\",\n");
            sb.append("  \"activeAppTarget\": \"").append(jsonEscape(activeRule != null ? activeRule.target : "")).append("\",\n");
            sb.append("  \"activeAppFrameMs\": ").append(activeRule != null ? activeRule.frameMs : 0).append(",\n");
            sb.append("  \"activeAppVolPct\": ").append(activeRule != null ? activeRule.volPct : -1).append(",\n");
            sb.append("  \"activeAppMbcMode\": \"").append(jsonEscape(activeRule != null ? activeRule.mbcMode : "")).append("\",\n");
            sb.append("  \"activeAppBtMode\": \"").append(jsonEscape(activeRule != null ? activeRule.btMode : "")).append("\",\n");
            sb.append("  \"drive\": ").append(cfg.drive).append(",\n");
            sb.append("  \"vbass\": ").append(cfg.vbass).append(",\n");
            sb.append("  \"width\": ").append(cfg.width).append(",\n");
            sb.append("  \"mbc\": ").append(cfg.mbcEnabled).append(",\n");
            sb.append("  \"mbcMode\": \"").append(jsonEscape(cfg.mbcMode)).append("\",\n");
            sb.append("  \"effectiveMbcMode\": \"").append(jsonEscape(effCfg.mbcMode)).append("\",\n");
            sb.append("  \"deesser\": ").append(cfg.deEsser).append(",\n");
            sb.append("  \"effectiveDeesser\": ").append(dsp != null && dsp.deEsserEnabled).append(",\n");
            sb.append("  \"volAdapt\": ").append(cfg.volAdapt).append(",\n");
            sb.append("  \"asym\": ").append(cfg.asym).append(",\n");
            sb.append(String.format(Locale.US, "  \"balPort\": %.1f,\n", cfg.balPort));
            sb.append(String.format(Locale.US, "  \"balLand\": %.1f,\n", cfg.balLand));
            sb.append(String.format(Locale.US, "  \"effectiveBalLand\": %.1f,\n", effCfg.landscapeBalance(rotation, dsp != null && dsp.externalRoute)));
            sb.append("  \"isLandscape\": ").append(dsp != null && dsp.isLandscape).append(",\n");
            sb.append("  \"hpfHz\": ").append(Math.round(cfg.hpfHz)).append(",\n");
            sb.append("  \"frameMs\": ").append(cfg.frameMs).append(",\n");
            sb.append("  \"effectiveFrameMs\": ").append(effCfg.frameMs).append(",\n");
            sb.append("  \"paDrive\": ").append(cfg.paDrive).append(",\n");
            sb.append("  \"smoothCustom\": ").append(cfg.smoothCustom).append(",\n");
            sb.append(String.format(Locale.US, "  \"bassTrim\": %.1f,\n", cfg.bassTrim));
            sb.append(String.format(Locale.US, "  \"midTrim\": %.1f,\n", cfg.midTrim));
            sb.append(String.format(Locale.US, "  \"trebleTrim\": %.1f,\n", cfg.trebleTrim));
            sb.append("  \"volume\": ").append(vol).append(",\n");
            sb.append("  \"maxVolume\": ").append(maxVol).append(",\n");
            sb.append("  \"rotation\": ").append(rotation * 90).append(",\n");
            sb.append("  \"swapped\": ").append(dsp != null && dsp.swapped).append(",\n");
            if (dsp != null) {
                sb.append("  \"bandCount\": ").append(dsp.bandCount).append(",\n");
                sb.append(String.format(Locale.US, "  \"binWidthHz\": %.3f,\n", dsp.binWidthHz));
                sb.append(String.format(Locale.US, "  \"effectiveInputGain\": %.2f,\n", dsp.inputGainDb));
                sb.append(String.format(Locale.US, "  \"effectiveHpfHz\": %.1f,\n", dsp.effectiveHpfHz));
                sb.append("  \"limEnabled\": ").append(dsp.limEnabled).append(",\n");
                sb.append(String.format(Locale.US, "  \"effectiveLimThr\": %.2f,\n", dsp.limThresholdDb));
                sb.append(String.format(Locale.US, "  \"hpPreampDb\": %.2f,\n", dsp.hpPreampDb));
            }
            sb.append("  \"pa\": {\n");
            sb.append("    \"available\": ").append(pa.hwAvailable).append(",\n");
            sb.append("    \"status\": \"").append(jsonEscape(pa.paStatus)).append("\",\n");
            sb.append("    \"appliedTier\": ").append(pa.appliedTier).append(",\n");
            sb.append(String.format(Locale.US, "    \"boostDb\": %.2f,\n", PaController.BOOST_DB[pa.appliedTier]));
            sb.append("    \"topAtt\": ").append(pa.topAtt).append(",\n");
            sb.append("    \"botAtt\": ").append(pa.botAtt).append(",\n");
            sb.append(String.format(Locale.US, "    \"topReg\": \"0x%04x\",\n", Math.max(0, pa.topReg)));
            sb.append(String.format(Locale.US, "    \"botReg\": \"0x%04x\",\n", Math.max(0, pa.botReg)));
            sb.append("    \"errL\": ").append(pa.errL).append(",\n");
            sb.append("    \"errR\": ").append(pa.errR).append(",\n");
            sb.append("    \"vbatlowL\": ").append(pa.vbatL).append(",\n");
            sb.append("    \"vbatlowR\": ").append(pa.vbatR).append(",\n");
            sb.append("    \"battMv\": ").append(pa.battMv).append(",\n");
            sb.append("    \"watchdogTripped\": ").append(pa.watchdogTripped).append("\n");
            sb.append("  },\n");

            // 绘制用的采样曲线（固定返回物理上扬 1012 与物理下扬 1115E 的净频响）
            boolean topIsCh0 = (dsp == null || !dsp.swapped);
            String synergyConflict = dolby.evaluateSynergy(effCfg, !speakerRoute(routeType));
            int[] gg = dolby.geqGains;
            DolbyScene pvs = dolby.preVoiceScene;
            sb.append("  \"dolby\": {\n");
            sb.append("    \"available\": ").append(dolby.available).append(",\n");
            sb.append("    \"version\": \"").append(jsonEscape(dolby.version)).append("\",\n");
            sb.append("    \"activeScene\": \"").append(jsonEscape(dolby.activeScene)).append("\",\n");
            sb.append("    \"rawDap\": ").append(dolby.rawDapParamSupported).append(",\n");
            sb.append("    \"completeRead\": ").append(dolby.completeRead).append(",\n");
            sb.append("    \"sourceDistance\": ").append(dolby.stereoWidening).append(",\n");
            sb.append("    \"dsOn\": ").append(dolby.dsOn).append(",\n");
            sb.append("    \"dapEngineEnabled\": ").append(dolby.dapEngineEnabled).append(",\n");
            sb.append("    \"dapParamEnabled\": ").append(dolby.dapParamEnabled).append(",\n");
            sb.append("    \"profile\": ").append(dolby.profile).append(",\n");
            sb.append("    \"appProfile\": ").append(dolby.appProfile).append(",\n");
            sb.append("    \"profileName\": \"").append(jsonEscape(dolby.profileName)).append("\",\n");
            sb.append("    \"ieqPreset\": ").append(dolby.ieqPreset).append(",\n");
            sb.append("    \"ieqAmount\": ").append(dolby.ieqAmount).append(",\n");
            sb.append("    \"deEnabled\": ").append(dolby.deEnabled).append(",\n");
            sb.append("    \"deAmount\": ").append(dolby.deAmount).append(",\n");
            sb.append("    \"deDuck\": ").append(dolby.deDuck).append(",\n");
            sb.append("    \"vlEnabled\": ").append(dolby.vlEnabled).append(",\n");
            sb.append("    \"vlAmount\": ").append(dolby.vlAmount).append(",\n");
            sb.append("    \"vlInTarget\": ").append(dolby.vlInTarget).append(",\n");
            sb.append("    \"vlOutTarget\": ").append(dolby.vlOutTarget).append(",\n");
            sb.append("    \"svEnabled\": ").append(dolby.svEnabled).append(",\n");
            sb.append("    \"hvEnabled\": ").append(dolby.hvEnabled).append(",\n");
            sb.append("    \"beEnabled\": ").append(dolby.beEnabled).append(",\n");
            sb.append("    \"vbEnabled\": ").append(dolby.vbEnabled).append(",\n");
            sb.append("    \"stereoWidening\": ").append(dolby.stereoWidening).append(",\n");
            sb.append("    \"geqEnabled\": ").append(dolby.geqEnabled).append(",\n");
            sb.append("    \"geqGains\": [");
            for (int gi = 0; gi < 20; gi++) {
                if (gi > 0) sb.append(',');
                sb.append(gg != null && gi < gg.length ? gg[gi] : 0);
            }
            sb.append("],\n");
            sb.append("    \"rrAvailable\": ").append(dolby.mSetRrEn != null).append(",\n");
            sb.append("    \"rrEnabled\": ").append(dolby.rrEnabled).append(",\n");
            sb.append("    \"rrAmount\": ").append(dolby.rrAmount).append(",\n");
            sb.append("    \"voiceMode\": ").append(pvs != null && !pvs.podcastRestore).append(",\n");
            sb.append("    \"podcastMode\": ").append(pvs != null && pvs.podcastRestore).append(",\n");
            sb.append("    \"nightMode\": ").append(dolby.nightMode).append(",\n");
            sb.append("    \"gameDapAvailable\": ").append(dolby.gameDapAvailable).append(",\n");
            sb.append("    \"gameDapEnabled\": ").append(dolby.gameDapEnabled).append(",\n");
            sb.append("    \"vqeEnabled\": ").append(dolby.vqeEnabled()).append(",\n");
            sb.append("    \"vqeAvailable\": ").append(dolby.vqeAvailable).append(",\n");
            sb.append("    \"spatAvailable\": ").append(dolby.spatAvailable).append(",\n");
            sb.append("    \"atmosRenderer\": ").append(dolby.atmosRenderer).append(",\n");
            sb.append("    \"spatEnabled\": ").append(dolby.spatEnabled).append(",\n");
            sb.append("    \"gamePriority\": ").append(dolby.gamePriority.active).append(",\n");
            sb.append("    \"headTrackingActive\": ").append(dolby.headTrackingActive).append(",\n");
            sb.append("    \"headTrackerAvailable\": ").append(dolby.headTrackerAvailable).append(",\n");
            sb.append("    \"trackerSetting\": ").append(dolby.trackerSetting).append(",\n");
            boolean isBt = (routeType == 8 || routeType == 26 || routeType == 27 || routeType == 30);
            sb.append("    \"stereoDapVerified\": ").append(dolby.stereoVerified).append(",\n");
            sb.append("    \"btSpatializerConflict\": ").append(isBt && dolby.available && dolby.dsOn && dolby.spatEnabled && !dolby.stereoVerified).append(",\n");
            sb.append("    \"synergyConflict\": \"").append(jsonEscape(synergyConflict)).append("\"\n");
            sb.append("  },\n");

            sb.append("  \"btCodec\": {\n");
            sb.append("    \"codec\": \"").append(jsonEscape(btCodec != null ? btCodec.codec : "")).append("\",\n");
            sb.append("    \"codecType\": ").append(btCodec != null ? btCodec.codecType : -1).append(",\n");
            sb.append("    \"sampleRate\": ").append(btCodec != null ? btCodec.sampleRate : 0).append(",\n");
            sb.append("    \"sampleRateMask\": ").append(btCodec != null ? btCodec.sampleRateMask : 0).append(",\n");
            sb.append("    \"bits\": ").append(btCodec != null ? btCodec.bits : 0).append(",\n");
            sb.append("    \"bitsMask\": ").append(btCodec != null ? btCodec.bitsMask : 0).append(",\n");
            sb.append("    \"bitrateKbps\": ").append(btCodec != null ? btCodec.bitrateKbps : 0).append(",\n");
            sb.append("    \"codecSpecific1\": ").append(btCodec != null ? btCodec.codecSpecific1 : 0L).append(",\n");
            sb.append("    \"qualityMode\": \"").append(jsonEscape(btCodec != null ? btCodec.qualityMode : "")).append("\",\n");
            sb.append("    \"localMaxSr\": ").append(btCodec != null ? btCodec.localMaxSr : 0).append(",\n");
            sb.append("    \"lhdcModActive\": ").append(btCodec != null && btCodec.lhdcModActive).append(",\n");
            sb.append("    \"deviceAddr\": \"").append(jsonEscape(btCodec != null ? btCodec.deviceAddr : "")).append("\",\n");
            sb.append("    \"deviceName\": \"").append(jsonEscape(btCodec != null ? btCodec.deviceName : "")).append("\",\n");
            sb.append("    \"droppedDelta\": ").append(btCodec != null ? btCodec.droppedDelta : 0).append(",\n");
            sb.append("    \"queueLen\": ").append(btCodec != null ? btCodec.queueLen : 0).append(",\n");
            sb.append("    \"linkHealth\": \"").append(jsonEscape(btCodec != null ? btCodec.linkHealth : "good")).append("\",\n");
            sb.append("    \"savedSummary\": \"").append(jsonEscape(btCodec != null ? btCodec.savedSummary : "")).append("\",\n");
            sb.append("    \"autoNote\": \"").append(jsonEscape(btCodec != null ? btCodec.autoNote : "")).append("\",\n");
            sb.append("    \"selectable\": [");
            if (btCodec != null && btCodec.selectable != null) {
                for (int i = 0; i < btCodec.selectable.size(); i++) {
                    BtCodecProbe.SelectableCodec sc = btCodec.selectable.get(i);
                    if (i > 0) sb.append(',');
                    sb.append("{\"type\":").append(sc.type)
                      .append(",\"name\":\"").append(jsonEscape(sc.name)).append("\"")
                      .append(",\"srMask\":").append(sc.srMask)
                      .append(",\"bitsMask\":").append(sc.bitsMask).append("}");
                }
            }
            sb.append("]\n");
            sb.append("  },\n");


            sb.append("  \"plotFreqs\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(Math.round(PLOT_FREQS[i]));
            }
            sb.append("],\n  \"curveTop\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "%.2f", sampleNetDb(dsp, topIsCh0, PLOT_FREQS[i])));
            }
            sb.append("],\n  \"curveBot\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "%.2f", sampleNetDb(dsp, !topIsCh0, PLOT_FREQS[i])));
            }
            sb.append("],\n");
            sb.append("  \"updatedAt\": ").append(System.currentTimeMillis()).append("\n");
            sb.append("}\n");

            File tmp = new File(STATUS_JSON + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                fos.getFD().sync();
            }
            tmp.setReadable(true, false);
            tmp.renameTo(new File(STATUS_JSON));
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // 主事件循环
    // -------------------------------------------------------------------------
    public static void main(String[] args) {
        // 独立工具模式：以 system(1000) 身份推送或撤销常驻状态通知
        if (args != null && args.length >= 3 && "--post-notif".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            String webuiTarget = args.length >= 4 ? args[3] : "";
            String bigText = args.length >= 5 ? args[4] : "";
            boolean ok = StatusNotifier.postNativeAsSystem(args[1], args[2], bigText, webuiTarget);
            System.out.println(ok ? "OK_NOTIF" : "ERR_NOTIF");
            if (!ok) System.exit(1);
            return;
        }
        if (args != null && args.length >= 2 && "--set-bt-codec".equals(args[0])) {
            logToFile = false; quietStdout = true;
            if (!BtCodecProbe.setPreferenceAsSystem(args)) System.exit(1);
            return;
        }
        if (args != null && args.length >= 1 && "--cancel-notif".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            StatusNotifier.cancelNativeAsSystem();
            System.out.println("OK_CANCEL");
            return;
        }
        // 独立工具模式：导出已安装可启动应用列表（不抢占 service.lock，不写 service.log）
        if (args != null && args.length > 0 && "--dump-apps".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            String outPath = (args.length >= 2 && args[1] != null && !args[1].isEmpty())
                    ? args[1] : APPS_CACHE_JSON;
            DeviceProbe p = new DeviceProbe();
            int count = dumpLaunchableAppsJson(p, outPath);
            if (count >= 0) {
                System.out.println("OK " + count);
            } else {
                System.out.println("ERR dump_apps");
                System.exit(1);
            }
            return;
        }

        if (!acquireLock()) {
            System.out.println("已存在运行中的实例，退出");
            return;
        }
        log("=== DynEqService " + VERSION + " 启动 (双引擎: 原生1.5ms时域IIR / 兼容FFT · 实测声学精校 · 虚拟低音 · 立体声拓宽 · 应用规则) pid="
                + android.os.Process.myPid() + " ===");

        final DeviceProbe probe = new DeviceProbe();
        probe.init();
        PaController pa = new PaController();
        final NativeBackend nativeFx = new NativeBackend();
        final StatusNotifier notifier = new StatusNotifier();
        final DolbyController dolby = new DolbyController();
        dolby.ensureInit();
        final BtCodecProbe btCodec = new BtCodecProbe();
        // The boot result, not a pending mode selected for the next reboot.
        final boolean liveGameDap = ("\n" + readText("/data/adb/modules/spk_eq_master/.runtime/post-fs-data.log") + "\n")
                .contains("\nATMOS_GAME 3 ok\n");
        log("原生引擎探测: registered=" + nativeFx.isRegistered(true)
                + ", fused=" + new File(NATIVE_DISABLED_FLAG).exists());

        // 低优先级异步预热已安装应用列表缓存（仅当缺失或超过 24 小时）
        File cacheFile = new File(APPS_CACHE_JSON);
        if (!cacheFile.exists() || cacheFile.length() < 4
                || (System.currentTimeMillis() - cacheFile.lastModified() > APPS_CACHE_TTL_MS)) {
            Thread warmer = new Thread(() -> {
                try { Thread.sleep(5000L); } catch (Throwable ignored) {}
                int n = dumpLaunchableAppsJson(probe, APPS_CACHE_JSON);
                if (n >= 0) log("应用列表缓存已就绪 (" + n + " 个应用)");
            }, "spkeq-app-index");
            warmer.setDaemon(true);
            warmer.setPriority(Thread.MIN_PRIORITY);
            warmer.start();
        }

        DynamicsProcessing dp = null;
        ComputedDsp lastDsp = null;
        String lastArch = null;
        String lastFullSig = null;
        String activeEngine = "off";
        int compatFailStreak = 0;
        long compatRetryAfterMs = 0;
        String lastCompatErr = "";
        int compatBandCap = 0;
        int lastRoute = Integer.MIN_VALUE;
        int lastVol = Integer.MIN_VALUE;
        int lastRot = Integer.MIN_VALUE;
        boolean lastActive = false;
        long lastStatusMs = 0;
        AppRule lastMatchedRule = null;
        long lastMatchMs = 0;
        String lastMatchLogKey = "";
        int lastTargetPct = -1;
        int savedAppVol = -1;
        String volOverridePkg = "";

        // 独立杜比 I/O 单线程执行器：避免 awaitRead()/writeScene() 阻塞 400ms 主控制循环
        final ExecutorService dolbyExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "spkeq-dolby");
            t.setDaemon(true);
            return t;
        });
        final AtomicBoolean serviceRunning = new AtomicBoolean(true);
        final AtomicBoolean dolbyBusy = new AtomicBoolean(false);
        final AtomicBoolean dolbyDirty = new AtomicBoolean(false);
        final Object dpLock = new Object();
        final Object loopWakeLock = new Object();
        final AtomicBoolean loopWakePending = new AtomicBoolean(false);
        final Runnable wakeLoop = () -> {
            loopWakePending.set(true);
            synchronized (loopWakeLock) {
                loopWakeLock.notifyAll();
            }
        };
        final List<FileObserver> wakeObservers = new ArrayList<>();
        try {
            File dirFile = new File(DIR);
            File queueDir = new File(DIR, "dolby_queue");
            if (!queueDir.exists()) queueDir.mkdirs();
            int mask = FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.CREATE | FileObserver.DELETE;
            FileObserver dirObs = new FileObserver(dirFile.getAbsolutePath(), mask) {
                @Override
                public void onEvent(int event, String path) {
                    if (path == null) return;
                    if (path.equals("status.json") || path.startsWith("status.json.")
                            || path.equals("service.log") || path.endsWith(".lock") || path.endsWith(".tmp")) {
                        return;
                    }
                    wakeLoop.run();
                }
            };
            dirObs.startWatching();
            wakeObservers.add(dirObs);
            FileObserver qObs = new FileObserver(queueDir.getAbsolutePath(),
                    FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.CREATE) {
                @Override
                public void onEvent(int event, String path) {
                    if (path != null && path.endsWith(".req")) wakeLoop.run();
                }
            };
            qObs.startWatching();
            wakeObservers.add(qObs);
        } catch (Throwable ignored) {}

        // 退出时优雅恢复硬件 PA 寄存器、清理状态通知与释放 effect
        final DynamicsProcessing[] dpRef = new DynamicsProcessing[1];
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            serviceRunning.set(false);
            wakeLoop.run();
            for (FileObserver obs : wakeObservers) {
                try { obs.stopWatching(); } catch (Throwable ignored) {}
            }
            try {
                dolbyExec.shutdown();
                dolbyExec.awaitTermination(1500, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {}
            try { dolbyExec.shutdownNow(); } catch (Throwable ignored) {}
            try { notifier.shutdown(); notifier.clearSync(); } catch (Throwable ignored) {}
            synchronized (dpLock) {
                try { nativeFx.release(); } catch (Throwable ignored) {}
                try { if (dpRef[0] != null) { dpRef[0].release(); dpRef[0] = null; } } catch (Throwable ignored) {}
            }
            try { dolby.releaseStereo(); dolby.setGameDapEnabled(false); dolby.release(); } catch (Throwable ignored) {}
            try { pa.revertToStock("shutdown"); } catch (Throwable ignored) {}
        }));

        String cachedCfgStamp = null;
        EngineConfig cachedCfg = null;
        String cachedRulesStamp = null;
        Map<String, AppRule> cachedRules = Collections.emptyMap();
        String cachedDspKey = null;
        ComputedDsp cachedDsp = null;

        while (serviceRunning.get()) {
            boolean stateChanged = false;
            boolean dolbyChanged = false;
            boolean interactive = true;
            boolean musicActive = false;
            try {
                long loopNow = System.currentTimeMillis();
                String cfgStamp = fileStamp(OFF_FLAG) + "|" + fileStamp(ALL_DEVICES_FLAG) + "|"
                        + fileStamp(ENGINE_CONF) + "|" + fileStamp(MBC_CONF) + "|" + fileStamp(LIM_CONF);
                if (cachedCfg != null && isCustomPreset(cachedCfg.preset)) {
                    cfgStamp = cfgStamp + "|" + fileStamp(resolveCustomEqPath(cachedCfg.preset));
                }
                EngineConfig cfg;
                if (cachedCfg != null && cfgStamp.equals(cachedCfgStamp)) {
                    cfg = cachedCfg;
                } else {
                    cfg = loadConfig();
                    cachedCfg = cfg;
                    cachedCfgStamp = fileStamp(OFF_FLAG) + "|" + fileStamp(ALL_DEVICES_FLAG) + "|"
                            + fileStamp(ENGINE_CONF) + "|" + fileStamp(MBC_CONF) + "|" + fileStamp(LIM_CONF)
                            + (isCustomPreset(cfg.preset) ? ("|" + fileStamp(resolveCustomEqPath(cfg.preset))) : "");
                }

                interactive = probe.isInteractive();
                musicActive = probe.isMusicActive();
                int rt = probe.routeType();
                boolean knownRoute = rt > 0;
                boolean isSpeaker = speakerRoute(rt);
                boolean externalRoute = knownRoute && !isSpeaker;
                boolean isBtRoute = (rt == 8 || rt == 26 || rt == 27 || rt == 30);
                int audioMode = probe.audioMode();
                boolean callBypass = (audioMode == AUDIO_MODE_IN_CALL
                        || audioMode == AUDIO_MODE_IN_COMMUNICATION
                        || audioMode == AUDIO_MODE_RINGTONE);
                boolean callEndpoint = (rt == 1 || rt == 7);
                boolean dolbyRouteOk = knownRoute && !callBypass && !callEndpoint;
                final boolean stereoAllowed = isBtRoute && !callBypass && !cfg.forceOff && !cfg.bypassMusicDap(isSpeaker);
                final boolean fKnown = knownRoute, fDolbyRouteOk = dolbyRouteOk, fSpk = isSpeaker, fSceneAuto = cfg.dolbySceneAuto;
                final String fMusicPolicy = cfg.musicDolbyPolicy();
                final boolean fMusicManaged = cfg.musicDolbyManaged();
                final String fRouteName = routeName(rt);
                final boolean perBt = cfg.dolbyPerBt;
                final String routeGroup = DolbyController.headphoneGroup(fSceneAuto && !fSpk && cfg.dolbySplitHp, fRouteName);
                dolbyChanged = dolbyDirty.getAndSet(false);
                boolean routeChanged = (rt != lastRoute);
                boolean btCodecChanged = btCodec.poll(isBtRoute, routeChanged, !interactive && !musicActive);
                boolean routeOk = knownRoute && !callEndpoint && !cfg.forceOff && (isSpeaker || cfg.hpEqOn || cfg.allDevices);
                if (routeChanged) {
                    log("路由变化 -> " + routeName(rt) + "(" + rt + ") "
                            + (routeOk ? (externalRoute ? "耳机纯净 EQ 模式（零外放增幅/防削波/1.5ms引擎，仅保留杜比与纯净 EQ）" : "生效") : "旁路（耳机仅保留杜比增益）"));
                    lastRoute = rt;
                }

                // 应用专属音效匹配（未启用或无规则时零开销；3 秒切歌保持防闪烁；删改规则立即生效）
                AppRule activeRule = null;
                if (cfg.appAuto && !cfg.forceOff && knownRoute && !callEndpoint) {
                    String rulesStamp = fileStamp(APP_RULES_CONF);
                    if (!rulesStamp.equals(cachedRulesStamp)) {
                        cachedRules = loadAppRules();
                        cachedRulesStamp = rulesStamp;
                    }
                    Map<String, AppRule> rules = new LinkedHashMap<>(cachedRules);
                    if (!routeOk) rules.values().removeIf(r -> r.dapProfile < 0 && !(isBtRoute && !r.btMode.isEmpty()));
                    if (!rules.isEmpty()) {
                        AppRule hit = probe.findActiveMatchedRule(rules);
                        if (hit != null) {
                            lastMatchedRule = hit;
                            lastMatchMs = loopNow;
                        } else if (lastMatchedRule != null) {
                            AppRule fresh = rules.get(lastMatchedRule.pkg);
                            if (fresh == null || (loopNow - lastMatchMs > APP_HOLDOVER_MS)) {
                                lastMatchedRule = null;
                            } else {
                                lastMatchedRule = fresh;
                            }
                        }
                        if (lastMatchedRule != null) {
                            // 若规则指向已删除的自定义槽位文件，安全回退全局默认预设
                            if (isValidSlotPreset(lastMatchedRule.target)
                                    && !new File(resolveCustomEqPath(lastMatchedRule.target)).exists()) {
                                activeRule = null;
                            } else {
                                activeRule = lastMatchedRule;
                            }
                        }
                    } else {
                        lastMatchedRule = null;
                    }
                } else {
                    lastMatchedRule = null;
                }

                final boolean allowVqe = fDolbyRouteOk && !cfg.forceOff && !fMusicManaged && audioMode == 0;
                final int requestedProfile = activeRule == null || !probe.dapPlaybackSafe || fMusicManaged || !fDolbyRouteOk
                        ? -1 : activeRule.dapProfile;
                final String playbackPackage = requestedProfile < 0 ? "" : activeRule.pkg;
                final AppRule btRule = activeRule;
                if (!routeOk) activeRule = null;
                if (serviceRunning.get() && !dolbyExec.isShutdown() && dolbyBusy.compareAndSet(false, true)) {
                    try {
                        dolbyExec.execute(() -> {
                            try {
                                boolean ch = dolby.poll(false);
                                dolby.vqeAllowed = allowVqe;
                                if (dolby.vqeFx != null && (!allowVqe || dolby.vqeRoute != rt || !dolby.vqeEnabled())) {
                                    dolby.stopVqe(); ch = true;
                                }
                                dolby.vqeRoute = rt;
                                String fGroup = perBt && routeGroup.equals("bluetooth") ? dolby.activeBtGroup(rt) : routeGroup;
                                if (!fKnown) dolby.autoWasOn = false;
                                if (fDolbyRouteOk && dolby.available && dolby.rawDapParamSupported && dolby.completeRead) {
                                    dolby.readAppJournal();
                                    if (!dolby.sceneInitialized || !fGroup.equals(dolby.hpGroup) || !fRouteName.equals(dolby.lastRouteName) ||
                                            fMusicManaged || dolby.autoWasOn != fSceneAuto || requestedProfile < 0) {
                                        if (dolby.releaseAppProfile()) ch = true;
                                    }
                                }
                                boolean watchGame = GamePriority.eligible(rt, audioMode, fMusicPolicy, liveGameDap)
                                        && dolby.available && (dolby.spatAvailable || dolby.gamePriority.active);
                                int gameId = watchGame ? probe.gameCandidate() : 0;
                                boolean prior = dolby.gamePriority.active;
                                boolean priority = dolby.gamePriority.update(watchGame, gameId,
                                        System.nanoTime() / 1000000L, GamePriority::confirmed);
                                if (priority != prior) {
                                    dolby.autoWasOn = false; // Force a readback even after a route handoff.
                                    log("GAME_PRIORITY " + (priority ? "enter" : "leave"));
                                    ch = true;
                                }
                                if (fDolbyRouteOk && dolby.syncRouteScene(fSpk, fRouteName, fSceneAuto, fMusicPolicy, fGroup)) ch = true;
                                if (fDolbyRouteOk) dolby.updatePlaybackPackage(playbackPackage);
                                if (dolby.processCommandFile(fKnown, fMusicManaged, fSpk)) {
                                    ch = true;
                                }
                                if (fDolbyRouteOk && dolby.syncAppProfile(requestedProfile)) ch = true;
                                boolean wasStereo = dolby.stereoVerified;
                                dolby.syncStereo(stereoAllowed, probe.audioManager);
                                if (ch || wasStereo != dolby.stereoVerified) {
                                    dolbyDirty.set(true);
                                    wakeLoop.run();
                                }
                            } catch (Throwable t) {
                                log("dolby worker error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
                            } finally {
                                dolbyBusy.set(false);
                            }
                        });
                    } catch (RejectedExecutionException ignored) {
                        dolbyBusy.set(false);
                    }
                }
                String matchKey = (activeRule == null) ? ""
                        : (activeRule.pkg + "->" + activeRule.target + "@" + activeRule.frameMs
                           + "#v" + activeRule.volPct + "#m" + activeRule.mbcMode);
                if (!matchKey.equals(lastMatchLogKey)) {
                    if (activeRule != null) {
                        log("APP匹配 " + activeRule.label + " (" + activeRule.pkg + ") -> "
                                + activeRule.target
                                + (activeRule.frameMs > 0 ? (" [" + activeRule.frameMs + "ms]") : "")
                                + (activeRule.volPct >= 0 ? (" [vol=" + activeRule.volPct + "%]") : "")
                                + (!activeRule.mbcMode.isEmpty() ? (" [mbc=" + activeRule.mbcMode + "]") : ""));
                    } else if (!lastMatchLogKey.isEmpty()) {
                        log("APP恢复默认 -> " + cfg.preset);
                    }
                    lastMatchLogKey = matchKey;
                }

                int vol = probe.musicVolume();
                int maxVol = probe.musicMaxVolume();

                // 应用专属目标音量覆盖（严格仅在内置扬声器生效；切至蓝牙或短暂未知路由时不清除 savedAppVol，回外放后安全恢复）
                if (activeRule != null && activeRule.volPct >= 0 && routeOk && isSpeaker && !callBypass) {
                    if (!activeRule.pkg.equals(volOverridePkg) || lastTargetPct != activeRule.volPct) {
                        lastTargetPct = activeRule.volPct;
                        if (savedAppVol < 0) savedAppVol = vol;
                        int targetIdx = clampInt(Math.round(activeRule.volPct * maxVol / 100f), 0, maxVol);
                        probe.setMusicVolume(targetIdx);
                        vol = targetIdx;
                        volOverridePkg = activeRule.pkg;
                        log("APP音量 " + activeRule.label + " -> " + activeRule.volPct + "% (" + targetIdx + "/" + maxVol + ")");
                    }
                } else if (!volOverridePkg.isEmpty() && isSpeaker && !callBypass) {
                    if (savedAppVol >= 0) {
                        probe.setMusicVolume(savedAppVol);
                        vol = savedAppVol;
                        log("APP音量恢复 -> " + savedAppVol + "/" + maxVol);
                    }
                    savedAppVol = -1;
                    volOverridePkg = "";
                    lastTargetPct = -1;
                }

                boolean appBypass = (activeRule != null && "bypass".equals(activeRule.target));
                EngineConfig effCfg = (activeRule != null && !appBypass)
                        ? cfg.deriveWith(activeRule.target, activeRule.frameMs, activeRule.mbcMode)
                        : cfg;
                if (externalRoute) {
                    effCfg = cfg.hpEqOn ? effCfg.deriveForHeadphonePeq() : effCfg.deriveForExternal();
                }

                if (isSpeaker && routeOk && !appBypass && !callBypass) effCfg = dolby.guardSpeaker(effCfg);
                boolean needRot = isSpeaker && (effCfg.asym || effCfg.musicRecommend
                        || Math.abs(effCfg.balPort) > 0.01f
                        || Math.abs(effCfg.balLand) > 0.01f || effCfg.width > 0);
                int rot = needRot ? probe.rotation() : 0;

                boolean customEmptyOrZero = isCustomEmptyOrZero(effCfg);
                boolean wantActive = routeOk && !callBypass && !appBypass && !customEmptyOrZero;
                String reason = cfg.forceOff ? "MASTER_OFF" : !knownRoute ? "ROUTE_UNKNOWN"
                        : (callBypass ? "CALL_MODE"
                        : (!routeOk ? (cfg.musicRecommend && !callEndpoint ? "MUSIC_DIRECT" : "ROUTE_OFF")
                        : (appBypass ? "APP_BYPASS"
                        : (customEmptyOrZero ? "ALL_ZERO" : "APPLY"))));
                String bypassReason = wantActive ? "" : reason;

                boolean dolbySpeakerActive = isSpeaker && dolby.available && dolby.dsOn;
                int sigVol = (effCfg.volAdapt || effCfg.vbass > 0) ? vol : -1;
                int sigRot = needRot ? (rot & 3) : 0;
                String effSig = effCfg.signature();
                String dspCacheKey = effSig + "|" + sigVol + "|" + maxVol + "|" + sigRot
                        + "|" + (externalRoute ? 1 : 0) + "|" + (dolbySpeakerActive ? 1 : 0);
                ComputedDsp dsp;
                if (cachedDsp != null && dspCacheKey.equals(cachedDspKey)) {
                    dsp = cachedDsp;
                } else {
                    dsp = computeDsp(effCfg, vol, maxVol, rot, externalRoute, dolbySpeakerActive);
                    cachedDsp = dsp;
                    cachedDspKey = dspCacheKey;
                }
                boolean nativeFused = new File(NATIVE_DISABLED_FLAG).exists();
                boolean wantNative = wantActive && isSpeaker && nativeFx.canAttempt(effCfg, dsp);
                boolean nativeAvail = !nativeFused && nativeFx.isRegistered(false);

                // audioserver 重启 / effect 失效自愈探测
                boolean needRecover = false;
                if (wantActive) {
                    if (nativeFx.effect != null) {
                        boolean healthy = nativeFx.isHealthy();
                        if (wantNative && healthy && nativeFx.stalled(probe.audioManager)) {
                            synchronized (dpLock) { nativeFx.releaseEffectOnly(); }
                            nativeFx.flow.reattached();
                            needRecover = true;
                        } else if (!healthy) {
                            needRecover = true;
                            synchronized (dpLock) { nativeFx.release(); }
                            nativeFx.recordFailure("lost_control");
                            wantNative = isSpeaker && nativeFx.canAttempt(effCfg, dsp);
                        }
                    } else if (dp != null) {
                        try {
                            if (!dp.getEnabled() || !dp.hasControl()) needRecover = true;
                        } catch (Throwable t) {
                            needRecover = true;
                        }
                    } else if (loopNow >= compatRetryAfterMs) {
                        needRecover = true;
                    }
                    if (wantNative && nativeFx.effect == null) needRecover = true;
                    if (!wantNative && nativeFx.effect != null) needRecover = true;
                }

                String fullSig = effSig + "|gp=" + cfg.preset + "|app=" + matchKey
                        + "|ext=" + (externalRoute ? 1 : 0)
                        + "|dbsp=" + (dolbySpeakerActive ? 1 : 0)
                        + "|act=" + (wantActive ? 1 : 0) + "|nat=" + (wantNative ? 1 : 0)
                        + "|v=" + sigVol + "|r=" + sigRot + "|rsn=" + reason;

                stateChanged = !fullSig.equals(lastFullSig) || needRecover;

                if (stateChanged) {
                    if (!wantActive) {
                        synchronized (dpLock) {
                            nativeFx.release();
                            if (dp != null) {
                                try { dp.release(); } catch (Throwable ignored) {}
                                dp = null;
                                dpRef[0] = null;
                                lastDsp = null;
                                lastArch = null;
                            }
                        }
                        activeEngine = "off";
                        compatFailStreak = 0;
                        compatRetryAfterMs = 0;
                        lastCompatErr = "";
                        if (lastActive || lastFullSig == null) {
                            log(cfg.forceOff
                                    ? "BYPASS (总开关已关闭模块，已卸载 effect)"
                                    : (callBypass ? "BYPASS (通话/语音模式 audioMode=" + audioMode + "，已自动旁路)"
                                    : (!routeOk ? "BYPASS (非扬声器输出，已卸载 effect)"
                                    : (appBypass ? "BYPASS (应用已旁路 DSP: " + activeRule.label + "，已卸载 effect)"
                                                 : "BYPASS (自定义曲线为空或全零)"))));
                        }
                    } else {
                        boolean handledNative = false;
                        float effBalLand = effCfg.landscapeBalance(rot, externalRoute);
                        if (wantNative) {
                            synchronized (dpLock) {
                                if (dp != null) {
                                    try { dp.release(); } catch (Throwable ignored) {}
                                    dp = null;
                                    dpRef[0] = null;
                                    lastArch = null;
                                }
                            }
                            if (nativeFx.effect == null) {
                                boolean attached;
                                synchronized (dpLock) { attached = nativeFx.attach(effCfg, dsp); }
                                if (attached) {
                                    handledNative = true;
                                    activeEngine = "native_iir";
                                    compatFailStreak = 0;
                                    compatRetryAfterMs = 0;
                                    lastCompatErr = "";
                                    lastDsp = dsp;
                                    log(String.format(Locale.US,
                                            "APPLY[native_iir] preset=%s drive=%d vbass=%d%% width=%d%%(%s) mbc=%s asym=%d bal=%.1f/%.1f hpf=%.0fHz in=%+.1f/%+.1fdB lim=%.1fdB",
                                            effCfg.preset, effCfg.drive, effCfg.vbass, effCfg.width,
                                            dsp.isLandscape ? "land" : "port",
                                            dsp.mbcEnabled ? effCfg.mbcMode : "off",
                                            effCfg.asym ? 1 : 0, effCfg.balPort, effBalLand,
                                            dsp.effectiveHpfHz, dsp.inputGainDbCh0, dsp.inputGainDbCh1, dsp.limThresholdDb));
                                }
                            } else if (nativeFx.update(effCfg, dsp)) {
                                handledNative = true;
                                activeEngine = "native_iir";
                                lastDsp = dsp;
                                String prevEff = (lastFullSig != null && lastFullSig.contains("|gp="))
                                        ? lastFullSig.substring(0, lastFullSig.indexOf("|gp=")) : "";
                                if (!(vol != lastVol && rot == lastRot && effSig.equals(prevEff))) {
                                    log(String.format(Locale.US,
                                            "UPDATE[native_iir] seq=%d preset=%s vbass=%d%% width=%d%%(%s) mbc=%s bal=%.1f/%.1f rot=%d°",
                                            nativeFx.seq, effCfg.preset, effCfg.vbass, effCfg.width,
                                            dsp.isLandscape ? "land" : "port",
                                            dsp.mbcEnabled ? effCfg.mbcMode : "off",
                                            effCfg.balPort, effBalLand, rot * 90));
                                }
                            } else {
                                synchronized (dpLock) { nativeFx.release(); }
                            }
                        } else if (nativeFx.effect != null) {
                            synchronized (dpLock) { nativeFx.release(); }
                        }

                        if (!handledNative) {
                            ComputedDsp compatDsp = (compatBandCap > 0 && dsp.bandCount > compatBandCap)
                                    ? resampleBandsForCompat(dsp, compatBandCap) : dsp;
                            String arch = compatDsp.archKey();
                            boolean structuralChange = (dp == null) || needRecover || !arch.equals(lastArch);
                            if (structuralChange) {
                                if (needRecover && dp != null) log("检测到 audioserver 重建/effect 失控，自动重建恢复");
                                synchronized (dpLock) {
                                    if (dp != null) {
                                        try { dp.release(); } catch (Throwable ignored) {}
                                        dp = null;
                                        dpRef[0] = null;
                                    }
                                }
                                try {
                                    CompatAttachResult res;
                                    synchronized (dpLock) {
                                        res = attachCompatEffect(dsp, compatBandCap);
                                        dp = res.dp;
                                        dpRef[0] = dp;
                                    }
                                    lastDsp = res.effectiveDsp;
                                    lastArch = res.effectiveDsp.archKey();
                                    compatBandCap = (res.effectiveDsp.bandCount < dsp.bandCount)
                                            ? res.effectiveDsp.bandCount : 0;
                                    compatFailStreak = 0;
                                    compatRetryAfterMs = 0;
                                    lastCompatErr = "";
                                    activeEngine = "compat_fft";
                                    AudioEffect.Descriptor desc = dp.getDescriptor();
                                    String prioTag = (res.priority != 0) ? (" prio=" + res.priority) : "";
                                    log(String.format(Locale.US,
                                            "APPLY[compat_fft] preset=%s drive=%d mbc=%s(%d段) adapt=%d asym=%d bal=%.1f/%.1f hpf=%.0fHz frame=%dms(%d段) in=%+.1f/%+.1fdB lim=%.1fdB%s (%s)",
                                            effCfg.preset, effCfg.drive,
                                            res.effectiveDsp.mbcEnabled ? effCfg.mbcMode : "off", res.effectiveDsp.mbcBands.size(),
                                            effCfg.volAdapt ? 1 : 0, effCfg.asym ? 1 : 0, effCfg.balPort, effBalLand,
                                            res.effectiveDsp.effectiveHpfHz, res.effectiveDsp.frameMs, res.effectiveDsp.bandCount,
                                            res.effectiveDsp.inputGainDbCh0, res.effectiveDsp.inputGainDbCh1,
                                            res.effectiveDsp.limThresholdDb, prioTag, desc.name));
                                } catch (Throwable t) {
                                    compatFailStreak++;
                                    long backoffMs = (compatFailStreak <= 1) ? 2000L
                                            : (compatFailStreak == 2 ? 5000L
                                            : (compatFailStreak == 3 ? 15000L : 30000L));
                                    compatRetryAfterMs = loopNow + backoffMs;
                                    activeEngine = "error";
                                    String errMsg = t.getClass().getSimpleName() + ": " + t.getMessage();
                                    if (!errMsg.equals(lastCompatErr) || compatFailStreak <= 2) {
                                        log("compat_fft 挂载失败 (#" + compatFailStreak + ", " + (backoffMs / 1000L) + "s后重试): " + errMsg);
                                    }
                                    lastCompatErr = errMsg;
                                }
                            } else {
                                try {
                                    updateEffectInPlace(dp, lastDsp, compatDsp);
                                    lastDsp = compatDsp;
                                    activeEngine = "compat_fft";
                                    String prevEff = (lastFullSig != null && lastFullSig.contains("|gp="))
                                            ? lastFullSig.substring(0, lastFullSig.indexOf("|gp=")) : "";
                                    if (!(vol != lastVol && rot == lastRot && effSig.equals(prevEff))) {
                                        log(String.format(Locale.US,
                                                "UPDATE[compat_fft] preset=%s drive=%d mbc=%s bal=%.1f/%.1f vol=%d/%d rot=%d°",
                                                effCfg.preset, effCfg.drive,
                                                compatDsp.mbcEnabled ? effCfg.mbcMode : "off",
                                                effCfg.balPort, effBalLand, vol, maxVol, rot * 90));
                                    }
                                } catch (Throwable t) {
                                    log("热更新异常，降级重建: " + t.getClass().getSimpleName());
                                    synchronized (dpLock) {
                                        try { dp.release(); } catch (Throwable ignored) {}
                                        dp = null;
                                        dpRef[0] = null;
                                    }
                                    try {
                                        CompatAttachResult res;
                                        synchronized (dpLock) {
                                            res = attachCompatEffect(dsp, compatBandCap);
                                            dp = res.dp;
                                            dpRef[0] = dp;
                                        }
                                        lastDsp = res.effectiveDsp;
                                        lastArch = res.effectiveDsp.archKey();
                                        compatBandCap = (res.effectiveDsp.bandCount < dsp.bandCount)
                                                ? res.effectiveDsp.bandCount : 0;
                                        compatFailStreak = 0;
                                        compatRetryAfterMs = 0;
                                        lastCompatErr = "";
                                        activeEngine = "compat_fft";
                                    } catch (Throwable t2) {
                                        compatFailStreak++;
                                        long backoffMs = (compatFailStreak <= 1) ? 2000L
                                                : (compatFailStreak == 2 ? 5000L
                                                : (compatFailStreak == 3 ? 15000L : 30000L));
                                        compatRetryAfterMs = loopNow + backoffMs;
                                        activeEngine = "error";
                                        String errMsg = t2.getClass().getSimpleName() + ": " + t2.getMessage();
                                        if (!errMsg.equals(lastCompatErr) || compatFailStreak <= 2) {
                                            log("compat_fft 重建失败 (#" + compatFailStreak + ", " + (backoffMs / 1000L) + "s后重试): " + errMsg);
                                        }
                                        lastCompatErr = errMsg;
                                    }
                                }
                            }
                        }
                    }
                    lastFullSig = fullSig;
                    lastActive = wantActive;
                    lastVol = vol;
                    lastRot = rot;
                }

                // 硬件 PA 推力与看门狗维护（严格仅内置扬声器生效；pa_drive==0 时完全只读）
                btCodec.autoManage(isBtRoute, cfg, btRule);
                pa.tick(cfg.paDrive, wantActive && isSpeaker, stateChanged, interactive);

                // 常驻状态通知（静默更新 + 耳机空间音频/功能状态展示 + 自动防误划守护）
                notifier.update(cfg.notifyStatus, wantActive, reason, activeEngine,
                        cfg, effCfg, dsp, dolby, btCodec, rt, vol, maxVol, rot, interactive);

                // 定期刷新遥测 JSON（状态变化立写；亮屏每 15 秒刷新电量/PA，息屏静默免刷闪存）
                long now = System.currentTimeMillis();
                AppRule statusRule = (externalRoute && cfg.hpEqOn) ? null : activeRule;
                boolean periodicDue = (lastStatusMs == 0) || (interactive && (now - lastStatusMs >= 15000L));
                if (stateChanged || dolbyChanged || btCodecChanged || vol != lastVol || rot != lastRot || periodicDue) {
                    writeStatusJson(cfg, effCfg, statusRule, dsp, pa, dolby, btCodec, wantActive, reason,
                            bypassReason, audioMode, activeEngine, nativeAvail, nativeFused, rt, vol, maxVol, rot);
                    lastStatusMs = now;
                    lastVol = vol;
                    lastRot = rot;
                }
            } catch (Throwable t) {
                log("loop error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            long sleepMs = (!interactive && !musicActive && !stateChanged && !dolbyChanged) ? 1000L : 400L;
            try {
                synchronized (loopWakeLock) {
                    if (!loopWakePending.getAndSet(false)) {
                        loopWakeLock.wait(sleepMs);
                    }
                    loopWakePending.set(false);
                }
            } catch (Throwable ignored) {}
        }
    }
}
