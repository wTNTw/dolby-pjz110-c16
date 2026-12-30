// Adapted from the PJZ110 btcodec-runtime-fix-20261230 reference.
// Separate app_process entry point: never load the DSP service to change a codec.
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;

public final class SpkeqBtBridge implements BluetoothProfile.ServiceListener {
    private static final String[] FIELDS = {"CodecType", "CodecPriority", "SampleRate",
        "BitsPerSample", "ChannelMode", "CodecSpecific1", "CodecSpecific2",
        "CodecSpecific3", "CodecSpecific4"};
    private static final long LHDC_V5 = 19;
    private static final long LDAC = 4;
    private final Class<?> codecClass;
    private final BluetoothAdapter adapter;
    private final String[] args;
    private volatile boolean bound;

    private SpkeqBtBridge(BluetoothAdapter adapter, String[] args) throws Exception {
        this.adapter = adapter;
        this.args = args;
        codecClass = Class.forName("android.bluetooth.BluetoothCodecConfig");
    }

    private static Object get(Object obj, String method) throws Exception {
        return obj.getClass().getMethod(method).invoke(obj);
    }

    private static long[] fields(Object config) throws Exception {
        if (config == null) throw new Exception("no_codec_status");
        long[] values = new long[FIELDS.length];
        for (int i = 0; i < values.length; i++) {
            values[i] = ((Number) get(config, "get" + FIELDS[i])).longValue();
        }
        return values;
    }

    private static int choose(int requested, int available) {
        if (requested < 0 || (requested & ~available) != 0)
            throw new IllegalArgumentException("unsupported_mask");
        return Integer.highestOneBit(requested == 0 ? available : requested);
    }

    // Type, priority, sampling rate, bit depth, channel mode, vendor fields 1..4.
    static long[] target(long[] original, long[] cap, String[] args) {
        boolean best = "best".equals(args[0]);
        long type = best ? original[0] : Integer.parseInt(args[0]);
        if (type != cap[0]) throw new IllegalArgumentException("codec_not_selectable");
        long[] result = original.clone();
        result[0] = type;
        result[1] = cap[1];
        result[2] = choose(best ? 0 : Integer.parseInt(args[1]), (int) cap[2]);
        result[3] = choose(best ? 0 : Integer.parseInt(args[2]), (int) cap[3]);
        result[4] = cap[4];
        if (type != original[0]) {
            result[5] = type == LHDC_V5 ? 32777 : type == LDAC ? 1000 : 0;
            result[6] = result[8] = 0;
            result[7] = type == LHDC_V5 ? 1543503872L : 0;
        }
        if (best && type == LHDC_V5) {
            result[5] = 32776;
            if (result[7] == 0) result[7] = 1543503872L;
        } else if (best && type == LDAC) {
            result[5] = 1000;
        } else if (args.length == 4) {
            result[5] = Long.parseLong(args[3]);
        }
        return result;
    }

    static boolean matches(long[] current, long[] wanted) {
        if (current.length != 9 || wanted.length != 9) return false;
        for (int i = 0; i < 9; i++) {
            if (i != 1 && current[i] != wanted[i]) return false; // priority can change
        }
        return true;
    }

