import android.media.*;
import java.nio.*;
import java.util.Locale;

// Decode official AC-4 clips without sending any samples to an output.
// Print 250 ms per-channel RMS windows, never raw audio.
public class Ac4Channels {
    public static void main(String[] args) throws Exception {
        android.os.Looper.prepare();
        MediaExtractor ex=new MediaExtractor();
        MediaCodec codec=MediaCodec.createByCodecName("c2.dolby.ac4.decoder");
        try {
            boolean ajoc=args[0].endsWith(".ac4");
            boolean fixture=ajoc || (args.length>1 && args[1].equals("ajoc"));
            java.security.MessageDigest pcm=java.security.MessageDigest.getInstance("SHA-256");
            ByteBuffer raw=null;
            int packets=0;
            if (fixture) {
                byte[] bytes=java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(args[0]));
                byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
                String id=new java.math.BigInteger(1,hash).toString(16);
                boolean known=ajoc
                        ? id.equals("164be1d3a7439af7c5eb8f6c96a3ba6898a348735473cf4b694781eb802abe7a")
                        : id.equals("71835643d979cfe2198261e44ac4cd04fb01fb4ef9480a6ba676318041a77739")
                        || id.equals("326f0c18baf6ccee79ba6b71097fec9edb1dff05241e5665f9e5725917cef9f3");
                if(!known) throw new IllegalArgumentException("Expected Chromium A-JOC fixture");
                if(ajoc) raw=ByteBuffer.wrap(bytes);
            }
            if(ajoc){
                codec.configure(MediaFormat.createAudioFormat("audio/ac4",48000,2),null,null,0);
            } else {
                ex.setDataSource(args[0]);
                int t=0;
                while (t<ex.getTrackCount() && !"audio/ac4".equals(ex.getTrackFormat(t).getString(MediaFormat.KEY_MIME))) t++;
                if(t==ex.getTrackCount()) throw new IllegalArgumentException("AC-4 required");
                ex.selectTrack(t);
                codec.configure(ex.getTrackFormat(t),null,null,0);
            }
            codec.start();
            boolean ended=false, eos=false;
            MediaCodec.BufferInfo info=new MediaCodec.BufferInfo();
            double[] energy=new double[12], totals=new double[12], sample=new double[12];
            double[][] cross=new double[12][12];
            int channels=0;
            int frame=0;
            long deadline=android.os.SystemClock.elapsedRealtime()+60000;
            while(!eos && android.os.SystemClock.elapsedRealtime()<deadline){
                int i=ended?-1:codec.dequeueInputBuffer(10000);
                if(i>=0){
                    int n;
                    long pts;
                    if (ajoc) {
                        pts=packets*1001000L/30;
                        n=-1;
                        if(raw.hasRemaining()){
                            int start=raw.position();
                            if(raw.getShort()!=(short)0xac40) throw new IllegalArgumentException("AC40 required");
                            n=raw.getShort()&65535;
                            if(n==65535) n=((raw.get()&255)<<16)|(raw.getShort()&65535);

                            raw.position(raw.position()+n);
                            n=raw.position()-start;
                            codec.getInputBuffer(i).put(raw.array(),start,n);
                            packets++;
                        }
                    } else {
                        n=ex.readSampleData(codec.getInputBuffer(i),0);
                        if(n>0 && packets++==0) System.out.printf("size=%d prefix=%04x fmt=%s%n",n,codec.getInputBuffer(i).order(ByteOrder.BIG_ENDIAN).getShort(0)&65535,ex.getTrackFormat(ex.getSampleTrackIndex()));
                        pts=ex.getSampleTime();
                    }
                    ended=n<0;
                    codec.queueInputBuffer(i,0,Math.max(0,n),ended?0:pts,ended?MediaCodec.BUFFER_FLAG_END_OF_STREAM:0);
                    if(!ended && !ajoc) ex.advance();
                }
                int j=codec.dequeueOutputBuffer(info,10000);
                if(j<0) continue;
                try {
                    if(info.size>0) {
                        MediaFormat fmt=codec.getOutputFormat(j);
                        if(channels==0){
                            channels=fmt.getInteger("channel-count");
                            if(channels<1 || channels>12) throw new IllegalStateException(fmt.toString());
                            System.out.println("channels="+channels);
                        }
                        if(fmt.getInteger("channel-count")!=channels || fmt.getInteger("sample-rate")!=48000
                                || fmt.getInteger("pcm-encoding",2)!=2 || info.size%(2*channels)!=0)
                            throw new IllegalStateException("Expected stable 48 kHz PCM16: "+fmt);
                        ByteBuffer b=codec.getOutputBuffer(j).order(ByteOrder.LITTLE_ENDIAN);
                        b.position(info.offset).limit(info.offset+info.size);
                        pcm.update(b.duplicate());
                        while(b.hasRemaining()){
                            for(int k=0;k<channels;k++){
                                double v=b.getShort()/32768.0;
                                sample[k]=v;
                                for(int l=0;l<k;l++) cross[k][l]+=sample[l]*v;
                                energy[k]+=v*v; totals[k]+=v*v;
                            }
                            if(++frame%12000==0){
                                System.out.printf(Locale.ROOT,"%.2f",frame/48000.0);
                                for(int k=0;k<channels;k++){
                                    System.out.printf(Locale.ROOT," %.1f",10*Math.log10(Math.max(1e-12,energy[k]/12000)));
                                    energy[k]=0;
                                }
                                System.out.println();
                            }
                        }
                    }
                    eos=(info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM)!=0;
                } finally { codec.releaseOutputBuffer(j,false); }
            }
            System.out.println("packets="+packets);
            if(!eos || (fixture ? packets!=64 : frame<31*48000)) throw new IllegalStateException("incomplete audio ID clip");
            int active=0;
            for(int k=0;k<channels;k++) if(totals[k]/frame>1e-8) active |= 1<<k;
            System.out.printf("frames=%d active=0x%x%n",frame,active);
            for(int k=1;k<channels;k++) for(int l=0;l<k;l++){
                double norm=Math.sqrt(totals[k]*totals[l]);
                if(norm>0) System.out.printf(Locale.ROOT,"pair=%d,%d similarity=%.8f diffEnergy=%.8f%n",
                    l,k,cross[k][l]/norm,totals[k]+totals[l]-2*cross[k][l]);
            }
            System.out.printf("pcm_sha256=%064x%n",new java.math.BigInteger(1,pcm.digest()));
            int expectedChannels=args.length>2 ? Integer.parseInt(args[2]) : 12;
            int expected=fixture ? (expectedChannels==2 ? 3 : 4) : args.length>1 ? Integer.decode(args[1]) : 0xfcf;
            int expectedFrames=args.length>3 ? Integer.parseInt(args[3]) : fixture ? 102502 : 1536000;
            if(channels!=expectedChannels || frame!=expectedFrames || active!=expected) throw new AssertionError("unexpected PCM allocation");
            for(int k=1;k<channels;k++) for(int l=0;l<k;l++){
                if((active&(1<<k))!=0 && (active&(1<<l))!=0 &&
                        Math.abs(cross[k][l])>=0.999999*Math.sqrt(totals[k]*totals[l]))
                    throw new AssertionError("proportional channels "+l+","+k);
            }
        } finally {codec.release(); ex.release();}
        System.exit(0);
    }
}
