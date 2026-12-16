import java.nio.*;
import java.util.Arrays;

// Compare the serialized IIR packet and compatibility EQ, independently of the HAL.
public class Rotation {
    static byte[] mirror(byte[] packet) {
        byte[] copy = packet.clone();
        ByteBuffer b = ByteBuffer.wrap(copy).order(ByteOrder.LITTLE_ENDIAN);
        for (int pos : new int[]{24,56}) { // HPF and biquad counts
            int left = b.getInt(pos);
            b.putInt(pos,b.getInt(pos+4));
            b.putInt(pos+4,left);
        }
        int size = DynEqService.NATIVE_MAX_BIQUADS*16;
        System.arraycopy(packet,72,copy,72+size,size);
        System.arraycopy(packet,72+size,copy,72,size);
        int hash = 0x811c9dc5;
        for (int i=0;i<copy.length-4;i++) hash=(hash ^ (copy[i] & 255))*16777619;
        b.putInt(copy.length-4,hash);
        return copy;
    }
    public static void main(String[] args) {
        int count=0;
        for(String p:new String[]{"airy","balanced","bass","vocal","punch","k1_evo"})
        for(int v:new int[]{72,100,120})
        for(boolean asym:new boolean[]{true,false})
        for(boolean dap:new boolean[]{true,false}) {
            DynEqService.EngineConfig c=new DynEqService.EngineConfig();
            c.preset=p; c.asym=asym; c.hpfHz=115; c.balLand=0; c.volAdapt=true;
            DynEqService.ComputedDsp a=DynEqService.computeDsp(c,v,160,1,false,dap);
            DynEqService.ComputedDsp b=DynEqService.computeDsp(c,v,160,3,false,dap);
            assert a.isLandscape && b.isLandscape && !a.swapped && b.swapped;
            assert a.modeCh0==(asym?1:0) && b.modeCh0==(asym?2:0);
            assert Arrays.equals(a.preCh0,b.preCh1) && Arrays.equals(a.preCh1,b.preCh0);
            assert Arrays.equals(a.postCh0,b.postCh1) && Arrays.equals(a.postCh1,b.postCh0);
            byte[] x=DynEqService.NativeBackend.encodeParams(c,a,1);
            byte[] y=DynEqService.NativeBackend.encodeParams(c,b,1);
            assert Arrays.equals(mirror(x),y):p+" "+v+" offset="+Arrays.mismatch(mirror(x),y);
            assert Arrays.equals(x,y)!=asym;
            count++;
        }
        DynEqService.EngineConfig music = new DynEqService.EngineConfig();
        music.musicRecommend=true;
        music.useMusicDefaults();
        assert music.trebleTrim==-3 && music.balLand==0;
        for (int rot : new int[]{0,1,2,3,1,3,0}) {
            DynEqService.ComputedDsp d=DynEqService.computeDsp(music,100,160,rot,false,true);
            assert Math.abs(d.inputGainDbCh0-d.inputGainDbCh1-(rot==3 ? -3 : 0))<0.001;
            assert music.landscapeBalance(rot,true)==0 && music.balLand==0;
        }
        music.musicRecommend=false;
        music.balLand=1.5f;
        assert music.landscapeBalance(3,false)==1.5f;
        System.out.println("90/270 rotation checks passed: "+count);
    }
}
