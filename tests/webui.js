/**
 * Headless Chromium regression suite for module/webroot (v4.0.9).
 * Verifies:
 *  1. P0-2: hp_custom preserves hp_eq.conf on first render (no blank overwrite)
 *  2. P1-1: #btCodecModal opens via openModal, binds Best/AutoRestore/SmartAbr, closes on Escape
 *  3. P1-2: #dolbyBtSpatBanner appears on BT+Spatializer conflict & 1-tap disables spatializer
 *  4. P1-3 & P2-3: evalPresetNetDb matches DynEqService.java within 0.05 dB across all 6 presets (top/bot, 3 volumes)
 *  5. P1-4: #swDeesser toggle wired cleanly
 *  6. P1-6: App rule btMode renders and emits 7th column on update
 *  7. P2-1: musicBypassDap locks Dolby controls & does NOT falsely highlight hp_direct
 *  8. P2-9 & P3: #geqBoard .geq-col flex-basis >= 46px & parseEqText parses +Gain/PEQ/HPQ/LPQ
 */
'use strict';

const assert = require('assert');
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright-core');

const repoRoot = path.resolve(__dirname, '..');
const htmlUrl = require('url').pathToFileURL(path.join(repoRoot, 'module', 'webroot', 'index.html')).href;
const curvesPath = process.argv[2];

function makeBundle(overrides) {
  const base = {
    running: true,
    pids: '1234',
    masterOff: false,
    allDevices: false,
    modDir: '/data/adb/modules/spk_eq_master',
    engineConf: 'preset=k1_evo\ndrive=1\ndeesser=1\n',
    customConf: '',
    hpConf: '105:-2.3:0.70:PK\n3000:1.5:1.20:PK\n',
    customMbc: '',
    slots: [],
    appRules: [
      { pkg: 'com.game.demo', target: 'punch', frameMs: 0, label: '演示游戏', volPct: 60, mbcMode: '', btMode: 'lowlat', dapProfile: 0 }
    ],
    conflicts: [],
    dolbyStack: {
      mode: 'integrated', extConflict: false,
      ac4Mc: 1, ac4Ims: 0, ac4Tune: 2, hrir: 2, hrirLive: 2,
      atmosGame: 3, atmosGameLive: 3, spatState: 1,
      fixAc3: 1, fixSpat: 1, freezeOplus: 0,
      spatMonitor: true, ac4DecoderSpat: 1, ac4McLive: 1, ac4ImsLive: 0, ac4TuneLive: 2
    },
    logs: 'v4.0.9 ok',
    status: {
      dolbySceneAuto:true, dolbySplitHp:true, dolbyHpGroup:"bluetooth",
      version: 'v4.0.9',
      active: true,
      engineMode: 'auto',
      activeEngine: 'native_iir',
      nativeAvailable: true,
      nativeFused: false,
      preset: 'k1_evo',
      hpPreset: 'hp_custom',
      hpEqOn: true,
      drive: 1,
      vbass: 50,
      width: 60,
      mbc: true,
      deesser: true,
      mbcMode: 'standard',
      volAdapt: true,
      asym: true,
      hpfHz: 115,
      frameMs: 20,
      paDrive: 0,
      appAuto: true,
      notifyStatus: true,
      dolbySceneAuto: true,
      btAutoRestore: true,
      btSmartAbr: false,
      musicRecommend: false,
      musicKeepDolby: false,
      musicBypassDap: false,
      externalRoute: true,
      routeName: 'bt_a2dp',
      volume: 80,
      maxVolume: 160,
      rotation: 0,
      isLandscape: false,
      swapped: false,
      limEnabled: false,
      hpPreampDb: -1.5,
      btCodec: {
        deviceName: 'OPPO Enco Free4（丹拿版）',
        codec: 'LHDC V5',
        lhdcSafeMode: 'v5',
        codecType: 19,
        sampleRate: 192000,
        sampleRateMask: 0x20,
        bits: 24,
        bitsMask: 0x02,
        bitrateKbps: 1000,
        codecSpecific1: 32777,
        qualityMode: '自适应 ABR',
        linkHealth: 'good',
        selectable: [
          { name: 'LHDC V5', type: 19, srMask: 0x2a, bitsMask: 0x03 },
          { name: 'AAC', type: 1, srMask: 0x01, bitsMask: 0x01 }
        ]
      },
      dolby: {
        available: true,
        completeRead: true,
        dsOn: true,
        profile: 2,
        profileName: 'Music',
        activeScene: 'headphone',
        ieqPreset: 0,
        ieqAmount: 6,
        hvEnabled: true,
        svEnabled: false,
        beEnabled: false,
        vbEnabled: false,
        deEnabled: false,
        deAmount: 0,
        vlEnabled: false,
        vlAmount: 0,
        vqeAvailable: true, gameDapAvailable: true,
        gameDapEnabled: false,
        spatEnabled: true,
        atmosRenderer: false,
        trackerSetting: 1,
        headTrackerAvailable: false,
        btSpatializerConflict: true,
        geqEnabled: false,
        geqGains: new Array(20).fill(0)
      },
      pa: { status: 'standby_bypass', watchdogTripped: false }
    }
  };
  return Object.assign({}, base, overrides || {});
}

