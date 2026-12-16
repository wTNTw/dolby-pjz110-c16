import android.media.AudioAttributes;
import android.media.MediaDataSource;
import android.media.MediaPlayer;
import android.os.Looper;
import java.nio.file.Files;
import java.nio.file.Paths;

// Muted MediaPlayer integration probe. Leave channel negotiation to Android.
public class AndroidPlayer {
    public static void main(String[] args) throws Exception {
        Looper.prepare();
        byte[] sample = Files.readAllBytes(Paths.get(args[0]));
        MediaPlayer player = new MediaPlayer();
        try {
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build());
            player.setDataSource(new MediaDataSource() {
                public long getSize() { return sample.length; }
                public int readAt(long pos, byte[] buf, int off, int size) {
                    if (pos >= sample.length) return -1;
                    int n = Math.min(size, sample.length - (int) pos);
                    System.arraycopy(sample, (int) pos, buf, off, n);
                    return n;
                }
                public void close() {}
            });
            player.setVolume(0, 0);
            player.prepare();
            player.setVolume(0, 0);
            boolean loop=args.length>1 && "loop".equals(args[1]);
            player.setLooping(loop);
            player.start();
            if(loop){
                int previous=0, advances=0;
                for(int i=0;i<12;i++){
                    Thread.sleep(500);
                    int position=player.getCurrentPosition();
                    if(position!=previous) advances++;
                    previous=position;
                }
                if(advances<8) throw new IllegalStateException("Loop stalled");
            } else Thread.sleep(12000);
            int ms = player.getCurrentPosition();
            System.out.println("position_ms=" + ms);
            if (!loop && ms < 10000) throw new IllegalStateException("Playback stalled");
        } finally {
            player.release();
        }
        System.exit(0);
    }
}
