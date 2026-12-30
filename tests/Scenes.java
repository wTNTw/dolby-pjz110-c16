import java.util.Arrays;

// Host test for scene migration and exact restoration. No Android device required.
public class Scenes {
    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "--dump-curves".equals(args[0])) {
            dumpReferenceCurves();
            return;
        }
        DynEqService.PaController stock = new DynEqService.PaController();
        stock.tick(0, true, true, true);
        assert !stock.pathsChecked && !stock.everWritten && "stock".equals(stock.paStatus);
        DynEqService.FlowGuard guard = new DynEqService.FlowGuard();
        assert !guard.stalled("0000",0);
        assert !guard.stalled("0000",3100);
        assert guard.stalled("0000",3200);
        guard.attempted=true;
        assert !guard.stalled("0000",10000);
        assert !guard.stalled("0001",11000);
        guard.reattached();
        assert !guard.stalled("0000",11500);
        assert !guard.stalled("0000",16000);
        assert !guard.stalled("0001",17000);
        assert !guard.stalled(null,18000);
        assert !guard.stalled("0001",19000);
        String mix="{\"io\":37,\"spatThread\":0,\"mixer\":1}";
        assert DynEqService.FlowGuard.recoverable(mix);
        assert !DynEqService.FlowGuard.recoverable(mix.replace("37","0"));
        assert !DynEqService.FlowGuard.recoverable(mix.replace(":1}",":0}"));
        assert !DynEqService.FlowGuard.recoverable(mix.replace(":0,",":1,"));
        var dapPower = new DynEqService.DolbyController();
        dapPower.rawDapParamSupported=true;
        dapPower.completeRead=true;
        dapPower.dapParamEnabled=true;
        assert !dapPower.powerMatches(true) && !dapPower.powerMatches(false);
        dapPower.dapEngineEnabled=true;
        assert dapPower.powerMatches(true);
        DynEqService.BtCodecProbe.CapabilityBlock caps = new DynEqService.BtCodecProbe.CapabilityBlock();
        String head = "    mCodecsSelectableCapabilities:";
        String aac = "      {codecName:AAC,mCodecType:1,mCodecPriority:2001,mSampleRate:0x1(44100),mBitsPerSample:0x1(16)}";
        caps.accept("  === A2dpStateMachine for other ===");
        caps.accept(head);
        caps.accept(aac);
        assert caps.result().isEmpty();
        caps.accept("  === A2dpStateMachine for current (Active) ===");
        caps.accept(head);
        caps.accept(aac);
        caps.accept("      {codecName:LHDC V5,mCodecType:19,mCodecPriority:20001,mSampleRate:0x2a(48000|96000|192000),mBitsPerSample:0x3(16|24)}");
        caps.accept(aac);
        caps.accept("      {codecName:SBC,mCodecType:0,mCodecPriority:1001,mSampleRate:0x1(44100),mBitsPerSample:0x1(16)}");
        caps.accept("    StateMachine:");
        caps.accept(aac.replace("mCodecType:1", "mCodecType:4"));
        caps.accept("  === A2dpStateMachine for other ===");
        caps.accept(head);
        caps.accept(aac);
        var found = caps.result();
        assert found.size()==3 && found.get(0).type==19 && found.get(1).type==1 && found.get(2).type==0;
        assert found.get(0).srMask==42 && found.get(0).bitsMask==3;
        assert !DynEqService.speakerRoute(-1) && !DynEqService.speakerRoute(0)
                && !DynEqService.speakerRoute(8) && DynEqService.speakerRoute(2)
                && DynEqService.speakerRoute(24);
        var cfg=new DynEqService.EngineConfig();
        cfg.customMbc.add(new float[]{400,-28,2,5,70,8,0,1});
        String old=cfg.signature();
        cfg.customMbc.get(0)[6]=3;
        assert !old.equals(cfg.signature());
        for(int i=1;i<7;i++) cfg.customMbc.add(new float[]{400*(i+1),-28,2,5,70,8,0,1});
        var dsp=DynEqService.computeDsp(cfg,112,160,1);
        assert !dsp.canUseNative && dsp.mbcBands.size()==7;
        assert DynEqService.processingMs("off",dsp,40)==0;
        assert DynEqService.processingMs("compat_fft",dsp,40)==40;
        assert DynEqService.processingMs("native_iir",dsp,40)==1.5f;
        dsp.limEnabled=false;
        assert DynEqService.processingMs("native_iir",dsp,40)==0;
        cfg.customMbc.clear();
        cfg.preset="custom"; cfg.customIsPeq=true;
        for(int n:new int[]{16,32,64}){
            cfg.customFreq=new float[n]; cfg.customGain=new float[n];
            cfg.customType=new int[n]; cfg.customQ=new float[n];
            for(int i=0;i<n;i++){cfg.customFreq[i]=200+i*40;cfg.customGain[i]=-0.5f;cfg.customQ[i]=1.4f;}
            dsp=DynEqService.computeDsp(cfg,112,160,1);
            assert dsp.canUseNative==(n==16);
        }
        var game = new DynEqService.GamePriority();
        assert DynEqService.GamePriority.eligible(8,0,"direct",true);
        assert !DynEqService.GamePriority.eligible(8,3,"direct",true);
        assert !DynEqService.GamePriority.eligible(2,0,"direct",true);
        assert !DynEqService.GamePriority.eligible(8,0,"none",true);
        assert !DynEqService.GamePriority.eligible(8,0,"direct",false);
        assert DynEqService.GamePriority.candidate(2,0xc003f,48000);
        assert !DynEqService.GamePriority.candidate(2,3,48000);
        assert !DynEqService.GamePriority.candidate(2,0xc003f,96000);
        assert !DynEqService.GamePriority.candidate(3,0xc003f,48000);
        java.util.function.IntPredicate never = id -> { throw new AssertionError("unexpected dump"); };
        assert !game.update(true,0,100,never);
        assert !game.update(true,100,200,id -> false);
        assert !game.update(true,100,700,never);
        assert game.update(true,100,1900,id -> id == 100);
        assert game.update(true,100,6000,never);
        assert game.update(true,0,11999,never);
        assert !game.update(true,0,12000,never);
        assert game.update(true,103,13000,id -> true);
        assert game.update(true,104,14000,id -> id == 104);
        assert !game.update(false,104,15000,never);
        assert !game.update(true,0,16000,never);
        System.out.println("Game priority: eligibility, formats, confirmation, cooldown, re-entry, restore passed");
        var music=new DynEqService.EngineConfig();
        music.musicRecommend=true; music.hpEqOn=true; music.hpPreset="slot:s4";
        music.allDevices=true; music.limiterOverride=true; music.limiterEnabled=false;
        music.paDrive=3; music.bassTrim=4; music.balLand=2; music.customMbc.add(new float[8]);
        music.useMusicDefaults();
        assert "spatial".equals(music.effectiveMusicHpMode()) && music.musicDolbyManaged();
        assert music.bypassMusicDap(true) && !music.bypassMusicDap(false);
        assert music.volAdapt && music.asym && music.mbcEnabled;
        assert !music.appAuto && !music.hpEqOn && !music.allDevices && music.hpPreset.equals("slot:s4");
        assert music.bassTrim==0 && music.balLand==0 && music.paDrive==0 && music.width==0 && music.vbass==0;
        assert music.customMbc.isEmpty() && music.preset.equals("airy") && music.drive==0 && music.frameMs==20 && !music.deEsser;
        var rec=DynEqService.computeDsp(music,112,160,1);
        assert rec.canUseNative && rec.mbcBands.size()==5 && rec.limEnabled && !rec.deEsserEnabled;
        assert Math.abs(rec.effectiveHpfHz-119.8276f)<.01f && Math.abs(rec.limThresholdDb+4.0345f)<.01f;
        music.musicHpMode="direct";
        assert music.bypassMusicDap() && music.bypassMusicDap(false) && music.bypassMusicDap(true);
        music.forceOff=true;
        assert !music.bypassMusicDap() && !music.musicDolbyManaged();
        music.forceOff=false;
        music.musicHpMode=""; music.musicKeepDolby=true;
        assert "keep".equals(music.effectiveMusicHpMode()) && !music.musicDolbyManaged();
        music.musicKeepDolby=false; music.dolbySceneAuto=false;
        assert !music.musicDolbyManaged();
        var msp = DynEqService.DolbyScene.musicSpatialHeadphone();
        assert msp.on && msp.profile==2 && msp.hvOn && !msp.beOn && !msp.vbOn && !msp.vlOn && !msp.deOn && !msp.geqOn && !msp.gameDapOn && msp.vssd==4 && msp.gains!=null && msp.gains.length==20;

        // v4.0.9 BtCodecProbe bonded devices parser (ColorOS 17 format + bracketed names + UUID continuation lines)
        assert DynEqService.BtCodecProbe.isBondedHeader("Bonded devices:");
        assert DynEqService.BtCodecProbe.isBondedHeader("Bonded devices: 5");
        assert !DynEqService.BtCodecProbe.isBondedHeader("Other section:");
        java.util.Map<String, String[]> bonded = new java.util.HashMap<>();
        assert DynEqService.BtCodecProbe.parseBondedLine("    XX:XX:XX:XX:5C:DF(Public ) => XX:XX:XX:XX:5C:DF(Public ) [ DUAL ] [0x240404] [Pairing Algorithm BR/EDR: 2 LE: N/A] [ACL BR/EDR:Y LE:N] [ Encryption status(BR/EDR): EncryptionStatus{keySize=16, algorithm=1] LE: N/A] OPPO Enco Free4（丹拿版）", bonded);
        assert DynEqService.BtCodecProbe.parseBondedLine("    XX:XX:XX:XX:B1:A1(Public ) => XX:XX:XX:XX:B1:A1(Public ) [  LE  ] [0x001F00] [Pairing Algorithm BR/EDR: N/A LE: 3] [ACL BR/EDR:N LE:Y] [ Encryption status(BR/EDR): N/A LE: EncryptionStatus{keySize=16, algorithm=2]] HUAWEI Band 10-1A1", bonded);
        assert !DynEqService.BtCodecProbe.parseBondedLine("      [BR/EDR UUIDs]: 0000110b-0000-1000-8000-00805f9b34fb", bonded);
        assert DynEqService.BtCodecProbe.parseBondedLine("  11:22:33:44:55:66 [BR/EDR][ 0x00240404 ] My [Pro] Buds", bonded);
        assert "OPPO Enco Free4（丹拿版）".equals(bonded.get("5C:DF")[1]);
        assert "HUAWEI Band 10-1A1".equals(bonded.get("B1:A1")[1]);
        assert "My [Pro] Buds".equals(bonded.get("55:66")[1]);
        assert bonded.size() == 3;

        // v4.0.9 AppRule 7-column btMode & externalRoute anti-clipping preamp + RBJ shelf checks
        var rulesFile=java.nio.file.Files.createTempFile("dap", ".tsv");
        try {
            java.nio.file.Files.writeString(rulesFile,"com.old\tpunch\t0\tOld\t60\t\thires\ncom.new\tpunch\t0\t\t\t\t\t0\ncom.bad\tpunch\t0\t\t\t\t\t8\n");
            var rules=DynEqService.loadAppRulesFromFile(rulesFile.toString());
            assert rules.get("com.old").dapProfile==-1 && rules.get("com.old").btMode.equals("hires");
            assert rules.get("com.new").dapProfile==0 && rules.get("com.bad").dapProfile==-1;
        } finally { java.nio.file.Files.delete(rulesFile); }
        dapPower.updatePlaybackPackage("com.old");
        dapPower.appHeld=true;
        dapPower.updatePlaybackPackage("com.old");
        assert dapPower.appHeld;
        dapPower.updatePlaybackPackage("com.new");
        assert !dapPower.appHeld;
        var split=new DynEqService.DolbyController();
        var spoken=DynEqService.DolbyScene.defaultHeadphone();
        spoken.gains=new int[20]; spoken.gains[7]=33;
        spoken.tunePodcast(true);
        assert spoken.on && spoken.deAmt==4 && spoken.vlOn && spoken.vlOutTarget==-288 && !spoken.hvOn;
        spoken.tunePodcast(false);
        assert spoken.deAmt==6 && !spoken.svOn && spoken.gains[7]==33;
        spoken.podcastRestore=true;
        assert DynEqService.DolbyScene.decode(spoken.encode()).podcastRestore;
        var base=DynEqService.DolbyScene.defaultHeadphone();
        var bt=DynEqService.DolbyScene.musicSpatialHeadphone();
        split.storeHp(base,null,bt);
        split.hpGroup=split.headphoneGroup(true,"bt_a2dp");
        assert split.hpValue(0)==base && split.hpValue(2)==bt;
        split.storeHp(bt,base,null);
        split.hpGroup=split.headphoneGroup(true,"usb_headset");
        assert split.hpValue(0)==base && split.hpValue(1)==null;
        split.storeHp(base,null,null);
        split.hpGroup=split.headphoneGroup(true,"ble_headset");
        assert split.hpValue(0)==bt && split.hpValue(1)==base && split.hpValue(2)==null;
        split.hpGroup=split.btGroup("aa:00:00:00:00:01");
        assert split.hpValue(0)==bt;
        split.storeHp(spoken,null,base);
        split.hpGroup=split.btGroup("aa:00:00:00:00:02");
        assert split.hpValue(0)==bt && split.hpValue(1)==base;
        split.hpGroup=split.btGroup("AA:00:00:00:00:01");
        assert split.hpValue(0)==spoken && split.hpValue(2)==base;
        assert split.btGroup("02:00:00:00:00:00").equals("bluetooth");
        assert split.btGroup(null).equals("bluetooth");
        split.hpGroup=split.headphoneGroup(false,"bt_a2dp");
        assert split.hpValue(0)==base && split.hpValue(2)==bt;
        assert split.headphoneGroup(true,"wired_headphones").equals("wired");
        assert split.headphoneGroup(true,"bt_sco").isEmpty();
        var ruleLo = new DynEqService.AppRule("com.game.test", "punch", 0, "Game", 60, "standard", "lowlat");
        var ruleBad = new DynEqService.AppRule("com.game.bad", "k1_evo", 0, "Bad", -1, "", "bogus");
        assert "lowlat".equals(ruleLo.btMode) && "".equals(ruleBad.btMode);

        var hpCfg = new DynEqService.EngineConfig();
        hpCfg.preset = "hp_custom"; hpCfg.customIsPeq = true;
        hpCfg.customFreq = new float[]{1000f}; hpCfg.customGain = new float[]{5.0f};
        hpCfg.customQ = new float[]{1.4f}; hpCfg.customType = new int[]{0};
        var hpBoost = DynEqService.computeDsp(hpCfg, 100, 160, 0, true);
        assert hpBoost.hpPreampDb <= -4.8f && Math.abs(hpBoost.inputGainDb - hpBoost.hpPreampDb) < 1e-5f;
        hpCfg.customGain = new float[]{-3.5f};
        var hpCut = DynEqService.computeDsp(hpCfg, 100, 160, 0, true);
        assert Math.abs(hpCut.hpPreampDb) < 1e-5f && Math.abs(hpCut.inputGainDb) < 1e-5f;

        double lsLow = DynEqService.rbjShelfDb(20.0, 200.0, 6.0, 0.707, false, false);
        double lsHigh = DynEqService.rbjShelfDb(10000.0, 200.0, 6.0, 0.707, false, false);
        double hsLow = DynEqService.rbjShelfDb(100.0, 8000.0, -4.0, 0.707, false, true);
        double hsHigh = DynEqService.rbjShelfDb(20000.0, 8000.0, -4.0, 0.707, false, true);
        assert Math.abs(lsLow - 6.0) < 0.25 && Math.abs(lsHigh) < 0.05;
        assert Math.abs(hsLow) < 0.05 && Math.abs(hsHigh + 4.0) < 0.35;

        // v4.0.9 headphone & speaker notification formatting (spatializer + active features)
        DynEqService.DolbyController nd = new DynEqService.DolbyController();
        nd.available = true; nd.dsOn = true; nd.profile = 2; nd.hvEnabled = true; nd.spatEnabled = true;
        DynEqService.BtCodecProbe nbt = new DynEqService.BtCodecProbe();
        nbt.deviceName = "OPPO Enco Free4（丹拿版）"; nbt.codec = "LHDC V5"; nbt.sampleRate = 192000;
        var ncfg = new DynEqService.EngineConfig();
        ncfg.musicRecommend = true; ncfg.musicKeepDolby = true;
        String[] n1 = DynEqService.StatusNotifier.formatNotification(
                false, "MUSIC_DIRECT", "off", ncfg, ncfg, null, nd, nbt, 1, 8, 20, 160, 0);
        assert n1[0].equals("OPPO Enco Free4（丹拿版） · LHDC V5 192k");
        assert n1[1].contains("空间音频:待机") && n1[1].contains("杜比:音乐(空间优先)")
                && n1[1].contains("音乐推荐") && n1[1].contains("耳机环绕");
        assert n1[2].contains("\n已开启:") && n1[2].contains("音量 20/160");

        nd.atmosRenderer=true;
        String[] atmos = DynEqService.StatusNotifier.formatNotification(
                false, "MUSIC_DIRECT", "off", ncfg, ncfg, null, nd, nbt, 2, 8, 20, 160, 0);
        assert atmos[1].contains("杜比全景声:生效中") && !atmos[1].contains("空间音频");
        nd.atmosRenderer=false;
        ncfg.musicKeepDolby = false; ncfg.musicHpMode = "spatial"; nd.spatEnabled = false;
        String[] n1s = DynEqService.StatusNotifier.formatNotification(
                false, "MUSIC_DIRECT", "off", ncfg, ncfg, null, nd, nbt, 0, 8, 20, 160, 0);
        assert n1s[1].contains("空间音频:关") && n1s[1].contains("杜比:音乐")
                && n1s[1].contains("音乐推荐(虚拟环绕)") && n1s[1].contains("耳机环绕");

        nd.spatEnabled = false; nd.geqEnabled = true; nd.gameDapEnabled = true;
        ncfg.musicRecommend = false; ncfg.hpEqOn = true;
        String[] n2 = DynEqService.StatusNotifier.formatNotification(
                true, "OK", "compat_fft", ncfg, hpCfg, hpBoost, nd, nbt, 0, 8, 80, 160, 0);
        assert n2[1].contains("空间音频:关") && n2[1].contains("杜比:音乐")
                && n2[1].contains("纯净EQ") && n2[1].contains("GameDAP") && n2[1].contains("20段GEQ");

        nd.spatEnabled = true; nd.headTrackerAvailable = true; nd.dsOn = false;
        String[] fixed = DynEqService.StatusNotifier.formatNotification(
                false,"ROUTE_OFF","off",ncfg,ncfg,null,nd,nbt,2,8,50,160,0);
        assert !fixed[1].contains("头追生效中") && !fixed[1].contains("原声直通");
        nd.headTrackingActive = true;
        String[] n3 = DynEqService.StatusNotifier.formatNotification(
                false, "ROUTE_OFF", "off", ncfg, ncfg, null, nd, nbt, 2, 8, 50, 160, 0);
        assert n3[1].contains("空间音频:头追生效中") && n3[1].contains("杜比:关");
        String legacy="1,2,0,0,5,0,7,0,1,0,0,0,5,0,0,4,0,0,-256,-256";
        DynEqService.DolbyScene sc=DynEqService.DolbyScene.decode(legacy);
        assert sc.gains==null && legacy.equals(sc.encode());
        assert DynEqService.DolbyScene.decode(legacy+",0")==null;
        assert DynEqService.DolbyScene.decode(legacy.replace("1,2,","1,8,"))==null;
        sc.gains=new int[20];
        sc.gains[0]=-576; sc.gains[1]=576; sc.gains[10]=1; sc.gains[19]=193;
        assert sc.encode().equals(DynEqService.DolbyScene.decode(sc.encode()).encode());
        DynEqService.DolbyController d=new DynEqService.DolbyController();
        d.available=d.rawDapParamSupported=d.completeRead=d.geqValid=true;
        d.geqGains=sc.gains.clone();
        DynEqService.DolbyScene speaker=d.captureCurrent();
        d.geqGains[0]=11;
        assert speaker.gains[0]==-576 && !d.matches(speaker);
        d.geqGains=speaker.gains.clone();
        assert d.matches(speaker);
        d.completeRead=false;
        assert !d.matches(speaker);
        for (String name:new String[]{"spk_music","spk_movie","spk_dialog"}) {
            DynEqService.DolbyScene sp=DynEqService.DolbyScene.speakerPreset(name);
            assert sp.on && !sp.hvOn && !sp.beOn && !sp.vbOn && !sp.gameDapOn;
            assert sp.gains==null && !sp.geqOn && sp.ieq==0 && !sp.vlOn;
            assert sp.svOn==name.equals("spk_movie") && sp.deOn!=name.equals("spk_music");
            assert sp.encode().equals(DynEqService.DolbyScene.decode(sp.encode()).encode());
        }
        DynEqService.EngineConfig nativeCfg=new DynEqService.EngineConfig();
        nativeCfg.vbass=50; nativeCfg.width=60; nativeCfg.mbcEnabled=true;
        d.dsOn=d.svEnabled=d.beEnabled=d.completeRead=true;
        assert d.guardSpeaker(nativeCfg)==nativeCfg;
        nativeCfg.speakerDapGuard=true;
        DynEqService.EngineConfig guarded=d.guardSpeaker(nativeCfg);
        assert guarded.width==0 && guarded.vbass==0 && guarded.mbcEnabled;
        assert guarded.hpfHz==nativeCfg.hpfHz && guarded.limiterThreshold==nativeCfg.limiterThreshold;
        assert nativeCfg.width==60 && nativeCfg.vbass==50;
        d.beEnabled=false;
        assert d.guardSpeaker(nativeCfg).vbass==50 && d.guardSpeaker(nativeCfg).width==0;
        d.activeScene="headphone";
        assert d.guardSpeaker(nativeCfg)==nativeCfg;
        d.activeScene="speaker"; d.dsOn=false;
        assert d.guardSpeaker(nativeCfg)==nativeCfg;
        DynEqService.DolbyController manual=new DynEqService.DolbyController();
        manual.available=manual.completeRead=manual.rawDapParamSupported=manual.geqValid=true;
        manual.dsOn=manual.dapEngineEnabled=manual.dapParamEnabled=true;
        manual.headphoneScene=DynEqService.DolbyScene.defaultHeadphone();
        manual.speakerScene=DynEqService.DolbyScene.speakerPreset("spk_movie");
        String savedHp=manual.headphoneScene.encode(), savedSp=manual.speakerScene.encode();
        manual.enterManual(true,false);
        manual.saveCurrentToActiveScene();
        assert savedHp.equals(manual.headphoneScene.encode()) && savedSp.equals(manual.speakerScene.encode());
        var baseline=manual.captureCurrent();
        manual.deEnabled=true;
        manual.selectOverlay(baseline,null);
        manual.rememberManualOverlay();
        manual.dsOn=manual.dapEngineEnabled=false;
        assert manual.sameOverlay(manual.manualApplied);
        manual.deAmount++;
        assert !manual.sameOverlay(manual.manualApplied);
        manual.deAmount--;
        manual.dapParamEnabled=false;
        assert !manual.sameOverlay(manual.manualApplied);
        manual.dsOn=manual.dapEngineEnabled=manual.dapParamEnabled=true;
        manual.enterManual(false,true);
        assert manual.preVoiceScene==baseline && manual.manualApplied.deOn && !manual.nightMode;
        manual.selectOverlay(null,baseline);
        manual.rememberManualOverlay();
        manual.enterManual(false,false);
        assert manual.preVoiceScene==null && manual.manualVoice==null && manual.nightMode;
        assert manual.manualNight==baseline && !manual.manualNight.deOn;
        manual.selectOverlay(null,null);
        manual.rememberManualOverlay();
        assert manual.manualNight==null && manual.manualApplied==null;

        // Regression tests for NaN clamp, NativeBackend backoff/FlowGuard, rawCustom external preamp,
        // resampleBandsForCompat field preservation, and Dolby syncRouteScene failure backoff/hpGroup rollback.
        assert DynEqService.clamp(Float.NaN, -3f, 3f) == -3f;
        assert DynEqService.clamp(Float.POSITIVE_INFINITY, -3f, 3f) == -3f;
        assert DynEqService.clamp(5f, -3f, 3f) == 3f;

        var nb = new DynEqService.NativeBackend();
        nb.cachedRegistered = true;
        nb.lastQueryMs = System.currentTimeMillis();
        var nbCfg = new DynEqService.EngineConfig();
        var nbDsp = DynEqService.computeDsp(nbCfg, 100, 160, 0);
        nb.recordFailure("first_err");
        assert nb.failStreak == 1 && !nb.canAttempt(nbCfg, nbDsp);
        nb.flow.attempted = true;
        nb.releaseEffectOnly();
        assert nb.flow.attempted;
        nb.release();
        assert !nb.flow.attempted;

        var rawExtCfg = new DynEqService.EngineConfig();
        rawExtCfg.preset = "hp_custom"; rawExtCfg.customIsPeq = false; rawExtCfg.smoothCustom = false;
        rawExtCfg.customFreq = new float[]{100f, 1000f, 8000f};
        rawExtCfg.customGain = new float[]{2.0f, 4.5f, -1.0f};
        var rawExtDsp = DynEqService.computeDsp(rawExtCfg, 100, 160, 0, true);
        assert rawExtDsp.rawStaircase && rawExtDsp.effectiveHpfHz == 0f;
        assert Math.abs(rawExtDsp.hpPreampDb + 4.5f) < 1e-4f && Math.abs(rawExtDsp.inputGainDb + 4.5f) < 1e-4f;

        var fullDsp = DynEqService.computeDsp(nbCfg, 120, 160, 0, false);
        fullDsp.hpPreampDb = -2.5f;
        var resampled = DynEqService.resampleBandsForCompat(fullDsp, 16);
        assert resampled.bandCount == 16 && resampled.bassCutDb == fullDsp.bassCutDb
                && resampled.deEsserEnabled == fullDsp.deEsserEnabled
                && resampled.hpPreampDb == fullDsp.hpPreampDb;

        // Dolby syncRouteScene backoff & hpGroup non-corruption when applyScene fails
        var failCtrl = new DynEqService.DolbyController();
        failCtrl.available = true;
        failCtrl.rawDapParamSupported = true;
        failCtrl.completeRead = true;
        failCtrl.sceneInitialized = true;
        failCtrl.speakerScene = DynEqService.DolbyScene.speakerPreset("spk_music");
        failCtrl.headphoneScene = DynEqService.DolbyScene.defaultHeadphone();
        failCtrl.activeScene = "speaker";
        failCtrl.hpGroup = "";
        // dax == null causes applyScene() to return false
        boolean r1 = failCtrl.syncRouteScene(false, "bt_a2dp", true, "none", "bluetooth");
        assert r1 && failCtrl.retryCount == 1 && failCtrl.retryAt > 0 && "".equals(failCtrl.hpGroup);
        // Immediate retry must be suppressed by backoff
        boolean r2 = failCtrl.syncRouteScene(false, "bt_a2dp", true, "none", "bluetooth");
        assert !r2 && failCtrl.retryCount == 1 && "".equals(failCtrl.hpGroup);

        // AppRule 8th column trailing whitespace trim
        var trimRules = java.nio.file.Files.createTempFile("dap-trim", ".tsv");
        try {
            java.nio.file.Files.writeString(trimRules, "com.trim\tpunch\t0\tTrim\t60\t\t\t 3 \n");
            var parsedTrim = DynEqService.loadAppRulesFromFile(trimRules.toString());
            assert parsedTrim.get("com.trim").dapProfile == 3;
        } finally { java.nio.file.Files.delete(trimRules); }

        System.out.println("Manual overlay isolation and route transitions passed");
        System.out.println("Speaker presets and reversible duplicate effect guard passed");
        System.out.println("Scene migration, snapshot copy, BT parser, preamp and RBJ shelf passed");
    }

    static void dumpReferenceCurves() {
        String[] presets = {"k1_evo", "bass", "balanced", "punch", "airy", "vocal"};
        int[] vols = {60, 110, 145};
        float[] testFreqs = {80f, 150f, 200f, 250f, 420f, 950f, 1800f, 3000f, 4550f, 6600f, 8800f, 12500f, 16000f};
        StringBuilder sb = new StringBuilder();
        sb.append("{\"freqs\":[");
        for (int i = 0; i < testFreqs.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(testFreqs[i]);
        }
        sb.append("],\"cases\":[");
        boolean first = true;
        for (String p : presets) {
            for (int v : vols) {
                DynEqService.EngineConfig cfg = new DynEqService.EngineConfig();
                cfg.preset = p;
                cfg.volAdapt = true;
                cfg.asym = true;
                cfg.hpfHz = 115f;
                DynEqService.ComputedDsp dsp = DynEqService.computeDsp(cfg, v, 160, 0, false);
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"preset\":\"").append(p).append("\",\"vol\":").append(v).append(",\"top\":[");
                for (int i = 0; i < testFreqs.length; i++) {
                    if (i > 0) sb.append(',');
                    double val = evalExactNet(cfg, dsp, testFreqs[i], 1);
                    sb.append(String.format(java.util.Locale.US, "%.4f", val));
                }
                sb.append("],\"bot\":[");
                for (int i = 0; i < testFreqs.length; i++) {
                    if (i > 0) sb.append(',');
                    double val = evalExactNet(cfg, dsp, testFreqs[i], 2);
                    sb.append(String.format(java.util.Locale.US, "%.4f", val));
                }
                sb.append("]}");
            }
        }
        sb.append("]}");
        System.out.println(sb.toString());
    }

    static double evalExactNet(DynEqService.EngineConfig cfg, DynEqService.ComputedDsp dsp, double f, int speakerMode) {
        double pre = Math.max(-24.0, Math.min(12.0, DynEqService.preEqPhysicalDb(f, speakerMode, dsp.effectiveHpfHz, cfg.preset)));
        double post = DynEqService.postEqPresetDb(f, cfg.preset) - DynEqService.bell(f, 250, dsp.bassCutDb, 1.8);
        boolean isK1 = "k1_evo".equals(cfg.preset);
        double adaptLoF = isK1 ? 185.0 : ("bass".equals(cfg.preset) ? 180.0 : 210.0);
        double adaptHiF = isK1 ? 8200.0 : 9000.0;
        double adaptCutLoF = isK1 ? 175.0 : ("bass".equals(cfg.preset) ? 170.0 : 200.0);
        double adaptCutHiF = isK1 ? 8000.0 : 9000.0;
        if (dsp.lowFactor > 0f) {
            post += dsp.lowFactor * (DynEqService.bell(f, adaptLoF, "bass".equals(cfg.preset) ? 2.2 : 2.5, 1.1)
                    + DynEqService.bell(f, adaptHiF, 1.4, 1.2));
        } else if (dsp.hiFactor > 0f) {
            post -= dsp.hiFactor * (DynEqService.bell(f, adaptCutLoF, "bass".equals(cfg.preset) ? 2.8 : 2.2, 1.1)
                    + DynEqService.bell(f, adaptCutHiF, 1.6, 1.35)
                    + DynEqService.bell(f, 3000.0, isK1 ? 1.4 : 1.1, 1.9));
        }
        post = Math.max(-18.0, Math.min(14.0, post));
        return pre + post;
    }
}