(async () => {
  const browser = await chromium.launch({
    executablePath: process.env.CHROME_BIN || '/usr/bin/google-chrome',
    headless: true,
    args: ['--disable-gpu']
  });
  try {
    const page = await browser.newPage({ viewport: { width: 412, height: 915 } });
    const errors = [];
    page.on('pageerror', e => errors.push(String(e)));

    const initialBundle = makeBundle();
    await page.addInitScript((bundleJson) => {
      window.__mockBundle = JSON.parse(bundleJson);
      window.__execLog = [];
      window.ksu = {
        exec: function (cmd, _opts, cbName) {
          window.__execLog.push(cmd);
          let out = 'OK done\n';
          const reply = cmd.includes('btcodec ') && window.__btReply;
          if (cmd.indexOf('echo SPKEQ_OK') >= 0) out = 'SPKEQ_OK\n';
          else if (cmd.indexOf('[ -x "$p" ]') >= 0) out = '/data/adb/modules/spk_eq_master/bin/spkeq\n';
          else if (cmd.includes('pose-check')) out = 'started\nPOSE PASS -0.06 -7.76 7.55 -0.06\n';
          else if (cmd.includes('route-check')) out = JSON.stringify(window.__route);
          else if (cmd.indexOf(' get') >= 0) out = JSON.stringify(window.__mockBundle);
          else if (cmd.indexOf('btcodec ') >= 0) out = 'OK_BTCODEC type=19 srMask=32 bitsMask=2\n';
          else if (cmd.indexOf('dolby ') >= 0) out = 'OK dolby\n';
          else if (cmd.indexOf('app-set ') >= 0) {
            const args = cmd.split('app-set ')[1].split('"');
            Object.assign(window.__mockBundle.appRules[0], {btMode: args[9], dapProfile: args[11] === "follow" ? -1 : Number(args[11])});
            out = 'OK com.game.demo=punch\n';
          }
          else if (cmd.indexOf('set ') >= 0) out = 'OK set\n';
          setTimeout(() => {
            if (typeof cbName === 'string' && typeof window[cbName] === 'function') {
              window[cbName](reply ? reply.code : 0, reply ? reply.out : out, reply ? reply.err : '');
            } else if (typeof cbName === 'function') {
              cbName(reply ? reply.code : 0, reply ? reply.out : out, reply ? reply.err : '');
            }
          }, reply ? reply.delay : 5);
        }
      };
    }, JSON.stringify(initialBundle));

    await page.goto(htmlUrl, { waitUntil: 'load' });
    await page.waitForFunction(() => {
      const el = document.getElementById('hpEqBadge');
      return el && el.textContent.includes('2 段');
    }, { timeout: 5000 });

    assert((await page.textContent('#ac4LiveHint')).includes('允许 7.1.4'));
    assert(await page.isChecked("#swDolbySplitHp"));
    await page.evaluate(() => document.getElementById('swDolbyPerBt').click());
    await page.waitForFunction(() => window.__execLog.some(c => c.includes('set dolby_per_bt 1')));
    assert((await page.textContent("#dolbyHpGroupHint")).includes("蓝牙"));
    for (const [route, tone, message] of [
      [{dap:'spatializer',spatThread:1,spat:1,renderer:'dolby'}, 'gold', '杜比全景声渲染'],
      [{dap:'missing',spatThread:1,gameProcessRecent:1}, 'warn', '无法归属'],
      [{dap:'attached',mixer:1,gameProcessRecent:1}, 'ok', 'GameDAP 5.1.2'],
      [{dap:'attached',mixer:1}, 'warn', '尚未确认']
    ]) {
      await page.evaluate(r=>{
        window.__route={game512:1,gameLayout:'5.1.2',...r};
        document.getElementById('btnRouteCheck').click();
      },route);
      await page.waitForFunction(([tone,message])=>{
        const el=document.getElementById('routeCheckResult');
        return el.classList.contains(tone) && el.textContent.includes(message);
      },[tone,message],{timeout:3000});
    }

    // 1. P0-2: Verify hp_custom kept its 2 PEQ bands (NOT wiped to 12-band flat)
    await page.click('#btnEditCustom');
    const hpCols = await page.locator('#peqRack .peq-col').count();
    assert.strictEqual(hpCols, 2, 'hp_custom must retain its 2 saved bands on first load');
    const band1Freq = await page.locator('#peqRack .peq-col').nth(0).locator('.in-freq').inputValue();
    assert.strictEqual(band1Freq, '105', 'band 1 freq must be 105 Hz');

    // 2. P2-9: Verify 12-band #geqBoard .geq-col flex-basis is 46px (not squished to 34px)
    await page.click('#wbTabs [data-tab="geq"]');
    const geqColBasis = await page.evaluate(() => {
      const col = document.querySelector('#geqBoard .geq-col');
      return col ? parseFloat(getComputedStyle(col).flexBasis) : 0;
    });
    assert(geqColBasis >= 46, `Expected #geqBoard .geq-col flex-basis >= 46px, got ${geqColBasis}`);

    // 3. P1-1: Verify BT Codec modal opens, wires all 3 controls, closes on Escape
    await page.click('#btCodecPill');
    const btHidden = await page.locator('#btCodecModal').evaluate(el => el.classList.contains('hidden'));
    assert.strictEqual(btHidden, false, '#btCodecModal must open');
    assert((await page.textContent('#btQualityHint')).includes('LHDC V5 安全模式已生效'));
    // Drive the existing button and toast; verify a real delay beyond the old 6 s timeout.
    async function codecReply(code, out, err, message, delay = 5) {
      await page.evaluate(reply => {
        window.__btReply = reply;
        document.getElementById('toast').textContent = '';
        document.getElementById('btnBtCodecBest').click();
      }, {code, out, err, delay});
      await page.waitForFunction(msg => document.getElementById('toast').textContent.includes(msg),
        message, {timeout: delay + 2500});
      assert.strictEqual(await page.locator('#toast').evaluate(el => el.classList.contains('err')), code !== 0);
      assert(!(await page.textContent('#toast')).includes('ERR_BTCODEC'));
    }
    await codecReply(0, 'OK_BTCODEC type=19 srMask=32 bitsMask=2 s1=32776', '', '已拉满', 6500);
    await codecReply(1, 'ERR_BTCODEC no_active_device', '', '未连接蓝牙音频设备');
    await codecReply(1, 'unrelated log', 'ERR_BTCODEC target_not_selectable', '拒绝了这组参数');
    await codecReply(1, 'ERR_BTCODEC unsupported_mask', '', '采样率或位深');
    await codecReply(1, 'ERR_BTCODEC bridge_failed rc=124', '', '回执超时');
    await codecReply(-99, '', 'timeout', '回执超时');
    await codecReply(1, 'OK_BTCODEC', 'ERR_BTCODEC limit_cleanup', '未能恢复');
    await codecReply(1, 'ERR_BTCODEC unknown_exception', '', '未能确认蓝牙编码');
    await page.evaluate(() => {
      delete window.__btReply;
      window.__mockBundle.status.btCodec.lhdcSafeMode = null;
      document.getElementById('btnRefresh').click();
    });
    await page.waitForFunction(() => !document.getElementById('btQualityHint').textContent.includes('安全模式'),
      null, {timeout: 4000});
    console.log('BT WebUI: delayed success, Chinese errors, late/invalid acknowledgements and LHDC state passed');
    const hasModalOpen = await page.evaluate(() => document.body.classList.contains('modal-open'));
    assert.strictEqual(hasModalOpen, true, 'body must have modal-open class');
    await page.evaluate(() => { window.__execLog = []; });
    await page.click('#btnBtCodecBest');
    await page.click('#swBtAutoRestore');
    await page.click('#swBtSmartAbr');
    await page.waitForTimeout(80);
    const btCmds = await page.evaluate(() => window.__execLog.slice());
    assert(btCmds.some(c => c.includes('btcodec best')), 'btnBtCodecBest must fire btcodec best');
    assert(btCmds.some(c => c.includes('set bt_auto_restore 0')), 'swBtAutoRestore must fire set bt_auto_restore 0');
    assert(btCmds.some(c => c.includes('set bt_smart_abr 1')), 'swBtSmartAbr must fire set bt_smart_abr 1');
    await page.keyboard.press('Escape');
    const btClosed = await page.locator('#btCodecModal').evaluate(el => el.classList.contains('hidden'));
    assert.strictEqual(btClosed, true, 'Escape must close #btCodecModal');
    const modalCleared = await page.evaluate(() => !document.body.classList.contains('modal-open'));
    assert.strictEqual(modalCleared, true, 'closing #btCodecModal must clear modal-open');

    assert((await page.textContent('#stackHrirDesc')).includes('SADIE II D2'));
    assert((await page.textContent('#stackHrirHint')).includes('当前映射'));
    assert.strictEqual(await page.locator('#btnReloadHrir').isDisabled(), false);
    await page.evaluate(()=>document.getElementById('btnReloadHrir').click());
    await page.waitForTimeout(150);
    assert(await page.evaluate(()=>window.__execLog.some(c=>c.includes('dolby-stack set hrir_reload 1'))));
    assert.strictEqual(await page.locator('#swTracker').isDisabled(), false);
    assert.strictEqual(await page.locator('#btnRecenterSpat').isDisabled(), true);
    await page.evaluate(() => document.getElementById('btnPoseCheck').click());
    await page.waitForFunction(() => document.getElementById('poseResult').textContent.includes('-7.76'));
    assert.strictEqual(await page.locator('#btnPoseCheck').isDisabled(), false);
    await page.evaluate(() => document.getElementById('swDolbyVqe').click());
    await page.waitForFunction(() => window.__execLog.some(c => c.includes('dolby vqe_on 1')));
    await page.evaluate(() => document.getElementById('swDolbyPodcast').click());
    await page.waitForFunction(() => window.__execLog.some(c => c.includes('dolby podcast_mode 1')));
    await page.evaluate(() => document.getElementById('swTracker').click());
    await page.waitForTimeout(120);
    assert(await page.evaluate(() => window.__execLog.some(c => c.includes('dolby head_tracking 1'))));
    // 4. P1-2: Verify BT Spatializer conflict banner is visible and 1-tap works
    const spatBannerVisible = await page.locator('#dolbyBtSpatBanner').evaluate(el => !el.classList.contains('hidden'));
    assert.strictEqual(spatBannerVisible, true, '#dolbyBtSpatBanner must be visible when btSpatializerConflict=true');
    await page.evaluate(() => { window.__execLog = []; });
    await page.click('#btnDisableSpatForDap');
    await page.waitForTimeout(80);
    const spatCmds = await page.evaluate(() => window.__execLog.slice());
    assert(spatCmds.some(c => c.includes('dolby spatializer_on 0')), '1-tap disable must fire dolby spatializer_on 0');

    // 5. P1-4: Verify independent #swDeesser toggle fires set deesser 0
    await page.evaluate(() => { window.__execLog = []; });
    await page.click('#swDeesser');
    await page.waitForTimeout(80);
    const deCmds = await page.evaluate(() => window.__execLog.slice());
    assert(deCmds.some(c => c.includes('set deesser 0')), '#swDeesser must fire set deesser 0');

    // 6. P1-6: Verify per-app btMode select renders and emits 7th column
    await page.evaluate(() => { window.__execLog = []; });
    const appDap = page.locator('#appRuleList .app-rule-row select[aria-label="杜比情景"]');
    assert.strictEqual(await appDap.inputValue(),'0');
    const appBtVal = await page.locator('#appRuleList .app-rule-row select').last().inputValue();
    assert.strictEqual(appBtVal, 'lowlat', 'app rule btMode select must show lowlat');
    await page.locator('#appRuleList .app-rule-row select').last().selectOption('hires');
    await page.waitForTimeout(80);
    const appCmds = await page.evaluate(() => window.__execLog.slice());
    assert(appCmds.some(c => c.includes('app-set "com.game.demo"') && c.includes('"hires"')), 'app-set must pass 7th btMode arg');

    assert(appCmds.some(c=>c.includes('"hires" "0"')));
    await appDap.selectOption('7');
    await page.waitForTimeout(100);
    assert(await page.evaluate(()=>window.__execLog.some(c=>c.includes('app-set ') && c.includes('"hires" "7"'))));
    // 7. P2-1: Verify musicDolbyManaged (spatial) locks Dolby + Spatializer & renders segMusicHpMode
    const lockedBundle = makeBundle();
    lockedBundle.status.musicRecommend = true;
    lockedBundle.status.musicKeepDolby = false;
    lockedBundle.status.musicHpMode = 'spatial';
    lockedBundle.status.musicDolbyManaged = true;
    lockedBundle.status.musicBypassDap = false;
    lockedBundle.status.dolby.dsOn = true;
    lockedBundle.status.dolby.hvEnabled = true;
    lockedBundle.status.dolby.spatEnabled = false;
    lockedBundle.status.dolby.btSpatializerConflict = false;
    await page.evaluate((b) => { window.__mockBundle = b; }, lockedBundle);
    await page.click('details.fold > summary');
    await page.click('#btnRefresh');
    await page.waitForTimeout(120);
    assert.strictEqual(await page.locator('#btnReloadHrir').isDisabled(), true);
    assert.strictEqual(await page.locator('#swTracker').isDisabled(), true);
    const lockState = await page.evaluate(() => ({
      bannerShown: !document.getElementById('dolbyMusicLockBanner').classList.contains('hidden'),
      swDisabled: document.getElementById('swDolbyOn').disabled,
      spatDisabled: document.getElementById('swDolbySpat').disabled,
      resetDisabled: document.getElementById('btnDolbyReset').disabled,
      bodyLocked: document.getElementById('dolbyBody').classList.contains('locked'),
      hpDirectActive: document.querySelector('#segDolbyHpPreset [data-val="hp_direct"]').classList.contains('active'),
      segSpatialActive: document.querySelector('#segMusicHpMode [data-val="spatial"]').classList.contains('active')
    }));
    assert.deepStrictEqual(lockState, {
      bannerShown: true, swDisabled: true, spatDisabled: true, resetDisabled: true, bodyLocked: true, hpDirectActive: false, segSpatialActive: true
    }, 'musicDolbyManaged must lock Dolby & Spatializer UI and highlight spatial mode');

    assert(await page.locator('#dolbySpeakerQuick').evaluate(el => el.hidden));
    const gaming = JSON.parse(JSON.stringify(lockedBundle));
    Object.assign(gaming.status, {musicHpMode:'direct', routeName:'bt_a2dp'});
    Object.assign(gaming.status.dolby, {gamePriority:true, spatEnabled:false});
    await page.evaluate(b => { window.__mockBundle=b; },gaming);
    await page.click('#btnRefresh');
    await page.waitForFunction(() => document.getElementById('dolbyMusicLockMsg').textContent.includes('游戏优先'));
    assert((await page.textContent('#gameRouteHint')).includes('游戏优先'));
    assert(await page.locator('#btnGameRoute').isDisabled());
    Object.assign(lockedBundle.status, {externalRoute:false, routeType:2, routeName:'speaker',
      musicRecommend:false,musicDolbyManaged:false,musicBypassDap:false,speakerDapGuard:true,speakerWidthPaused:true});
    lockedBundle.status.dolby.activeScene='speaker';
    await page.evaluate(b => { window.__mockBundle=b; },lockedBundle);
    await page.click('#btnRefresh');
    await page.waitForTimeout(150);
    assert(!await page.locator('#dolbySpeakerQuick').evaluate(el => el.hidden));
    assert(await page.locator('#swSpeakerGuard').isChecked());
    assert((await page.locator('#speakerGuardHint').textContent()).includes('立体声拓宽'));
    await page.evaluate(() => document.querySelector('#segSpeakerPreset [data-val="spk_movie"]').click());
    await page.waitForTimeout(120);
    assert(await page.evaluate(() => window.__execLog.some(c => c.includes('dolby scene_preset spk_movie'))));
    // 8. P3: parseEqText accepts +Gain and PEQ/HPQ/LPQ aliases
    const parsed = await page.evaluate(() => window.__spkeqTest.parseEqText(
      'Filter 1: ON PEQ Fc 188 Hz Gain +5.6 dB Q 1.35\nFilter 2: ON HPQ Fc 90 Hz\nFilter 3: ON LPQ Fc 14000 Hz'
    ));
    assert.strictEqual(parsed.length, 3);
    assert.strictEqual(parsed[0].t, 'PK');
    assert.strictEqual(parsed[0].g, 5.6);
    assert.strictEqual(parsed[1].t, 'HP');
    assert.strictEqual(parsed[2].t, 'LP');

    // 9. P1-3 & P2-3: Compare JS evalPresetNetDb vs DynEqService.java exact curves
    if (curvesPath && fs.existsSync(curvesPath)) {
      const ref = JSON.parse(fs.readFileSync(curvesPath, 'utf8'));
      const maxErr = await page.evaluate((refData) => {
        let worst = 0;
        let worstInfo = '';
        for (const c of refData.cases) {
          const st = { volume: c.vol, maxVolume: 160, hpfHz: 115, volAdapt: true, externalRoute: false };
          for (let i = 0; i < refData.freqs.length; i++) {
            const f = refData.freqs[i];
            const jsTop = window.__spkeqTest.evalPresetNetDb(c.preset, f, 1, st);
            const jsBot = window.__spkeqTest.evalPresetNetDb(c.preset, f, 2, st);
            const eTop = Math.abs(jsTop - c.top[i]);
            const eBot = Math.abs(jsBot - c.bot[i]);
            if (eTop > worst) { worst = eTop; worstInfo = `${c.preset} v=${c.vol} f=${f} top: js=${jsTop.toFixed(3)} java=${c.top[i]}`; }
            if (eBot > worst) { worst = eBot; worstInfo = `${c.preset} v=${c.vol} f=${f} bot: js=${jsBot.toFixed(3)} java=${c.bot[i]}`; }
          }
        }
        return { worst, worstInfo };
      }, ref);
      assert(maxErr.worst < 0.05, `JS vs Java curve mismatch: ${maxErr.worst.toFixed(4)} dB (${maxErr.worstInfo})`);
      console.log(`WebUI JS vs Java curve parity across ${ref.cases.length * ref.freqs.length * 2} points: max diff ${maxErr.worst.toFixed(5)} dB`);
    }

    // 10. Visual layout & boot-reset regression checks
    const layoutMetrics = await page.evaluate(() => {
      document.getElementById('dolbyGeqBox').open = true;
      document.getElementById('dolbyStackBox').open = true;
      const optRow = document.querySelector('#dolbyStackBox .opt-row');
      const ac4Save = document.getElementById('ac4Save');
      const geqSlider = document.querySelector('#dolbyGeqRack input[type="range"].geq-slider');
      const arrControls = document.querySelector('#appRuleList .arr-controls.no-frame');
      const secSelects = arrControls ? Array.from(arrControls.querySelectorAll('select:not(.hidden)')).slice(1) : [];
      const secRects = secSelects.map(el => el.getBoundingClientRect());
      return {
        optRowDisplay: optRow ? getComputedStyle(optRow).display : '',
        ac4SaveDisplay: ac4Save ? getComputedStyle(ac4Save).display : '',
        geqSliderWidth: geqSlider ? parseFloat(getComputedStyle(geqSlider).width) : 0,
        secCount: secRects.length,
        secDistinctLefts: new Set(secRects.map(r => Math.round(r.left))).size,
        secDistinctTops: new Set(secRects.map(r => Math.round(r.top))).size
      };
    });
    assert.strictEqual(layoutMetrics.optRowDisplay, 'flex', '.opt-row must render as flex row');
    assert.strictEqual(layoutMetrics.ac4SaveDisplay, 'none', '#ac4Save[hidden] must stay hidden until an AC-4 track is scanned');
    assert(layoutMetrics.geqSliderWidth >= 100, `Dolby GEQ slider must keep 110px width, got ${layoutMetrics.geqSliderWidth}`);
    assert.strictEqual(layoutMetrics.secCount, 4, 'no-frame app rule must have 4 secondary selects');
    assert.strictEqual(layoutMetrics.secDistinctLefts, 2, 'no-frame app rule secondary selects must align in 2 columns');
    assert.strictEqual(layoutMetrics.secDistinctTops, 2, 'no-frame app rule secondary selects must align in 2 rows (no orphan row)');

    const blockedBundle = makeBundle();
    blockedBundle.dolbyStack.bootHealth = 'blocked';
    await page.evaluate((b) => { window.__mockBundle = b; window.__execLog = []; }, blockedBundle);
    await page.click('#btnRefresh');
    await page.waitForTimeout(120);
    assert.strictEqual(await page.locator('#bootProtectRow').evaluate(el => el.hidden), false, '#bootProtectRow must show when bootHealth=blocked');
    await page.evaluate(() => document.getElementById('btnBootReset').click());
    await page.waitForTimeout(120);
    assert(await page.evaluate(() => window.__execLog.some(c => c.includes('boot-reset'))), '#btnBootReset must invoke spkeq boot-reset');

    assert.strictEqual(errors.length, 0, 'Zero page errors expected, got: ' + errors.join('; '));
    console.log('WebUI headless Chromium regression tests passed');
  } finally {
    await browser.close();
  }
})().catch((err) => {
  console.error(err);
  process.exit(1);
});
