import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

// Activate the media route without changing the user's volume or playing a sweep.
public class Silence {
    public static void main(String[] args) {
        AudioTrack t=new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(19200).build();
        try {
            t.play();
            short[] zeros=new short[1920];
            for(int i=0;i<300;i++)if(t.write(zeros,0,zeros.length)<0)throw new IllegalStateException();
            System.out.println("underruns="+t.getUnderrunCount());
        } finally {t.release();}
        System.exit(0);
    }
}
