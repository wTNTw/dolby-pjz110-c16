import java.util.Arrays;

// Only decision logic; never access the Android adapter in host tests.
public class BtBridge {
    public static void main(String[] args) {
        long[] current = {19, 5, 2, 2, 2, 32777, 0, 1543503872, 0};
        long[] cap = {19, 9, 42, 3, 2, 0, 0, 0, 0};
        long[] best = SpkeqBtBridge.target(current, cap, new String[]{"best"});
        assert best[2] == 32 && best[3] == 2 && best[5] == 32776;
        assert !SpkeqBtBridge.matches(current, best);
        for (String bits : new String[]{"1", "2"}) {
            long[] next = SpkeqBtBridge.target(current, cap, new String[]{"19", "8", bits});
            assert next[2] == 8 && next[3] == Integer.parseInt(bits) && next[5] == 32777;
        }
        long[] abr = SpkeqBtBridge.target(best, cap, new String[]{"19", "2", "2", "32777"});
        assert SpkeqBtBridge.matches(current, abr); // priority need not match
        assert !Arrays.equals(current, abr);
        long[] other = {4, 1, 2, 2, 2, 0, 0, 0, 0};
        long[] ldac = SpkeqBtBridge.target(current, other, new String[]{"4", "2", "2"});
        assert ldac[0] == 4 && ldac[5] == 1000 && ldac[7] == 0;
        for (String[] bad : new String[][]{{"19","4","2"},{"19","2","4"},{"4","2","2"}}) {
            try {
                SpkeqBtBridge.target(current, cap, bad);
                throw new AssertionError("unsupported capability accepted");
            } catch (IllegalArgumentException expected) {}
        }
        System.out.println("BT bridge: best, ABR, bit depth, masks, vendor fields and readback passed");
    }
}
