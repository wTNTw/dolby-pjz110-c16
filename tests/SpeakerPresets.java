// Run only with SpeakerSilence active, scene automation off, and no other playback.
public class SpeakerPresets {
    static void requireSpeaker() throws Exception {
        String status=java.nio.file.Files.readString(java.nio.file.Path.of("/data/adb/spk-eq/status.json"));
        if (!status.contains("\"routeType\": 2,") || !status.contains("\"dolbySceneAuto\": false"))
            throw new IllegalStateException("speaker and manual scenes required");
    }
    public static void main(String[] args) throws Exception {
        requireSpeaker();
        DynEqService.DolbyController d=new DynEqService.DolbyController();
        d.ensureInit(200);
        try {
            d.poll(true);
            if (!d.rawDapParamSupported || !d.completeRead || !d.powerMatches(true) || !d.hasControl() || d.gameDapEnabled)
                throw new IllegalStateException("requires active DAP and inactive GameDAP");
            DynEqService.DolbyScene original=d.captureCurrent();
            try {
                for(String name:new String[]{"spk_music","spk_movie","spk_dialog"}) {
                    requireSpeaker();
                    DynEqService.DolbyScene scene=DynEqService.DolbyScene.speakerPreset(name);
                    d.dapSetInt(d.DAP_PARAM_PROFILE,scene.profile);
                    d.awaitRead(()->d.profile==scene.profile);
                    DynEqService.DolbyScene before=d.captureCurrent();
                    try {
                        d.writeScene(scene);
                        Thread.sleep(500);
                        d.poll(true);
                        if (!d.matches(scene)) throw new AssertionError(name);
                        System.out.println(name+" verified SV="+d.svEnabled+" DE="+d.deAmount);
                    } finally {
                        d.writeScene(before);
                        System.out.println(name+" restored");
                    }
                }
            } finally {
                d.writeScene(original);
                System.out.println("original restored");
            }
        } finally {d.release();}
        System.exit(0);
    }
}