    private long[] apply(BluetoothA2dp profile) throws Exception {
        BluetoothDevice device = (BluetoothDevice) get(profile, "getActiveDevice");
        if (device == null) throw new Exception("no_active_device");
        Method status = profile.getClass().getMethod("getCodecStatus", BluetoothDevice.class);
        Object state = status.invoke(profile, device);
        if (state == null) throw new Exception("no_codec_status");
        long[] original = fields(get(state, "getCodecConfig"));
        long type = "best".equals(args[0]) ? original[0] : Integer.parseInt(args[0]);
        List<?> caps = (List<?>) get(state, "getCodecsSelectableCapabilities");
        if (caps == null || caps.isEmpty()) throw new Exception("no_selectable_capabilities");
        long[] wanted = null;
        for (Object item : caps) {
            long[] cap = fields(item);
            if (cap[0] == type) {
                wanted = target(original, cap, args);
                break;
            }
        }
        if (wanted == null) throw new Exception("codec_not_selectable");
        Object config = codecClass.getConstructor(int.class, int.class, int.class,
            int.class, int.class, long.class, long.class, long.class, long.class)
            .newInstance((int) wanted[0], (int) wanted[1], (int) wanted[2], (int) wanted[3],
                (int) wanted[4], wanted[5], wanted[6], wanted[7], wanted[8]);
        if (!Boolean.TRUE.equals(state.getClass().getMethod("isCodecConfigSelectable", codecClass)
                .invoke(state, config))) throw new Exception("target_not_selectable");
        if (!device.equals(get(profile, "getActiveDevice"))) throw new Exception("active_device_changed");
        profile.getClass().getMethod("setCodecConfigPreference", BluetoothDevice.class, codecClass)
            .invoke(profile, device, config);
        long end = SystemClock.elapsedRealtime() + 4000;
        while (SystemClock.elapsedRealtime() < end) {
            Thread.sleep(100);
            if (!device.equals(get(profile, "getActiveDevice"))) throw new Exception("active_device_changed");
            Object updated = status.invoke(profile, device);
            if (updated == null) continue;
            Object readback = get(updated, "getCodecConfig");
            if (readback == null) continue;
            long[] current = fields(readback);
            if (matches(current, wanted)) return current;
        }
        throw new Exception("apply_timeout");
    }

    private static void finish(String result, int code) {
        System.out.println(result);
        System.out.flush();
        System.exit(code);
    }

    private static String error(Throwable e) {
        return "ERR_BTCODEC " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
    }

    @Override public void onServiceDisconnected(int profile) {}

    @Override public void onServiceConnected(int id, BluetoothProfile proxy) {
        if (bound || id != BluetoothProfile.A2DP) return;
        bound = true;
        new Thread(() -> {
            String result;
            int rc;
            try {
                long[] f = apply((BluetoothA2dp) proxy);
                result = "OK_BTCODEC type=" + f[0] + " srMask=" + f[2]
                    + " bitsMask=" + f[3] + " s1=" + f[5];
                rc = 0;
            } catch (Throwable e) {
                result = error(e);
                rc = 1;
            } finally {
                try { adapter.closeProfileProxy(id, proxy); } catch (Throwable ignored) {}
            }
            finish(result, rc);
        }, "spkeq-codec").start();
    }

    public static void main(String[] args) {
        try {
            if (args.length > 0 && "--set-bt-codec".equals(args[0]))
                args = Arrays.copyOfRange(args, 1, args.length);
            if (!(args.length == 1 && "best".equals(args[0])) && args.length != 3 && args.length != 4)
                throw new IllegalArgumentException("invalid_arguments");
            if (Looper.getMainLooper() == null) Looper.prepareMainLooper();
            for (Method m : Class.forName("android.bluetooth.BluetoothFrameworkInitializer").getDeclaredMethods()) {
                if (!m.getName().equals("setBluetoothServiceManager") || m.getParameterCount() != 1) continue;
                Constructor<?> ctor = m.getParameterTypes()[0].getDeclaredConstructor();
                ctor.setAccessible(true);
                m.invoke(null, ctor.newInstance());
                break;
            }
            Object thread = Class.forName("android.app.ActivityThread").getMethod("systemMain").invoke(null);
            Context ctx = (Context) get(thread, "getSystemContext");
            BluetoothManager manager = (BluetoothManager) ctx.getSystemService(Context.BLUETOOTH_SERVICE);
            if (manager == null || manager.getAdapter() == null) throw new Exception("no_bluetooth_manager");
            SpkeqBtBridge bridge = new SpkeqBtBridge(manager.getAdapter(), args);
            if (!bridge.adapter.getProfileProxy(ctx, bridge, BluetoothProfile.A2DP))
                throw new Exception("bind_a2dp_failed");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                if (!bridge.bound) finish("ERR_BTCODEC bind_a2dp_timeout", 3);
            }, 6000);
            Looper.loop();
        } catch (Throwable e) {
            finish(error(e), 2);
        }
    }
}
