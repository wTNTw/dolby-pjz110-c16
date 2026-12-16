import java.util.Arrays;

// Manual check with playback stopped and DAP off. Save and restore Custom and the selected profile.
public class DapProbe {
    public static void main(String[] args) throws Exception {
        DynEqService.DolbyController d = new DynEqService.DolbyController();
        d.ensureInit(200);
        try {
            if (!d.rawDapParamSupported || d.dsOn || d.profile == 3 || !d.hasControl())
                throw new IllegalStateException("Requires idle DAP off, non-Custom profile");
            for (int p=0; p<8; ++p) {
                System.out.print("p"+p+" ");
                for (int id=101;id<=116;++id) if (id!=110) {
                    System.out.print(id+"="+d.dapGetProfInt(id,p)+" ");
                }
                System.out.println(Arrays.toString(d.dapGetProfIntArray(110,p,20)));
            }
            int old=d.profile;
            int vin=d.dapGetProfInt(114,old);
            try {
                d.dapSetProfInt(114,-304,old);
                Thread.sleep(180);
                System.out.println("active DVLI="+d.dapGetProfInt(114,old));
            } finally {
                d.dapSetProfInt(114,vin,old);
                Thread.sleep(180);
                if(d.dapGetProfInt(114,old)!=vin)throw new AssertionError("DVLI");
            }
            try {
            d.dapSetInt(d.DAP_PARAM_PROFILE,3); Thread.sleep(160);
            int[] orig=d.dapGetProfIntArray(110,3,20);
            int[] test=orig.clone();
            int[] keys={113,114,109,108,106};
            int[] save=new int[keys.length];
            for(int i=0;i<keys.length;i++)save[i]=d.dapGetProfInt(keys[i],3);
            try {
                test[0]=-576; test[1]=576; test[2]=193;
                d.dapSetProfIntArray(110,test,3); Thread.sleep(150);
                System.out.println("GEQ "+Arrays.toString(d.dapGetProfIntArray(110,3,20)));
                for (int[] kv:new int[][]{{113,17},{114,-304},{109,6},{108,11},{109,8}}) {
                    d.dapSetProfInt(kv[0],kv[1],3); Thread.sleep(160);
                    System.out.println(kv[0]+"="+kv[1]+" read="+d.dapGetProfInt(kv[0],3)+" de="+d.dapGetProfInt(108,3)+" duck="+d.dapGetProfInt(109,3));
                }
            } finally {
                d.dapSetProfIntArray(110,orig,3);
                for(int i=0;i<keys.length;i++)d.dapSetProfInt(keys[i],save[i],3);
                Thread.sleep(300);
                if(!Arrays.equals(orig,d.dapGetProfIntArray(110,3,20)))throw new AssertionError("GEQ");
                for(int i=0;i<keys.length;i++) if(save[i]!=d.dapGetProfInt(keys[i],3))throw new AssertionError(keys[i]);
            }
            } finally {
                d.dapSetInt(d.DAP_PARAM_PROFILE,old); Thread.sleep(160);
                if (d.dapGetInt(d.DAP_PARAM_PROFILE)!=old) throw new AssertionError("profile");
            }
            System.out.println("RESTORED");
        } finally { d.release(); }
    }
}
