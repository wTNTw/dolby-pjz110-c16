import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;

// Activate the media route without changing the user's volume or playing a sweep.
public class SpeakerSilence {
    public static void main(String[] args) throws Exception {
        android.os.Looper.prepare();
        Class<?> at=Class.forName("android.app.ActivityThread");
        android.content.Context ctx=(android.content.Context)at.getMethod("getSystemContext").invoke(at.getMethod("systemMain").invoke(null));
        android.media.AudioManager am=ctx.getSystemService(android.media.AudioManager.class);
        AudioTrack t=new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(new AudioFormat.Builder().setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(19200).build();
        try {
            boolean selected=false;
            for (android.media.AudioDeviceInfo dev:am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS))
                if (dev.getType()==android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
                    selected=t.setPreferredDevice(dev);
                    break;
                }
            if (!selected) throw new IllegalStateException("speaker unavailable");
            t.play();
            short[] zeros=new short[1920];
            for(int i=0;i<(args.length>0 ? 1200 : 300);i++)if(t.write(zeros,0,zeros.length)<0)throw new IllegalStateException();
            if (t.getRoutedDevice()==null || t.getRoutedDevice().getType()!=android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
                throw new IllegalStateException("not routed to speaker");
            System.out.println("speaker underruns="+t.getUnderrunCount());
        } finally {t.release();}
        System.exit(0);
    }
}
