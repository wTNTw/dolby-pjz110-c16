import android.media.*;
public class SpatialSilence {
 public static void main(String[] args) throws Exception{
  int mask=Integer.decode(args[0]), n=Integer.bitCount(mask), rate=48000;
  boolean game=args.length>1 && "game".equals(args[1]);
  AudioAttributes aa=new AudioAttributes.Builder().setUsage(game ? AudioAttributes.USAGE_GAME : AudioAttributes.USAGE_MEDIA).setContentType(game ? AudioAttributes.CONTENT_TYPE_SONIFICATION : AudioAttributes.CONTENT_TYPE_MOVIE).setSpatializationBehavior(AudioAttributes.SPATIALIZATION_BEHAVIOR_AUTO).build();
  AudioFormat af=new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(mask).build();
  int total=rate*5;
  short[] x=new short[total*n];
  AudioTrack t=new AudioTrack.Builder().setAudioAttributes(aa).setAudioFormat(af).setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(Math.max(n*9600,AudioTrack.getMinBufferSize(rate,mask,2))).build();
  System.out.println("ch="+t.getChannelCount()+" mask="+Integer.toHexString(mask)+" hz="+t.getSampleRate());
  t.play();
  int done=t.write(x,0,x.length,AudioTrack.WRITE_BLOCKING);
  for(int j=0;j<200 && t.getPlaybackHeadPosition()<total;j++) Thread.sleep(10);
  int pos=t.getPlaybackHeadPosition();int under=t.getUnderrunCount();t.stop();t.release();
  System.out.println("frames="+pos+"/"+total+" underruns="+under);
  if(done==x.length && pos>=total-256)System.out.println("PLAY_DONE");
  System.out.flush(); System.exit(0);
 }
}
