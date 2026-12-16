// Manual PJZ110 test. Run only while idle with a fixed route, no automated scene changes.
public class LevelProbe {
    public static void main(String[] args) throws Exception {
        DynEqService.DolbyController d = new DynEqService.DolbyController();
        d.ensureInit(200);
        try {
            d.poll(true);
            if(!d.hasControl() || !d.rawDapParamSupported || !d.completeRead || d.gameDapEnabled)
                throw new IllegalStateException("DAP control required");
            DynEqService.DolbyScene original=d.captureCurrent();
            try {
                for(int p=0;p<8;p++) {
                    final int profile=p;
                    d.dapSetInt(d.DAP_PARAM_PROFILE,p);
                    d.awaitRead(()->d.profile==profile);
                    for(int id:new int[]{d.DS_VL_IN,d.DS_VL_OUT}) {
                        int prior=d.dapGetProfInt(id,p);
                        int value=prior==-304?-320:-304;
                        try {
                            d.dapSetProfInt(id,value,p);
                            Thread.sleep(160);
                            int got=d.dapGetProfInt(id,p);
                            System.out.println("profile="+p+" id="+id+" prior="+prior+" target="+value+" got="+got);
                        } finally {
                            d.dapSetProfInt(id,prior,p);
                            Thread.sleep(160);
                            if(d.dapGetProfInt(id,p)!=prior) throw new AssertionError("restore failed");
                        }
                    }
                }
            } finally {
                d.poll(true);
                d.writeScene(original);
                System.out.println("original restored");
            }
        } finally {d.release();}
        System.exit(0);
    }
}
