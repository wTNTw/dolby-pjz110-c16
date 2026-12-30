/* ==========================================================================
 * 一加13 全场景杜比 + 扬声器精校 v4.1 — MOONDROP 风格中性灰声学调音台
 * ========================================================================== */
(function () {
  'use strict';

  var MOD_ID = 'spk_eq_master';
  var MAX_SLOTS = 16;
  var MAX_HISTORY = 30;
  var GAIN_MIN = -15, GAIN_MAX = 12;
  var GEQ_MIN = -12, GEQ_MAX = 12;
  var BIN_CANDIDATES = [
    '/data/adb/modules/' + MOD_ID + '/bin/spkeq',
    '/data/adb/modules_update/' + MOD_ID + '/bin/spkeq'
  ];

  var BUILTIN_PRESETS = [
    { id: 'k1_evo',   name: 'K1 进化版' },
    { id: 'bass',     name: '澎湃低音' },
    { id: 'balanced', name: '均衡自然' },
    { id: 'punch',    name: '高能饱满' },
    { id: 'airy', name: '轻盈原声' },
    { id: 'vocal',    name: '清澈人声' }
  ];

  var FILTER_TYPES = [
    { id: 'PK', label: '峰值滤波器',     short: '峰值',     svg: 'M1 9.5 C3.8 9.5 4.8 2.5 7 2.5 C9.2 2.5 10.2 9.5 13 9.5' },
    { id: 'LP', label: '低通滤波器',     short: '低通',     svg: 'M1 3.5 L6.5 3.5 C9.5 3.5 11.2 6 12.8 10' },
    { id: 'HP', label: '高通滤波器',     short: '高通',     svg: 'M1.2 10 C2.8 6 4.5 3.5 7.5 3.5 L13 3.5' },
    { id: 'LS', label: '低频搁架滤波器', short: '低频搁架', svg: 'M1 3.5 L4.2 3.5 C6.5 3.5 7.5 9 9.8 9 L13 9' },
    { id: 'HS', label: '高频搁架滤波器', short: '高频搁架', svg: 'M1 9 L4.2 9 C6.5 9 7.5 3.5 9.8 3.5 L13 3.5' }
  ];

  /* 一加13 (PJZ110) 官方 OplusAudioX 原厂电域 EQ Biquad 系数（48kHz，Q30/Q31 解码并归一通带增益）
   * 来源：/odm/etc/audio/audiox_param/SPK_MUSIC_lvl3.bin & SPK_COMMON_lvl3.bin（真机实测 MD5 一致） */
  var STOCK_BIQUADS = {
    music: {
      name: '原厂音乐',
      L: [
        [0.994189, -1.988377, 0.994189, -1.988323, 0.988432],
        [0.456854,  0.913708, 0.456854,  0.505771, 0.321644],
        [0.993470, -1.986941, 0.993470, -1.986886, 0.986995],
        [0.975442, -1.462000, 0.856385, -1.462000, 0.831827],
        [0.996885, -1.985541, 0.990625, -1.985541, 0.987509],
        [0.975980, -1.249050, 0.790444, -1.249050, 0.766424],
        [0.991664, -1.951689, 0.970242, -1.951689, 0.961906],
        [0.960400, -0.661589, 0.768415, -0.661589, 0.728815],
        [0.888817, -0.612838, 0.166214, -0.770037, 0.212230]
      ],
      R: [
        [0.994189, -1.988377, 0.994189, -1.988323, 0.988432],
        [0.456854,  0.913708, 0.456854,  0.505771, 0.321644],
        [0.993470, -1.986941, 0.993470, -1.986886, 0.986995],
        [0.982066, -1.824448, 0.920741, -1.824448, 0.902806],
        [0.978254, -1.600653, 0.872826, -1.600653, 0.851079],
        [0.996885, -1.985541, 0.990625, -1.985541, 0.987509],
        [0.975980, -1.249050, 0.790444, -1.249050, 0.766424],
        [0.992292, -1.956056, 0.972484, -1.956056, 0.964776],
        [0.960400, -0.661589, 0.768415, -0.661589, 0.728815],
        [0.888817, -0.612838, 0.166214, -0.770037, 0.212230]
      ]
    },
    common: {
      name: '原厂通用',
      L: [
        [0.992738, -1.985476, 0.992738, -1.985391, 0.985561],
        [0.456854,  0.913708, 0.456854,  0.505771, 0.321644],
        [0.975442, -1.462000, 0.856385, -1.462000, 0.831827],
        [0.975980, -1.249050, 0.790444, -1.249050, 0.766424],
        [0.973471, -0.666645, 0.768557, -0.666645, 0.742028],
        [0.993357, -1.953770, 0.970641, -1.953770, 0.963998],
        [0.854585, -0.577427, 0.156216, -0.783043, 0.216417]
      ],
      R: [
        [0.992738, -1.985476, 0.992738, -1.985391, 0.985561],
        [0.456854,  0.913708, 0.456854,  0.505771, 0.321644],
        [0.978254, -1.600653, 0.872826, -1.600653, 0.851079],
        [0.975980, -1.249050, 0.790444, -1.249050, 0.766424],
        [0.973471, -0.666645, 0.768557, -0.666645, 0.742028],
        [0.993858, -1.957985, 0.972855, -1.957985, 0.966713],
        [0.854585, -0.577427, 0.156216, -0.783043, 0.216417]
      ]
    }
  };

  var MOCK_APPS = [
    { p: 'com.netease.cloudmusic',   n: '网易云音乐',   s: false },
    { p: 'com.tencent.qqmusic',      n: 'QQ音乐',       s: false },
    { p: 'com.dragon.read',          n: '番茄免费小说', s: false },
    { p: 'tv.danmaku.bili',          n: '哔哩哔哩',     s: false },
    { p: 'com.ss.android.ugc.aweme', n: '抖音',         s: false },
    { p: 'com.tencent.tmgp.pubgmhd', n: '和平精英',     s: false },
    { p: 'com.heytap.music',         n: '音乐',         s: true }
  ];

  var GEQ_FREQS = [32, 64, 125, 190, 315, 500, 735, 1000, 2000, 4000, 8000, 16000];
  var GEQ_LABELS = ['32', '64', '125', '190', '315', '500', '735', '1k', '2k', '4k', '8k', '16k'];

  var PRESET_BLUEPRINTS = {
    k1_evo: [
      { f: 195,   g:  5.4, q: 1.10, t: 'PK', on: true },
      { f: 380,   g:  1.8, q: 1.15, t: 'PK', on: true },
      { f: 780,   g: -1.6, q: 1.60, t: 'PK', on: true },
      { f: 2150,  g:  2.0, q: 1.35, t: 'PK', on: true },
      { f: 3050,  g: -0.6, q: 2.10, t: 'PK', on: true },
      { f: 4600,  g:  1.6, q: 1.80, t: 'PK', on: true },
      { f: 8400,  g:  3.2, q: 1.50, t: 'PK', on: true },
      { f: 12800, g:  2.4, q: 0.76, t: 'HS', on: true }
    ],
    bass: [
      { f: 185,   g:  6.2, q: 0.95, t: 'PK', on: true },
      { f: 330,   g:  3.6, q: 1.05, t: 'PK', on: true },
      { f: 950,   g: -1.4, q: 1.40, t: 'PK', on: true },
      { f: 3200,  g: -1.8, q: 1.50, t: 'PK', on: true },
      { f: 9500,  g: -2.6, q: 0.76, t: 'HS', on: true }
    ],
    balanced: [
      { f: 210,   g:  4.2, q: 0.95, t: 'PK', on: true },
      { f: 420,   g:  2.2, q: 1.05, t: 'PK', on: true },
      { f: 950,   g: -0.8, q: 1.50, t: 'PK', on: true },
      { f: 3000,  g: -0.8, q: 2.00, t: 'PK', on: true },
      { f: 8800,  g:  1.4, q: 1.40, t: 'PK', on: true },
      { f: 12500, g:  1.6, q: 0.76, t: 'HS', on: true }
    ],
    punch: [
      { f: 190,   g:  6.0, q: 1.00, t: 'PK', on: true },
      { f: 340,   g:  2.6, q: 1.10, t: 'PK', on: true },
      { f: 1000,  g: -2.2, q: 1.20, t: 'PK', on: true },
      { f: 4800,  g:  2.4, q: 1.50, t: 'PK', on: true },
      { f: 8800,  g:  3.6, q: 1.40, t: 'PK', on: true },
      { f: 12500, g:  3.0, q: 0.76, t: 'HS', on: true }
    ],
    airy: [
      { f: 180, g: -2.8, q: 0.85, t: 'PK', on: true },
      { f: 330, g: -1.6, q: 1.05, t: 'PK', on: true },
      { f: 800, g: 0.5, q: 1.35, t: 'PK', on: true },
      { f: 2750, g: -0.7, q: 1.55, t: 'PK', on: true },
      { f: 5200, g: 0.7, q: 1.30, t: 'PK', on: true },
      { f: 9200, g: 1.1, q: 1.25, t: 'PK', on: true }
    ],
    vocal: [
      { f: 185,   g: -1.8, q: 1.05, t: 'PK', on: true },
      { f: 420,   g: -1.2, q: 1.25, t: 'PK', on: true },
      { f: 1700,  g:  2.6, q: 1.25, t: 'PK', on: true },
      { f: 2550,  g:  2.2, q: 1.45, t: 'PK', on: true },
      { f: 6500,  g: -2.8, q: 1.60, t: 'PK', on: true },
      { f: 11000, g: -3.0, q: 0.76, t: 'HS', on: true }
    ]
  };

  var state = {
    bin: null,
    bridgeName: null,
    bridgeForm: null,
    data: null,
    preset: 'k1_evo',
    hpPreset: 'hp_custom',
    hpConfText: '',
    benchScene: 'spk', // 'spk' = 外放调音台 | 'hp' = 耳机纯净 EQ 调音台
    benchSceneInited: false,
    abComparing: false,
    wbTab: 'peq',

    /* 对照曲线与图例显示 */
    refCurve: 'music',    // 'music' | 'common' | 'flat' | 'none'
    showRef: true,
    showRefBot: true,
    showBot: true,
    stackView: false,     // true = 显示原厂 + 当前音效串联总电域响应
    legendVisible: true,

    /* 自定义多槽位 */
    slots: [],
    previewSlotSeq: 0,
    legacyConf: '',
    nodes: [],
    selIdx: 0,
    loadedSlotKey: null,
    editingCustom: false,
    draggingIdx: -1,
    faderDragging: false,
    saveTimer: null,
    delSlotPendingId: null,
    delSlotTimer: null,

    /* 撤销 / 重做栈 */
    undoStack: [],
    redoStack: [],

    /* 滤波器浮动下拉菜单 */
    menuBandIdx: -1,

    /* 槽位弹窗 */
    slotModalMode: 'create',
    slotModalTargetId: null,
    slotModalTpl: 'flat',

    /* 应用专属音效 */
    appAuto: true,
    appRules: [],
    appsList: null,
    appsLoading: false,
    showSysApps: false,
    pickedApp: null,

    /* 硬件 PA 确认与轮询防抖 */
    paPendingTier: null,
    paConfirmTimer: null,
    pollTimer: null,
    holdPollUntil: 0,
    refreshInFlight: false,
    refreshPending: false,
    refreshPendingFull: false,
    pollCount: 0,
    actionSeq: 0,
    pageHidden: false,
    lastAppRulesSig: '',
    lastSlotGridSig: '',
    lastHpStripSig: '',
    lastCanvasSig: ''
  };

  function $(id) { return document.getElementById(id); }

  function filterMeta(id) {
    for (var i = 0; i < FILTER_TYPES.length; i++) {
      if (FILTER_TYPES[i].id === id) return FILTER_TYPES[i];
    }
    return FILTER_TYPES[0];
  }

  function makeFilterSvg(id) {
    var meta = filterMeta(id);
    var ns = 'http://www.w3.org/2000/svg';
    var svg = document.createElementNS(ns, 'svg');
    svg.setAttribute('viewBox', '0 0 14 12');
    svg.setAttribute('class', 'ft-ico');
    var path = document.createElementNS(ns, 'path');
    path.setAttribute('d', meta.svg);
    svg.appendChild(path);
    return svg;
  }

  function isSlotPreset(p) { return typeof p === 'string' && p.indexOf('slot:') === 0 && p.length > 5; }
  function isCustomPreset(p) { return p === 'custom' || p === 'hp_custom' || isSlotPreset(p); }
  function activeBenchPreset() { return state.benchScene === 'hp' ? state.hpPreset : state.preset; }
  function slotIdOf(p) { return isSlotPreset(p) ? p.slice(5) : null; }
  function findSlot(id) {
    for (var i = 0; i < state.slots.length; i++) {
      if (state.slots[i].id === id) return state.slots[i];
    }
    return null;
  }
  function getPresetLabel(p) {
    if (p === 'bypass') return '原厂直出';
    if (p === 'custom') return '经典自定义';
    if (p === 'hp_custom') return '耳机纯净 EQ';
    for (var i = 0; i < BUILTIN_PRESETS.length; i++) {
      if (BUILTIN_PRESETS[i].id === p) return BUILTIN_PRESETS[i].name;
    }
    if (isSlotPreset(p)) {
      var s = findSlot(slotIdOf(p));
      return s ? s.name : ('自定义 ' + slotIdOf(p));
    }
    return p || 'K1 进化版';
  }
  function frameLabel(fm) {
    if (fm === 10) return '低延迟';
    if (fm === 40) return '高解析';
    if (fm === 20) return '均衡';
    return '';
  }
  function mbcModeLabel(m) {
    if (m === 'night') return '夜间均衡';
    if (m === 'cinema') return '影院对白';
    if (m === 'standard') return '标准';
    return '';
  }
  function btModeLabel(m) {
    if (m === 'lowlat') return '低延迟蓝牙';
    if (m === 'hires') return '高音质蓝牙';
    return '';
  }
  function fmtBalance(val, isLand) {
    var n = Number(val || 0);
    if (Math.abs(n) < 0.05) return '居中';
    var side = isLand ? (n > 0 ? '左 +' : '右 +') : (n > 0 ? '上 +' : '下 +');
    return side + Math.abs(n).toFixed(1) + ' dB';
  }
  function avatarChar(label) {
    var s = String(label || '?').trim();
    if (!s) return '?';
    return String.fromCodePoint(s.codePointAt(0)).toUpperCase();
  }
  function showToast(msg, cls) {
    var el = $('toast');
    el.textContent = msg;
    el.className = 'toast' + (cls ? ' ' + cls : '');
    clearTimeout(el._t);
    el._t = setTimeout(function () { el.classList.add('hidden'); }, 3000);
  }

  /* ========================================================= 主题与参考曲线偏好（默认自动跟随系统明暗） */
  var _themeMode = 'auto';
  var _themeMql = (window.matchMedia ? window.matchMedia('(prefers-color-scheme: light)') : null);

  function resolveTheme(mode) {
    if (mode === 'light' || mode === 'dark') return mode;
    return (_themeMql && _themeMql.matches) ? 'light' : 'dark';
  }

  function applyTheme(mode, save) {
    _themeMode = (mode === 'light' || mode === 'dark') ? mode : 'auto';
    var effective = resolveTheme(_themeMode);
    document.documentElement.setAttribute('data-theme', effective);
    var btn = $('btnTheme');
    if (btn) {
      btn.textContent = _themeMode === 'auto' ? '◐' : (effective === 'dark' ? '☾' : '☀');
      btn.title = _themeMode === 'auto'
        ? ('跟随系统（当前：' + (effective === 'light' ? '浅色' : '深色') + '），点击切换')
        : ('已锁定' + (effective === 'light' ? '浅色' : '深色') + '主题，点击切换');
    }
    if (save !== false) {
      try { localStorage.setItem('spkeq_theme_mode', _themeMode); } catch (_) {}
    }
    _cssVarCacheTheme = '';
    _cssVarCache = null;
    drawCanvas(true);
  }

  function initPrefs() {
    var savedMode = null, savedRef = null, savedStack = null, savedLegend = null;
    try {
      savedMode = localStorage.getItem('spkeq_theme_mode');
      savedRef = localStorage.getItem('spkeq_ref_curve');
      savedStack = localStorage.getItem('spkeq_stack_view');
      savedLegend = localStorage.getItem('spkeq_legend_show');
    } catch (_) {}
    if (savedRef && ['music', 'common', 'flat', 'none'].indexOf(savedRef) >= 0) {
      state.refCurve = savedRef;
    }
    if (savedStack === '1') state.stackView = true;
    if (savedLegend === '0') state.legendVisible = false;
    $('selRefCurve').value = state.refCurve;
    applyTheme(savedMode || 'auto', false);
    if (_themeMql) {
      var onSysTheme = function () {
        if (_themeMode === 'auto') {
          document.documentElement.classList.add('theme-anim');
          applyTheme('auto', false);
        }
      };
      if (_themeMql.addEventListener) _themeMql.addEventListener('change', onSysTheme);
      else if (_themeMql.addListener) _themeMql.addListener(onSysTheme);
    }
  }

  /* ========================================================= 撤销 / 重做 */
  function cloneNodes(list) {
    return (list || []).map(function (n) {
      return { f: n.f, g: n.g, q: n.q, t: n.t || 'PK', on: n.on !== false };
    });
  }
  function resetHistory() {
    state.undoStack = [];
    state.redoStack = [];
    syncUndoButtons();
  }
  function pushHistory() {
    var snap = JSON.stringify(state.nodes);
    if (state.undoStack.length && state.undoStack[state.undoStack.length - 1] === snap) return;
    state.undoStack.push(snap);
    if (state.undoStack.length > MAX_HISTORY) state.undoStack.shift();
    state.redoStack = [];
    syncUndoButtons();
  }
  function doUndo() {
    if (!state.undoStack.length) return;
    state.redoStack.push(JSON.stringify(state.nodes));
    state.nodes = JSON.parse(state.undoStack.pop());
    if (state.selIdx >= state.nodes.length) state.selIdx = Math.max(0, state.nodes.length - 1);
    syncUndoButtons();
    renderWorkbench();
    drawCanvas();
    saveNodesNow();
  }
  function doRedo() {
    if (!state.redoStack.length) return;
    state.undoStack.push(JSON.stringify(state.nodes));
    state.nodes = JSON.parse(state.redoStack.pop());
    if (state.selIdx >= state.nodes.length) state.selIdx = Math.max(0, state.nodes.length - 1);
    syncUndoButtons();
    renderWorkbench();
    drawCanvas();
    saveNodesNow();
  }
  function syncUndoButtons() {
    $('btnUndo').disabled = state.undoStack.length === 0;
    $('btnRedo').disabled = state.redoStack.length === 0;
  }

  /* ========================================================= Root 桥接 */
  function findBridgeObj() {
    var names = ['ksu', 'KsuBridge', 'apatch', 'mmrl'];
    for (var i = 0; i < names.length; i++) {
      var o = window[names[i]];
      if (o && typeof o.exec === 'function') return { name: names[i], obj: o };
    }
    return null;
  }

  var cbSeq = 0;
  function rawExec(cmd, form, bridgeObj, timeoutMs) {
    return new Promise(function (resolve) {
      var settled = false;
      var cbName = null;
      function cleanupCb() {
        if (cbName) {
          try { delete window[cbName]; } catch (_) {}
          cbName = null;
        }
      }
      function finish(code, stdout, stderr) {
        if (settled) return;
        settled = true;
        cleanupCb();
        resolve({ code: Number(code || 0), stdout: String(stdout || ''), stderr: String(stderr || '') });
      }
      var timer = setTimeout(function () { finish(-99, '', 'timeout'); }, timeoutMs || 6000);
      function done(code, out, err) {
        clearTimeout(timer);
        if (typeof code === 'object' && code !== null) {
          finish(code.errno != null ? code.errno : code.code, code.stdout || code.out, code.stderr || code.err);
        } else {
          finish(code, out, err);
        }
      }
      try {
        if (form === 'name3-json') {
          cbName = '__spkeq_cb_' + (++cbSeq) + '_' + Date.now();
          window[cbName] = function (c, o, e) {
            done(c, o, e);
          };
          bridgeObj.exec(cmd, '{"cwd":"/"}', cbName);
        } else if (form === 'fn3-json') {
          bridgeObj.exec(cmd, '{"cwd":"/"}', done);
        } else if (form === 'fn2') {
          bridgeObj.exec(cmd, done);
        } else if (form === 'obj3') {
          bridgeObj.exec(cmd, { cwd: '/' }, done);
        } else {
          var r = bridgeObj.exec(cmd);
          if (r && typeof r.then === 'function') r.then(done, function (e) { done(-1, '', String(e)); });
          else if (typeof r === 'string') done(0, r, '');
        }
      } catch (e) {
        clearTimeout(timer);
        finish(-1, '', String(e));
      }
    });
  }

  async function initBridge() {
    var b = findBridgeObj();
    if (!b) {
      $('bridgeInfo').textContent = '预览模式（未检测到 KernelSU / APatch Root 桥接）';
      $('statusSub').textContent = '本地预览 · 可直接体验曲线与调音台';
      return false;
    }
    var probeCmd = 'for p in ' + BIN_CANDIDATES.join(' ') + '; do [ -x "$p" ] && echo "$p" && break; done';
    var combinedCmd = 'echo SPKEQ_OK; ' + probeCmd;
    // KernelSU always uses async name3-json; never fall through to blocking synchronous direct exec on ksu.
    var forms = (b.name === 'ksu')
      ? ['name3-json', 'name3-json']
      : ['name3-json', 'fn3-json', 'fn2', 'obj3', 'direct'];
    var probedBin = '';
    for (var i = 0; i < forms.length; i++) {
      var res = await rawExec(combinedCmd, forms[i], b.obj, b.name === 'ksu' ? 3000 : 5000);
      if (res.code === 0 && res.stdout.indexOf('SPKEQ_OK') >= 0) {
        state.bridgeName = b.name;
        state.bridgeForm = forms[i];
        var lines = res.stdout.trim().split('\n');
        for (var li = 1; li < lines.length; li++) {
          var cand = lines[li].trim();
          if (cand.indexOf('/') === 0) { probedBin = cand; break; }
        }
        break;
      }
    }
    if (!state.bridgeForm) {
      $('bridgeInfo').textContent = 'Root 桥接握手失败';
      return false;
    }
    if (probedBin) {
      state.bin = probedBin;
    } else {
      var pr = await execShell(probeCmd, 4000);
      var p = pr.stdout.trim().split('\n')[0];
      if (p) state.bin = p;
    }
    $('bridgeInfo').textContent = '已连接 ' + state.bridgeName + ' (' + state.bridgeForm + ')';
    return !!state.bin;
  }

  function execShell(cmd, timeoutMs) {
    var b = findBridgeObj();
    if (!b || !state.bridgeForm) return Promise.resolve({ code: -1, stdout: '', stderr: 'no bridge' });
    return rawExec(cmd, state.bridgeForm, b.obj, timeoutMs);
  }
  // Only random hex IDs and base64 bytes cross the bridge. No source paths or labels.
  window.saveAc4Copy = async function(blob, progress) {
    var id=Array.from(crypto.getRandomValues(new Uint8Array(12)), x=>x.toString(16).padStart(2,'0')).join('');
    var name='Dolby-AC4-'+id+'.mp4';
    if (!findBridgeObj()) {
      var url=URL.createObjectURL(blob), link=document.createElement('a');
      link.href=url; link.download=name;
      link.click();
      setTimeout(()=>URL.revokeObjectURL(url),60000);
      return '';
    }
    if (!state.bridgeForm) throw Error('请等待模块连接后重试');
    var tmp='/data/adb/spk-eq/.'+name+'.part', dest='/sdcard/Movies/'+name;
    async function write(cmd) {
      var r=await execShell(cmd,30000);
      if (r.code!==0 || r.stdout.trim()!=='AC4_OK') throw Error('无法写入，请检查存储空间和模块权限');
    }
    await write('umask 077; set -C; : > '+tmp+' && echo AC4_OK');
    try {
      var stride=32768;
      for (var pos=0;pos<blob.size;pos+=stride) {
        var data=new Uint8Array(await blob.slice(pos,pos+stride).arrayBuffer());
        var encoded=btoa(String.fromCharCode.apply(null,data));
        if (!/^[A-Za-z0-9+/]+=*$/.test(encoded)) throw Error('编码失败');
        await write("printf %s '"+encoded+"' | base64 -d >> "+tmp+" && echo AC4_OK");
        progress(Math.floor(99*(pos+data.length)/blob.size));
      }
      await write('[ "$(stat -c %s '+tmp+')" = '+blob.size+' ] && mkdir -p /sdcard/Movies && '+
        '(set -C; cat '+tmp+' > '+dest+') && cmp -s '+tmp+' '+dest+' && echo AC4_OK');
      return 'Movies/'+name;
    } finally {
      await execShell('rm -f '+tmp);
    }
  };
  function shQuote(s) {
    return "'" + String(s == null ? '' : s).replace(/'/g, "'\\''") + "'";
  }
  function shDQuote(s) {
    return '"' + String(s == null ? '' : s).replace(/[\r\n\0]/g, '').replace(/[\\"$`]/g, '\\$&') + '"';
  }
  function shArg(s) {
    var str = String(s == null ? '' : s);
    return /^[A-Za-z0-9._:=,/-]+$/.test(str) ? str : shQuote(str);
  }
  function spkeq(args, timeoutMs) {
    if (!state.bin) return Promise.resolve({ code: -1, stdout: '', stderr: 'preview' });
    return execShell('sh ' + shDQuote(state.bin) + ' ' + args, timeoutMs);
  }
  function toBase64(str) {
    var bytes = new TextEncoder().encode(str);
    var bin = '';
    for (var i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
    return btoa(bin);
  }

  /* ========================================================= Biquad 原厂参考曲线求值 */
  function evalBiquadChainDb(chain, f) {
    var w = 2 * Math.PI * f / 48000;
    var c1 = Math.cos(w), s1 = -Math.sin(w);
    var c2 = Math.cos(2 * w), s2 = -Math.sin(2 * w);
    var mag2 = 1.0;
    for (var i = 0; i < chain.length; i++) {
      var b = chain[i];
      var nr = b[0] + b[1] * c1 + b[2] * c2;
      var ni = b[1] * s1 + b[2] * s2;
      var dr = 1.0 + b[3] * c1 + b[4] * c2;
      var di = b[3] * s1 + b[4] * s2;
      var num = nr * nr + ni * ni;
      var den = dr * dr + di * di;
      mag2 *= num / Math.max(den, 1e-24);
    }
    return 10 * Math.log10(Math.max(mag2, 1e-18));
  }

  function evalStockDb(mode, f, which) {
    var entry = STOCK_BIQUADS[mode];
    if (!entry) return 0;
    if (which === 'top') return evalBiquadChainDb(entry.L, f);
    if (which === 'bot') return evalBiquadChainDb(entry.R, f);
    return 0.5 * (evalBiquadChainDb(entry.L, f) + evalBiquadChainDb(entry.R, f));
  }

  var stockGridCache = {};
  var DENSE_STEPS = 200;
  function getDenseFreqs() {
    if (!stockGridCache._f) {
      var arr = new Float64Array(DENSE_STEPS + 1);
      for (var i = 0; i <= DENSE_STEPS; i++) {
        arr[i] = Math.pow(10, LOG_MIN + (i / DENSE_STEPS) * (LOG_MAX - LOG_MIN));
      }
      stockGridCache._f = arr;
    }
    return stockGridCache._f;
  }
  function getStockDense(mode, which) {
    var key = mode + '_' + (which || 'avg');
    if (!stockGridCache[key]) {
      var fs = getDenseFreqs();
      var out = new Float64Array(fs.length);
      for (var i = 0; i < fs.length; i++) out[i] = evalStockDb(mode, fs[i], which);
      stockGridCache[key] = out;
    }
    return stockGridCache[key];
  }

  /* ========================================================= PEQ 数学求值（与 DynEqService / C++ RBJ 严格一致） */
  function rbjShelfDb(f, fc, gainDb, qOrS, isSlope, isHigh) {
    if (Math.abs(gainDb) < 0.005) return 0;
    var fs = 48000.0;
    var fClamped = Math.max(10, Math.min(fs * 0.465, fc));
    var gClamped = Math.max(-24, Math.min(18, gainDb));
    var A = Math.pow(10, gClamped / 40);
    var w0 = 2 * Math.PI * fClamped / fs;
    var cw = Math.cos(w0), sw = Math.sin(w0);
    var alpha;
    if (isSlope) {
      var S = Math.max(0.25, Math.min(2.5, qOrS));
      var inner = (A + 1 / A) * (1 / S - 1) + 2;
      alpha = (sw * 0.5) * Math.sqrt(Math.max(0.01, inner));
    } else {
      var q = Math.max(0.30, Math.min(4.0, qOrS));
      alpha = sw / (2 * q);
    }
    var twoSqrtAAlpha = 2 * Math.sqrt(A) * alpha;
    var b0, b1, b2, a0, a1, a2;
    if (isHigh) {
      b0 = A * ((A + 1) + (A - 1) * cw + twoSqrtAAlpha);
      b1 = -2 * A * ((A - 1) + (A + 1) * cw);
      b2 = A * ((A + 1) + (A - 1) * cw - twoSqrtAAlpha);
      a0 = (A + 1) - (A - 1) * cw + twoSqrtAAlpha;
      a1 = 2 * ((A - 1) - (A + 1) * cw);
      a2 = (A + 1) - (A - 1) * cw - twoSqrtAAlpha;
    } else {
      b0 = A * ((A + 1) - (A - 1) * cw + twoSqrtAAlpha);
      b1 = 2 * A * ((A - 1) - (A + 1) * cw);
      b2 = A * ((A + 1) - (A - 1) * cw - twoSqrtAAlpha);
      a0 = (A + 1) + (A - 1) * cw + twoSqrtAAlpha;
      a1 = -2 * ((A - 1) + (A + 1) * cw);
      a2 = (A + 1) + (A - 1) * cw - twoSqrtAAlpha;
    }
    var invA0 = 1 / a0;
    b0 *= invA0; b1 *= invA0; b2 *= invA0; a1 *= invA0; a2 *= invA0;
    var w = 2 * Math.PI * Math.max(1, Math.min(f, fs * 0.499)) / fs;
    var c1 = Math.cos(w), s1 = -Math.sin(w), c2 = Math.cos(2 * w), s2 = -Math.sin(2 * w);
    var nr = b0 + b1 * c1 + b2 * c2, ni = b1 * s1 + b2 * s2;
    var dr = 1 + a1 * c1 + a2 * c2, di = a1 * s1 + a2 * s2;
    var mag2 = (nr * nr + ni * ni) / Math.max(dr * dr + di * di, 1e-24);
    return 10 * Math.log10(Math.max(mag2, 1e-18));
  }

  function evalSingleNode(n, f) {
    if (n.on === false) return 0;
    var fs = Math.max(f, 1);
    var fc = Math.max(n.f, 15);
    var q = Math.max(0.3, n.q || 1.4);
    var t = n.t || 'PK';
    if (t === 'PK') {
      if (Math.abs(n.g) < 1e-4) return 0;
      var x = q * (fs / fc - fc / fs);
      return n.g / (1 + x * x);
    }
    if (t === 'LS') {
      if (Math.abs(n.g) < 1e-4) return 0;
      return rbjShelfDb(fs, fc, n.g, q, false, false);
    }
    if (t === 'HS') {
      if (Math.abs(n.g) < 1e-4) return 0;
      return rbjShelfDb(fs, fc, n.g, q, false, true);
    }
    if (t === 'HP') {
      var r = fc / fs, r4 = r * r; r4 *= r4;
      return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r4) + 1e-12));
    }
    if (t === 'LP') {
      var r2 = fs / fc, r4p = r2 * r2; r4p *= r4p;
      return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r4p) + 1e-12));
    }
    return 0;
  }

  function evalAllNodes(nodes, f) {
    var sum = 0;
    for (var i = 0; i < nodes.length; i++) sum += evalSingleNode(nodes[i], f);
    return Math.max(-24, Math.min(15, sum));
  }

  /* 支持解析：#OFF 禁用行 / 水月雨 APO / AutoEQ / 原生 freq:gain[:Q[:type]] */
  function parseEqText(txt) {
    var out = [];
    var lines = String(txt || '').split('\n');
    for (var i = 0; i < lines.length; i++) {
      var ln = lines[i].trim();
      if (!ln) continue;

      var isMutedLine = false;
      if (ln.indexOf('#OFF ') === 0 || ln.indexOf('#OFF\t') === 0) {
        isMutedLine = true;
        ln = ln.slice(5).trim();
      } else if (ln.charAt(0) === '#') {
        continue;
      }

      var m = ln.match(/Filter\s+\d+\s*:\s*(ON|OFF)\s+(PK|PEQ|LSC|LS|HSC|HS|HPQ|HP|LPQ|LP)\s+Fc\s+([\d.]+)\s*Hz(?:\s+Gain\s+([-+]?[\d.]+)\s*dB)?(?:\s+Q\s+([\d.]+))?/i);
      if (m) {
        var ty = m[2].toUpperCase();
        if (ty === 'PEQ') ty = 'PK';
        if (ty === 'LSC') ty = 'LS';
        if (ty === 'HSC') ty = 'HS';
        if (ty === 'HPQ') ty = 'HP';
        if (ty === 'LPQ') ty = 'LP';
        out.push({
          f: Math.max(20, Math.min(20000, Math.round(parseFloat(m[3])))),
          g: Math.max(GAIN_MIN, Math.min(GAIN_MAX, parseFloat(m[4] || '0'))),
          q: Math.max(0.3, Math.min(10, parseFloat(m[5] || '1.4'))),
          t: ty,
          on: !isMutedLine && m[1].toUpperCase() === 'ON'
        });
        continue;
      }

      var parts = ln.split(':');
      if (parts.length >= 2) {
        var f = parseFloat(parts[0].trim());
        var g = parseFloat(parts[1].trim());
        if (!isFinite(f) || !isFinite(g) || f < 15 || f > 24000) continue;
        var q = parts.length >= 3 && parts[2].trim() ? parseFloat(parts[2].trim()) : 1.4;
        var t = parts.length >= 4 && parts[3].trim() ? parts[3].trim().toUpperCase() : 'PK';
        if (['PK', 'LS', 'HS', 'HP', 'LP'].indexOf(t) < 0) t = 'PK';
        out.push({
          f: Math.max(20, Math.min(20000, Math.round(f))),
          g: Math.max(GAIN_MIN, Math.min(GAIN_MAX, g)),
          q: Math.max(0.3, Math.min(10, isFinite(q) ? q : 1.4)),
          t: t,
          on: !isMutedLine
        });
      }
    }
    return out.slice(0, 20);
  }

  function serializeNodesConf(nodes) {
    return nodes.map(function (n) {
      var prefix = (n.on === false) ? '#OFF ' : '';
      return prefix + Math.round(n.f) + ':' + Number(n.g).toFixed(1) + ':' + Number(n.q).toFixed(2) + ':' + (n.t || 'PK');
    }).join('\n') + '\n';
  }

  function serializeNodesApo(nodes) {
    return nodes.map(function (n, idx) {
      return 'Filter ' + (idx + 1) + ': ' + (n.on === false ? 'OFF ' : 'ON ')
        + (n.t || 'PK') + ' Fc ' + Math.round(n.f)
        + ' Hz Gain ' + Number(n.g).toFixed(1) + ' dB Q ' + Number(n.q).toFixed(2);
    }).join('\n');
  }

  function cloneBlueprint(name) {
    if (name === 'flat') return make12BandFlat();
    return cloneNodes(PRESET_BLUEPRINTS[name] || PRESET_BLUEPRINTS.k1_evo);
  }

  function make12BandFlat() {
    return GEQ_FREQS.map(function (f) { return { f: f, g: 0, q: 1.4, t: 'PK', on: true }; });
  }

  function fmtFreq(f) {
    if (f >= 1000) return (f / 1000).toFixed(f >= 10000 ? 1 : 2).replace(/\.?0+$/, '') + 'k';
    return Math.round(f) + '';
  }

  function freqStepFor(f) {
    if (f < 100) return 1;
    if (f < 500) return 5;
    if (f < 2000) return 10;
    if (f < 8000) return 50;
    return 100;
  }

  function loadNodesForPreset(presetKey, force) {
    if (!isCustomPreset(presetKey)) return;
    if (!force && state.loadedSlotKey === presetKey && state.nodes.length > 0) return;
    var raw = '';
    if (isSlotPreset(presetKey)) {
      var s = findSlot(slotIdOf(presetKey));
      raw = s ? (s.conf || '') : '';
    } else if (presetKey === 'hp_custom') {
      raw = state.hpConfText || '';
    } else {
      raw = state.legacyConf || '';
    }
    var parsed = parseEqText(raw);
    state.nodes = parsed.length ? parsed : make12BandFlat();
    state.selIdx = 0;
    state.loadedSlotKey = presetKey;
    resetHistory();
  }

  /* 与 DynEqService.computeDsp 严格一致的实时预设净频响求值（v3.3+ iMM-6 物理校准与 RBJ 搁架精确对齐） */
  function dspBell(f, fc, g, q) {
    var fs = Math.max(f, 1);
    var x = q * (fs / fc - fc / fs);
    return g / (1 + x * x);
  }
  function dspHighShelf(f, fc, g, slope) {
    return rbjShelfDb(f, fc, g, slope, true, true);
  }
  function dspHpf4(f, fc) {
    if (fc <= 1) return 0;
    if (f < 1) return -24;
    var r = fc / f, r8 = r * r; r8 *= r8; r8 *= r8;
    return Math.max(-24, 20 * Math.log10(1 / Math.sqrt(1 + r8) + 1e-12));
  }
  function dspPreEqDb(f, speakerMode, hpfFc) {
    var fc = (hpfFc > 1 && speakerMode === 1) ? (hpfFc + 10) : hpfFc;
    var g = dspHpf4(f, fc);
    if (speakerMode === 1) {
      return g + dspBell(f, 420, 2.8, 0.85) + dspBell(f, 1020, 1.5, 1.40)
        + dspBell(f, 3000, -2.2, 2.00) + dspBell(f, 4550, 3.4, 1.75)
        + dspBell(f, 6600, -1.5, 1.90) + dspBell(f, 10100, 3.0, 2.20);
    }
    if (speakerMode === 2) {
      return g + dspBell(f, 420, -2.6, 0.85) + dspBell(f, 1020, -2.5, 1.40)
        + dspBell(f, 3000, -4.8, 1.90) + dspBell(f, 4550, 2.8, 1.75)
        + dspBell(f, 6600, 3.4, 1.65) + dspBell(f, 10100, -2.8, 2.20)
        + dspHighShelf(f, 13200, 3.2, 1.05);
    }
    return g + dspBell(f, 3000, -3.5, 1.95) + dspBell(f, 4550, 3.1, 1.75)
      + dspBell(f, 6600, 1.0, 1.75);
  }
  function dspPostEqDb(f, preset) {
    if (preset === 'bass') {
      return dspBell(f, 185, 6.2, 0.95) + dspBell(f, 330, 3.6, 1.05) + dspBell(f, 950, -1.4, 1.40)
        + dspBell(f, 3200, -1.8, 1.50) + dspHighShelf(f, 9500, -2.6, 1.10);
    }
    if (preset === 'balanced') {
      return dspBell(f, 210, 4.2, 0.95) + dspBell(f, 420, 2.2, 1.05) + dspBell(f, 950, -0.8, 1.50)
        + dspBell(f, 3000, -0.8, 2.00) + dspBell(f, 8800, 1.4, 1.40)
        + dspHighShelf(f, 12500, 1.6, 1.15);
    }
    if (preset === 'punch') {
      return dspBell(f, 190, 6.0, 1.00) + dspBell(f, 340, 2.6, 1.10) + dspBell(f, 1000, -2.2, 1.20)
        + dspBell(f, 4800, 2.4, 1.50) + dspBell(f, 8800, 3.6, 1.40)
        + dspHighShelf(f, 12500, 3.0, 1.15);
    }
    if (preset === 'airy') {
      return dspBell(f, 180, -2.8, 0.85)
                        + dspBell(f, 330, -1.6, 1.05)
                        + dspBell(f, 800, 0.5, 1.35)
                        + dspBell(f, 2750, -0.7, 1.55)
                        + dspBell(f, 5200, 0.7, 1.30)
                        + dspBell(f, 9200, 1.1, 1.25);
    }
    if (preset === 'vocal') {
      return dspBell(f, 185, -1.8, 1.05) + dspBell(f, 420, -1.2, 1.25) + dspBell(f, 1700, 2.6, 1.25)
        + dspBell(f, 2550, 2.2, 1.45) + dspBell(f, 6500, -2.8, 1.60)
        + dspHighShelf(f, 11000, -3.0, 1.15);
    }
    return dspBell(f, 195, 5.4, 1.10) + dspBell(f, 380, 1.8, 1.15) + dspBell(f, 780, -1.6, 1.60)
      + dspBell(f, 2150, 2.0, 1.35) + dspBell(f, 3050, -0.6, 2.10) + dspBell(f, 4600, 1.6, 1.80)
      + dspBell(f, 8400, 3.2, 1.50) + dspHighShelf(f, 12800, 2.4, 1.20);
  }
  function evalPresetNetDb(preset, f, speakerMode, st) {
    var s = st || {};
    var maxVol = (s.maxVolume > 0) ? s.maxVolume : 160;
    var vol = (s.volume != null) ? s.volume : 110;
    var v160 = Math.max(0, Math.min(160, vol * 160 / maxVol));
    var baseHpf = (s.hpfHz != null) ? Number(s.hpfHz) : 115;
    if (preset === 'vocal' && baseHpf > 0 && baseHpf < 135) baseHpf = 135;
    else if (preset === 'bass' && baseHpf > 95) baseHpf = Math.max(95, baseHpf - 20);

    var isExt = !!s.externalRoute;
    var volAdapt = !isExt && (s.volAdapt !== false);
    var effHpf = isExt ? 0 : baseHpf, lowF = 0, hiF = 0;
    if (volAdapt) {
      if (v160 < 95) lowF = Math.max(0, Math.min(1, (95 - v160) / 65));
      else if (v160 > 102) {
        hiF = Math.max(0, Math.min(1, (v160 - 102) / 58));
        if (effHpf > 0) effHpf += (preset === 'bass' ? 38 : 28) * hiF;
      }
    }
    var pre = isExt ? 0 : Math.max(-24, Math.min(12, dspPreEqDb(f, speakerMode, effHpf)));
    var post = dspPostEqDb(f, preset);
    if (volAdapt && ['airy','vocal','balanced','bass','k1_evo','punch'].indexOf(preset) >= 0) {
      var limit = preset === 'airy' ? 1.5 : preset === 'vocal' ? 2 : preset === 'balanced' ? 5 : 6;
      post -= dspBell(f, 250, limit * Math.max(0, Math.min(1, (v160 - 72) / 48)), 1.8);
    }
    var isK1 = (preset === 'k1_evo');
    var adaptLoF = isK1 ? 185 : (preset === 'bass' ? 180 : 210);
    var adaptHiF = isK1 ? 8200 : 9000;
    var adaptCutLoF = isK1 ? 175 : (preset === 'bass' ? 170 : 200);
    var adaptCutHiF = isK1 ? 8000 : 9000;
    if (lowF > 0) {
      post += lowF * (dspBell(f, adaptLoF, preset === 'bass' ? 2.2 : 2.5, 1.1) + dspBell(f, adaptHiF, 1.4, 1.2));
    } else if (hiF > 0) {
      post -= hiF * (dspBell(f, adaptCutLoF, preset === 'bass' ? 2.8 : 2.2, 1.1)
        + dspBell(f, adaptCutHiF, 1.6, 1.35)
        + dspBell(f, 3000, isK1 ? 1.4 : 1.1, 1.9));
    }
    if (!isExt) {
      var bt = Number(s.bassTrim || 0), mt = Number(s.midTrim || 0), tt = Number(s.trebleTrim || 0);
      if (Math.abs(bt) > 0.01) post += dspBell(f, 190, bt, 1.05);
      if (Math.abs(mt) > 0.01) post += dspBell(f, 2200, mt, 0.85);
      if (Math.abs(tt) > 0.01) post += dspHighShelf(f, 6500, tt, 1.0);
    }
    post = Math.max(-18, Math.min(14, post));
    return pre + post;
  }
  function isCustomEditing() {
    return isCustomPreset(activeBenchPreset()) && state.editingCustom;
  }
  function evalCustomNetDb(nodes, f, speakerMode, st) {
    var s = st || {};
    var isExt = !!s.externalRoute || (state.benchScene === 'hp');
    if (isExt) {
      return Math.max(-18, Math.min(14, evalAllNodes(nodes, f)));
    }
    var maxVol = (s.maxVolume > 0) ? s.maxVolume : 160;
    var vol = (s.volume != null) ? s.volume : 110;
    var v160 = Math.max(0, Math.min(160, vol * 160 / maxVol));
    var effHpf = (s.hpfHz != null) ? Number(s.hpfHz) : 115;
    var volAdapt = (s.volAdapt !== false);
    var lowF = 0, hiF = 0;
    if (volAdapt) {
      if (v160 < 95) lowF = Math.max(0, Math.min(1, (95 - v160) / 65));
      else if (v160 > 102) {
        hiF = Math.max(0, Math.min(1, (v160 - 102) / 58));
        if (effHpf > 0) effHpf += 28 * hiF;
      }
    }
    var preRaw = isExt ? 0 : ((speakerMode === 0) ? dspHpf4(f, effHpf) : dspPreEqDb(f, speakerMode, effHpf));
    var pre = Math.max(-24, Math.min(12, preRaw));
    var post = evalAllNodes(nodes, f);
    if (lowF > 0) {
      post += lowF * (dspBell(f, 210, 2.5, 1.1) + dspBell(f, 9000, 1.4, 1.2));
    } else if (hiF > 0) {
      post -= hiF * (dspBell(f, 200, 2.2, 1.1) + dspBell(f, 9000, 1.6, 1.35) + dspBell(f, 3000, 1.1, 1.9));
    }
    var bt = Number(s.bassTrim || 0), mt = Number(s.midTrim || 0), tt = Number(s.trebleTrim || 0);
    if (Math.abs(bt) > 0.01) post += dspBell(f, 190, bt, 1.05);
    if (Math.abs(mt) > 0.01) post += dspBell(f, 2200, mt, 0.85);
    if (Math.abs(tt) > 0.01) post += dspHighShelf(f, 6500, tt, 1.0);
    post = Math.max(-18, Math.min(14, post));
    return pre + post;
  }

  /* ========================================================= Canvas 坐标与 MOONDROP 精密绘制 */
  var PAD = { l: 34, r: 14, t: 15, b: 22 };
  var F_MIN = 20, F_MAX = 20000;
  var LOG_MIN = Math.log10(F_MIN), LOG_MAX = Math.log10(F_MAX);

  function dbRange() {
    var isStock = (state.benchScene !== 'hp') && (state.refCurve === 'music' || state.refCurve === 'common');
    if (isStock && state.stackView) return { min: -20, max: 12, ticks: [-18, -12, -6, 0, 6, 12] };
    return { min: -16, max: 12, ticks: [-12, -6, 0, 6, 12] };
  }

  function canvasGeom() {
    var cv = $('eqCanvas');
    var w = cv.clientWidth || 320;
    var h = cv.clientHeight || 236;
    var rng = dbRange();
    return { cv: cv, w: w, h: h, pw: w - PAD.l - PAD.r, ph: h - PAD.t - PAD.b, min: rng.min, max: rng.max, ticks: rng.ticks };
  }
  function xOf(f, g) {
    var lf = Math.log10(Math.max(F_MIN, Math.min(F_MAX, f)));
    return PAD.l + g.pw * (lf - LOG_MIN) / (LOG_MAX - LOG_MIN);
  }
  function fOf(x, g) {
    var frac = Math.max(0, Math.min(1, (x - PAD.l) / g.pw));
    return Math.pow(10, LOG_MIN + frac * (LOG_MAX - LOG_MIN));
  }
  function yOf(db, g) {
    return PAD.t + g.ph * (g.max - db) / (g.max - g.min);
  }
  function dbOf(y, g) {
    var frac = Math.max(0, Math.min(1, (y - PAD.t) / g.ph));
    return g.max - frac * (g.max - g.min);
  }
  var _cssVarCacheTheme = '';
  var _cssVarCache = null;
  function cssVar(name) {
    var theme = document.documentElement.getAttribute('data-theme') || '';
    if (!_cssVarCache || _cssVarCacheTheme !== theme) {
      _cssVarCacheTheme = theme;
      _cssVarCache = Object.create(null);
      var cs = getComputedStyle(document.documentElement);
      var keys = [
        '--grid-major', '--grid-minor', '--grid-zero', '--text-3',
        '--curve-main', '--curve-main-fill', '--curve-main-fill-mid', '--curve-node-fill',
        '--curve-bot', '--curve-ref', '--curve-ref-bot', '--graph-bg', '--ink-inv'
      ];
      for (var i = 0; i < keys.length; i++) _cssVarCache[keys[i]] = cs.getPropertyValue(keys[i]).trim();
    }
    if (name in _cssVarCache) return _cssVarCache[name];
    var v = getComputedStyle(document.documentElement).getPropertyValue(name).trim();
    _cssVarCache[name] = v;
    return v;
  }

  var MINOR_TICKS = [30, 40, 60, 70, 80, 90, 300, 400, 600, 700, 800, 900, 3000, 4000, 6000, 7000, 8000, 9000];
  var MAJOR_TICKS = [
    [20, '20Hz'], [50, '50Hz'], [100, '100Hz'], [200, '200Hz'],
    [500, '500Hz'], [1000, '1kHz'], [2000, '2kHz'], [5000, '5kHz'],
    [10000, '10kHz'], [20000, '20kHz']
  ];

  function syncLegendUi() {
    var isHpBench = (state.benchScene === 'hp');
    var isEditing = isCustomEditing();
    var hasRef = isHpBench || state.refCurve !== 'none';
    var isStock = !isHpBench && (state.refCurve === 'music' || state.refCurve === 'common');
    var st = (state.data && state.data.status) || {};

    $('btnStackView').classList.toggle('hidden', !isStock);
    $('btnStackView').classList.toggle('active', isStock && state.stackView);
    $('btnLegendShow').classList.toggle('active', state.legendVisible);
    if ($('gtRefLabel')) $('gtRefLabel').classList.toggle('hidden', isHpBench);
    if ($('selRefCurve')) $('selRefCurve').classList.toggle('hidden', isHpBench);

    $('lgRefItem').classList.toggle('hidden', !hasRef);
    $('lgRefItem').classList.toggle('muted', !state.showRef);
    $('lgRefText').textContent = isStock ? '原厂上扬' : '平直 0dB';

    $('lgRefBotItem').classList.toggle('hidden', !isStock);
    $('lgRefBotItem').classList.toggle('muted', !state.showRefBot);

    var isExt = isHpBench || (!!st.externalRoute && !!st.allDevices);
    var showBotOption = !isEditing && !isExt && st.asym !== false;
    $('lgBotItem').classList.toggle('hidden', !showBotOption);
    $('lgBotItem').classList.toggle('muted', !state.showBot);

    if (isStock && state.stackView) {
      $('lgMainText').textContent = isEditing ? '叠加目标' : (showBotOption ? '叠加 (上扬)' : '叠加总响应');
    } else {
      $('lgMainText').textContent = isEditing ? (isHpBench ? '耳机纯净 EQ' : '目标 EQ') : (isExt ? '耳机纯净 EQ' : (showBotOption ? '上扬校准' : '当前音效'));
    }
    $('floatLegend').classList.toggle('hidden', !state.legendVisible);
  }

  function interpSample(xs, ys, f) {
    if (f <= xs[0]) return ys[0];
    var last = xs.length - 1;
    if (f >= xs[last]) return ys[last];
    var lo = 0, hi = last;
    while (hi - lo > 1) {
      var mid = (lo + hi) >> 1;
      if (xs[mid] <= f) lo = mid; else hi = mid;
    }
    var t = (Math.log(f) - Math.log(xs[lo])) / Math.max(1e-9, Math.log(xs[hi]) - Math.log(xs[lo]));
    return ys[lo] + (ys[hi] - ys[lo]) * t;
  }

  function computeCanvasSig(g) {
    var st = (state.data && state.data.status) || {};
    var isEd = isCustomEditing();
    var nodesSig = '';
    if (isEd || isCustomPreset(activeBenchPreset())) {
      for (var i = 0; i < state.nodes.length; i++) {
        var n = state.nodes[i];
        nodesSig += (n.on === false ? '0' : '1') + n.t + Math.round(n.f) + ':' + Math.round(n.g * 10) + ':' + Math.round(n.q * 100) + ';';
      }
    }
    var ct = Array.isArray(st.curveTop) ? st.curveTop : null;
    var cb = Array.isArray(st.curveBot) ? st.curveBot : null;
    var curveSig = ct ? ct.join(',') : '';
    if (cb) curveSig += '|' + cb.join(',');
    return [
      document.documentElement.getAttribute('data-theme') || '',
      g.w, g.h, state.benchScene, state.preset, state.hpPreset,
      isEd ? 1 : 0, state.selIdx, state.draggingIdx,
      state.refCurve, state.showRef ? 1 : 0, state.showRefBot ? 1 : 0,
      state.showBot ? 1 : 0, state.stackView ? 1 : 0, state.legendVisible ? 1 : 0,
      st.asym !== false ? 1 : 0, st.externalRoute ? 1 : 0, st.allDevices ? 1 : 0,
      st.volAdapt !== false ? 1 : 0, st.musicRecommend ? 1 : 0,
      st.hpfHz != null ? st.hpfHz : 115,
      st.bassTrim || 0, st.midTrim || 0, st.trebleTrim || 0,
      st.effectivePreset || '', st.activeAppPkg || '', st.activeAppTarget || '',
      st.volume != null ? st.volume : 110,
      curveSig, nodesSig
    ].join('|');
  }

  function drawCanvas(force) {
    syncLegendUi();
    var g = canvasGeom();
    var cv = g.cv;
    var dpr = Math.min(window.devicePixelRatio || 1, 2.5);
    var needResize = (cv.width !== Math.round(g.w * dpr) || cv.height !== Math.round(g.h * dpr));
    var sig = computeCanvasSig(g);
    if (!force && !needResize && state.draggingIdx < 0 && sig === state.lastCanvasSig) {
      return;
    }
    state.lastCanvasSig = sig;
    if (needResize) {
      cv.width = Math.round(g.w * dpr);
      cv.height = Math.round(g.h * dpr);
    }
    var ctx = cv.getContext('2d');
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, g.w, g.h);

    var cMajor = cssVar('--grid-major');
    var cMinor = cssVar('--grid-minor');
    var cZero = cssVar('--grid-zero');
    var cText = cssVar('--text-3');
    var cMain = cssVar('--curve-main');
    var cMainFill = cssVar('--curve-main-fill');
    var cMainFillMid = cssVar('--curve-main-fill-mid');
    var cNodeFill = cssVar('--curve-node-fill');
    var cBot = cssVar('--curve-bot');
    var cRef = cssVar('--curve-ref');
    var cRefBot = cssVar('--curve-ref-bot') || cRef;
    var cGraph = cssVar('--graph-bg');
    var cInkInv = cssVar('--ink-inv');

    // 1) 对数次网格虚线（还原 MOONDROP 精密声学网格）
    ctx.save();
    ctx.lineWidth = 1;
    ctx.strokeStyle = cMinor;
    ctx.setLineDash([2, 4]);
    MINOR_TICKS.forEach(function (ft) {
      var x = Math.round(xOf(ft, g)) + 0.5;
      ctx.beginPath();
      ctx.moveTo(x, PAD.t);
      ctx.lineTo(x, PAD.t + g.ph);
      ctx.stroke();
    });

    // 2) 主垂直对数网格与刻度（精确防撞间距，避免 10k / 20k 粘连）
    var tickFontPx = (g.w < 400) ? 9 : 9.5;
    ctx.font = tickFontPx + 'px ui-monospace, Menlo, monospace';
    ctx.fillStyle = cText;
    ctx.textBaseline = 'top';
    var lastTickRight = -1e9;
    MAJOR_TICKS.forEach(function (t, idx) {
      var x = Math.round(xOf(t[0], g)) + 0.5;
      var isFirst = (idx === 0);
      var isLast = (idx === MAJOR_TICKS.length - 1);
      ctx.beginPath();
      ctx.strokeStyle = cMajor;
      ctx.setLineDash(isFirst ? [] : [3, 3]);
      ctx.moveTo(x, PAD.t);
      ctx.lineTo(x, PAD.t + g.ph);
      ctx.stroke();
      var lbl = (g.w < 440) ? t[1].replace('Hz', '') : t[1];
      var w = ctx.measureText(lbl).width;
      var lx = isLast ? (g.w - 4) : x;
      var leftEdge = isFirst ? lx : (isLast ? (lx - w) : (lx - w * 0.5));
      if (!isFirst && !isLast && leftEdge < lastTickRight + 6) return;
      if (isLast && leftEdge < lastTickRight + 6) {
        lx = Math.min(g.w - 2, lastTickRight + 6 + w);
      }
      ctx.textAlign = isFirst ? 'left' : (isLast ? 'right' : 'center');
      ctx.fillText(lbl, lx, PAD.t + g.ph + 5);
      lastTickRight = isFirst ? (lx + w) : (isLast ? lx : (lx + w * 0.5));
    });

    // 3) 水平 dB 虚线网格与刻度
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    g.ticks.forEach(function (d) {
      var y = Math.round(yOf(d, g)) + 0.5;
      ctx.beginPath();
      ctx.strokeStyle = (d === 0) ? cZero : cMajor;
      ctx.setLineDash((d === 0) ? [] : [3, 3]);
      ctx.moveTo(PAD.l, y);
      ctx.lineTo(g.w - PAD.r, y);
      ctx.stroke();
      ctx.fillText((d > 0 ? '+' : '') + d, PAD.l - 5, y);
    });
    ctx.restore();

    // 裁剪绘图区域，让原厂 <60Hz 滚降自然平滑滑出底边
    ctx.save();
    ctx.beginPath();
    ctx.rect(PAD.l, PAD.t, g.pw, g.ph);
    ctx.clip();

    var denseF = getDenseFreqs();
    var isHpBench = (state.benchScene === 'hp');
    var isStockRef = !isHpBench && (state.refCurve === 'music' || state.refCurve === 'common');
    var stackOn = isStockRef && state.stackView;

    // 4) 可选对照曲线（耳机模式默认 0dB 平直基准；外放模式支持原厂上下扬双线）
    if ((isHpBench || state.refCurve === 'flat') && state.showRef) {
      ctx.save();
      var y0 = yOf(0, g);
      ctx.beginPath();
      ctx.moveTo(PAD.l, y0);
      ctx.lineTo(PAD.l + g.pw, y0);
      ctx.strokeStyle = cRef;
      ctx.lineWidth = 1.5;
      ctx.stroke();
      ctx.restore();
    } else if (isStockRef) {
      if (state.showRefBot) {
        var refBotArr = getStockDense(state.refCurve, 'bot');
        ctx.save();
        ctx.beginPath();
        for (var rb = 0; rb < denseF.length; rb++) {
          var rbx = xOf(denseF[rb], g);
          var rby = yOf(refBotArr[rb], g);
          if (rb === 0) ctx.moveTo(rbx, rby); else ctx.lineTo(rbx, rby);
        }
        ctx.setLineDash([2, 3]);
        ctx.strokeStyle = cRefBot;
        ctx.lineWidth = 1.3;
        ctx.lineJoin = 'round';
        ctx.stroke();
        ctx.restore();
      }
      if (state.showRef) {
        var refTopArr = getStockDense(state.refCurve, 'top');
        ctx.save();
        ctx.beginPath();
        for (var r = 0; r < denseF.length; r++) {
          var rx = xOf(denseF[r], g);
          var ry = yOf(refTopArr[r], g);
          if (r === 0) ctx.moveTo(rx, ry); else ctx.lineTo(rx, ry);
        }
        ctx.setLineDash([5, 4]);
        ctx.strokeStyle = cRef;
        ctx.lineWidth = 1.55;
        ctx.lineJoin = 'round';
        ctx.stroke();
        ctx.restore();
      }
    }

    var benchKey = activeBenchPreset();
    var isCustom = isCustomPreset(benchKey);
    var isEditing = isCustomEditing();
    var st = (state.data && state.data.status) || null;

    if (isEditing && state.nodes.length > 0) {
      var stockAvg = stackOn ? getStockDense(state.refCurve, 'avg') : null;
      var sel = state.nodes[state.selIdx];

      // 选中单段滤波器阴影贡献
      if (sel && sel.on !== false) {
        ctx.beginPath();
        for (var i = 0; i < denseF.length; i++) {
          var baseS = stockAvg ? stockAvg[i] : 0;
          var xi = xOf(denseF[i], g);
          var yi = yOf(baseS + evalSingleNode(sel, denseF[i]), g);
          if (i === 0) ctx.moveTo(xi, yi); else ctx.lineTo(xi, yi);
        }
        for (var ib = denseF.length - 1; ib >= 0; ib--) {
          ctx.lineTo(xOf(denseF[ib], g), yOf(stockAvg ? stockAvg[ib] : 0, g));
        }
        ctx.closePath();
        ctx.fillStyle = cNodeFill;
        ctx.fill();
      }

      // 合成主曲线 + 柔和渐变填充
      ctx.beginPath();
      for (var j = 0; j < denseF.length; j++) {
        var valJ = evalAllNodes(state.nodes, denseF[j]) + (stockAvg ? stockAvg[j] : 0);
        var xj = xOf(denseF[j], g);
        var yj = yOf(valJ, g);
        if (j === 0) ctx.moveTo(xj, yj); else ctx.lineTo(xj, yj);
      }
      ctx.strokeStyle = cMain;
      ctx.lineWidth = 2.3;
      ctx.lineJoin = 'round';
      ctx.stroke();

      if (!stackOn) {
        var grad = ctx.createLinearGradient(0, PAD.t, 0, PAD.t + g.ph);
        grad.addColorStop(0, cMainFill);
        grad.addColorStop(0.65, cMainFillMid);
        grad.addColorStop(1, 'rgba(0,0,0,0)');
        ctx.lineTo(xOf(F_MAX, g), yOf(0, g));
        ctx.lineTo(xOf(F_MIN, g), yOf(0, g));
        ctx.closePath();
        ctx.fillStyle = grad;
        ctx.fill();
      }

      ctx.restore(); // 解除裁剪以便边缘节点圆圈完整显示

      // 绘制可拖拽编号节点
      for (var k = 0; k < state.nodes.length; k++) {
        var nd = state.nodes[k];
        var isOff = (nd.on === false);
        var isSel = (k === state.selIdx);
        var nx = xOf(nd.f, g);
        var rawYDb = ((nd.t === 'HP' || nd.t === 'LP') ? 0 : nd.g)
          + (stackOn ? evalStockDb(state.refCurve, nd.f, 'avg') : 0);
        var clampedDb = Math.max(g.min + 0.8, Math.min(g.max - 0.8, rawYDb));
        var ny = yOf(clampedDb, g);
        var rad = isSel ? 10 : 7.5;

        ctx.save();
        if (isOff) ctx.globalAlpha = 0.32;
        if (isSel) {
          ctx.beginPath();
          ctx.arc(nx, ny, 15.5, 0, Math.PI * 2);
          ctx.fillStyle = cNodeFill;
          ctx.fill();
        }
        ctx.beginPath();
        ctx.arc(nx, ny, rad, 0, Math.PI * 2);
        ctx.fillStyle = isSel ? cMain : cGraph;
        ctx.fill();
        ctx.lineWidth = isSel ? 2 : 1.7;
        ctx.strokeStyle = cMain;
        ctx.stroke();

        ctx.font = (isSel ? '700 9.5px ' : '600 8.5px ') + 'ui-monospace, -apple-system, sans-serif';
        ctx.fillStyle = isSel ? cInkInv : cMain;
        ctx.textAlign = 'center';
        ctx.textBaseline = 'middle';
        ctx.fillText(String(k + 1), nx, ny + 0.5);
        ctx.restore();
      }
      return;
    }

    // ---- 查看模式（内置预设 & 已保存锁定的自定义槽位）：直接以实时声学校准模型绘制，避免切预设时 0ms→650ms 二次跳变 ----
    var freqs = (st && st.plotFreqs) ? st.plotFreqs : null;
    var cTop = (st && st.curveTop) ? st.curveTop : null;
    var cBotArr = (st && st.curveBot) ? st.curveBot : null;
    var effBuiltIn = (!isCustom && st && st.activeAppPkg && st.activeAppTarget && !isCustomPreset(st.activeAppTarget) && st.activeAppTarget !== 'bypass')
      ? st.activeAppTarget : state.preset;
    var useInstantModel = isHpBench || !isCustom
      || !freqs || !cTop
      || (isCustom && state.nodes.length > 0);
    var isExtView = isHpBench || (!!st && !!st.externalRoute && !!st.allDevices);
    var plotSt = st;
    if (!isExtView && st && st.externalRoute) {
      plotSt = Object.assign({}, st, { externalRoute: false });
    }
    if (!isCustom && plotSt && plotSt.musicRecommend && effBuiltIn !== 'airy') {
      plotSt = Object.assign({}, plotSt, { musicRecommend: false, trebleTrim: 0 });
    }
    var asymOn = !isExtView && (!plotSt || plotSt.asym !== false);

    var stockTop = stackOn ? getStockDense(state.refCurve, 'top') : null;
    var stockBot = stackOn ? getStockDense(state.refCurve, 'bot') : null;

    if (asymOn && state.showBot && (useInstantModel || cBotArr)) {
      ctx.beginPath();
      for (var b = 0; b < denseF.length; b++) {
        var bv = useInstantModel
          ? (isCustom ? evalCustomNetDb(state.nodes, denseF[b], 2, plotSt) : evalPresetNetDb(effBuiltIn, denseF[b], 2, plotSt))
          : interpSample(freqs, cBotArr, denseF[b]);
        bv += (stockBot ? stockBot[b] : 0);
        var bx = xOf(denseF[b], g);
        var by = yOf(bv, g);
        if (b === 0) ctx.moveTo(bx, by); else ctx.lineTo(bx, by);
      }
      ctx.strokeStyle = cBot;
      ctx.lineWidth = 1.6;
      ctx.lineJoin = 'round';
      ctx.stroke();
    }

    ctx.beginPath();
    for (var m = 0; m < denseF.length; m++) {
      var mv = useInstantModel
        ? (isCustom ? evalCustomNetDb(state.nodes, denseF[m], asymOn ? 1 : 0, plotSt) : evalPresetNetDb(effBuiltIn, denseF[m], asymOn ? 1 : 0, plotSt))
        : interpSample(freqs, cTop, denseF[m]);
      mv += (stockTop ? stockTop[m] : 0);
      var mx = xOf(denseF[m], g);
      var my = yOf(mv, g);
      if (m === 0) ctx.moveTo(mx, my); else ctx.lineTo(mx, my);
    }
    ctx.strokeStyle = cMain;
    ctx.lineWidth = 2.3;
    ctx.lineJoin = 'round';
    ctx.stroke();

    if (!stackOn) {
      var gradP = ctx.createLinearGradient(0, PAD.t, 0, PAD.t + g.ph);
      gradP.addColorStop(0, cMainFill);
      gradP.addColorStop(0.65, cMainFillMid);
      gradP.addColorStop(1, 'rgba(0,0,0,0)');
      ctx.lineTo(xOf(F_MAX, g), yOf(0, g));
      ctx.lineTo(xOf(F_MIN, g), yOf(0, g));
      ctx.closePath();
      ctx.fillStyle = gradP;
      ctx.fill();
    }

    ctx.restore();
  }

  /* ========================================================= 画布触摸 / 鼠标直拖节点 */
  function pointerPos(e) {
    var rect = $('eqCanvas').getBoundingClientRect();
    var pt = (e.touches && e.touches.length) ? e.touches[0] : e;
    return { x: pt.clientX - rect.left, y: pt.clientY - rect.top };
  }

  function findHitNode(pos) {
    var g = canvasGeom();
    var stackOn = (state.benchScene !== 'hp') && (state.refCurve === 'music' || state.refCurve === 'common') && state.stackView;
    var best = -1, bestD = 28;
    for (var i = 0; i < state.nodes.length; i++) {
      var n = state.nodes[i];
      var dx = xOf(n.f, g) - pos.x;
      var rawDb = ((n.t === 'HP' || n.t === 'LP') ? 0 : n.g)
        + (stackOn ? evalStockDb(state.refCurve, n.f, 'avg') : 0);
      var dy = yOf(Math.max(g.min + 0.8, Math.min(g.max - 0.8, rawDb)), g) - pos.y;
      var d = Math.hypot(dx, dy);
      if (d < bestD) { bestD = d; best = i; }
    }
    return best;
  }

  function updateHud(idx) {
    var n = state.nodes[idx];
    if (!n) return;
    $('hudIdx').textContent = '#' + (idx + 1);
    var isPass = (n.t === 'HP' || n.t === 'LP');
    $('hudVal').textContent = isPass
      ? (fmtFreq(n.f) + ' Hz · ' + filterMeta(n.t).short)
      : (fmtFreq(n.f) + ' Hz · ' + (n.g >= 0 ? '+' : '') + Number(n.g).toFixed(1) + ' dB · Q ' + Number(n.q).toFixed(2));
    $('dragHud').classList.remove('hidden');
  }

  function scrollColIntoView(idx) {
    var rack = $('peqRack');
    var col = rack.querySelector('[data-col="' + idx + '"]');
    if (col && typeof col.scrollIntoView === 'function') {
      col.scrollIntoView({ behavior: 'smooth', inline: 'nearest', block: 'nearest' });
    }
  }

  function onPointerDown(e) {
    if (!isCustomEditing()) return;
    var pos = pointerPos(e);
    var hit = findHitNode(pos);
    if (hit >= 0) {
      e.preventDefault();
      pushHistory();
      state.draggingIdx = hit;
      state.selIdx = hit;
      if (state.nodes[hit].on === false) state.nodes[hit].on = true;
      updateHud(hit);
      highlightSelectedCol();
      scrollColIntoView(hit);
      drawCanvas();
    }
  }

  function onPointerMove(e) {
    if (state.draggingIdx < 0) return;
    e.preventDefault();
    var pos = pointerPos(e);
    var g = canvasGeom();
    var stackOn = (state.benchScene !== 'hp') && (state.refCurve === 'music' || state.refCurve === 'common') && state.stackView;
    var nd = state.nodes[state.draggingIdx];
    nd.f = Math.max(20, Math.min(20000, Math.round(fOf(pos.x, g))));
    if (nd.t !== 'HP' && nd.t !== 'LP') {
      var targetDb = dbOf(pos.y, g) - (stackOn ? evalStockDb(state.refCurve, nd.f, 'avg') : 0);
      nd.g = Math.max(GAIN_MIN, Math.min(GAIN_MAX, Math.round(targetDb * 10) / 10));
    }
    updateHud(state.draggingIdx);
    updatePeqColValues(state.draggingIdx);
    syncGeqBoard();
    drawCanvas();
    scheduleSaveNodes();
  }

  function onPointerUp() {
    if (state.draggingIdx < 0) return;
    state.draggingIdx = -1;
    $('dragHud').classList.add('hidden');
    saveNodesNow();
  }

  /* ========================================================= MOONDROP 胶囊竖向推子 */
  function positionCapsuleFader(el, val, minV, maxV) {
    var frac = (maxV - val) / (maxV - minV); // 0=top(+max), 1=bottom(-min)
    var zeroFrac = maxV / (maxV - minV);
    var topPct = Math.min(frac, zeroFrac) * 100;
    var hPct = Math.abs(frac - zeroFrac) * 100;
    var fill = el.querySelector('.mfader-fill');
    var thumb = el.querySelector('.mfader-thumb');
    var zero = el.querySelector('.mfader-zero');
    if (zero) zero.style.top = (zeroFrac * 100) + '%';
    if (fill) { fill.style.top = topPct + '%'; fill.style.height = hPct + '%'; }
    if (thumb) thumb.style.top = (frac * 100) + '%';
  }

  function createCapsuleFader(minV, maxV, step, initVal, onStart, onInput, onEnd) {
    var wrap = document.createElement('div');
    wrap.className = 'mfader';
    var track = document.createElement('div');
    track.className = 'mfader-track';
    var zero = document.createElement('div');
    zero.className = 'mfader-zero';
    var fill = document.createElement('div');
    fill.className = 'mfader-fill';
    var thumb = document.createElement('div');
    thumb.className = 'mfader-thumb';
    track.appendChild(zero);
    track.appendChild(fill);
    track.appendChild(thumb);
    wrap.appendChild(track);
    positionCapsuleFader(wrap, initVal, minV, maxV);

    var lastTap = 0;
    function valFromClientY(clientY) {
      var rect = track.getBoundingClientRect();
      var frac = Math.max(0, Math.min(1, (clientY - rect.top) / Math.max(1, rect.height)));
      var raw = maxV - frac * (maxV - minV);
      var snapped = Math.round(raw / step) * step;
      return Math.max(minV, Math.min(maxV, Number(snapped.toFixed(2))));
    }

    function startDrag(e) {
      e.preventDefault();
      e.stopPropagation();
      var now = Date.now();
      if (now - lastTap < 280) {
        // 双击推子快速归零
        lastTap = 0;
        if (onStart) onStart();
        positionCapsuleFader(wrap, 0, minV, maxV);
        if (onInput) onInput(0);
        if (onEnd) onEnd(0);
        return;
      }
      lastTap = now;
      state.faderDragging = true;
      if (onStart) onStart();
      var isTouch = (e.type === 'touchstart');
      var pt0 = isTouch ? e.touches[0] : e;
      var v0 = valFromClientY(pt0.clientY);
      positionCapsuleFader(wrap, v0, minV, maxV);
      if (onInput) onInput(v0);

      function move(ev) {
        ev.preventDefault();
        var pt = (ev.touches && ev.touches.length) ? ev.touches[0] : ev;
        var v = valFromClientY(pt.clientY);
        positionCapsuleFader(wrap, v, minV, maxV);
        if (onInput) onInput(v);
      }
      function end() {
        state.faderDragging = false;
        window.removeEventListener('mousemove', move);
        window.removeEventListener('mouseup', end);
        window.removeEventListener('touchmove', move);
        window.removeEventListener('touchend', end);
        window.removeEventListener('touchcancel', end);
        if (onEnd) onEnd();
      }
      if (isTouch) {
        window.addEventListener('touchmove', move, { passive: false });
        window.addEventListener('touchend', end);
        window.addEventListener('touchcancel', end);
      } else {
        window.addEventListener('mousemove', move);
        window.addEventListener('mouseup', end);
      }
    }

    wrap.addEventListener('mousedown', startDrag);
    wrap.addEventListener('touchstart', startDrag, { passive: false });
    return wrap;
  }

  /* ========================================================= 滤波器型号浮动菜单 */
  function closeFilterMenu() {
    state.menuBandIdx = -1;
    $('filterMenu').classList.add('hidden');
  }

  function openFilterMenu(idx, anchorBtn) {
    var menu = $('filterMenu');
    if (state.menuBandIdx === idx && !menu.classList.contains('hidden')) {
      closeFilterMenu();
      return;
    }
    state.menuBandIdx = idx;
    var nd = state.nodes[idx];
    if (!nd) return;
    menu.innerHTML = '';

    FILTER_TYPES.forEach(function (ft) {
      var opt = document.createElement('button');
      opt.type = 'button';
      var isCur = (nd.t || 'PK') === ft.id;
      opt.className = 'fm-opt' + (isCur ? ' active' : '');
      var left = document.createElement('span');
      left.className = 'fm-opt-l';
      left.appendChild(makeFilterSvg(ft.id));
      var lbl = document.createElement('span');
      lbl.textContent = ft.label;
      left.appendChild(lbl);
      opt.appendChild(left);
      if (isCur) {
        var chk = document.createElement('span');
        chk.className = 'fm-chk';
        chk.textContent = '✓';
        opt.appendChild(chk);
      }
      opt.addEventListener('click', function (ev) {
        ev.stopPropagation();
        pushHistory();
        var prevType = nd.t || 'PK';
        nd.t = ft.id;
        if ((ft.id === 'LS' || ft.id === 'HS') && prevType !== 'LS' && prevType !== 'HS' && Math.abs((nd.q || 1.4) - 1.4) < 0.05) {
          nd.q = 0.71;
        }
        state.selIdx = idx;
        closeFilterMenu();
        renderPeqRack();
        drawCanvas();
        saveNodesNow();
      });
      menu.appendChild(opt);
    });

    menu.classList.remove('hidden');
    var rect = anchorBtn.getBoundingClientRect();
    var mw = menu.offsetWidth || 164;
    var mh = menu.offsetHeight || 195;
    var leftPos = Math.max(10, Math.min(window.innerWidth - mw - 10, rect.left));
    var topPos = (rect.bottom + mh + 10 <= window.innerHeight) ? (rect.bottom + 5) : Math.max(10, rect.top - mh - 5);
    menu.style.left = leftPos + 'px';
    menu.style.top = topPos + 'px';
  }

  /* ========================================================= MOONDROP 竖向通道条 PEQ 渲染 */
  function highlightSelectedCol() {
    var cols = $('peqRack').querySelectorAll('.peq-col');
    for (var i = 0; i < cols.length; i++) {
      cols[i].classList.toggle('selected', Number(cols[i].getAttribute('data-col')) === state.selIdx);
    }
  }

  function updatePeqColValues(idx) {
    var col = $('peqRack').querySelector('[data-col="' + idx + '"]');
    var nd = state.nodes[idx];
    if (!col || !nd) return;
    var mf = col.querySelector('.mfader');
    if (mf) positionCapsuleFader(mf, nd.g, GAIN_MIN, GAIN_MAX);
    var gv = col.querySelector('.gs-val');
    if (gv) gv.textContent = (nd.g > 0 ? '+' : '') + Number(nd.g).toFixed(1) + ' dB';
    var fi = col.querySelector('.in-freq');
    if (fi && document.activeElement !== fi) fi.value = Math.round(nd.f);
    var qi = col.querySelector('.in-q');
    if (qi && document.activeElement !== qi) qi.value = Number(nd.q).toFixed(2);
    var sw = col.querySelector('.switch-mini');
    if (sw) sw.checked = nd.on !== false;
    col.classList.toggle('disabled', nd.on === false);
  }

  function renderPeqRack() {
    var rack = $('peqRack');
    var prevScroll = rack.scrollLeft;
    rack.innerHTML = '';

    var activeCnt = 0;
    state.nodes.forEach(function (nd, idx) {
      if (nd.on !== false) activeCnt++;
      var isPass = (nd.t === 'HP' || nd.t === 'LP');
      var col = document.createElement('div');
      col.className = 'peq-col' + (idx === state.selIdx ? ' selected' : '') + (nd.on === false ? ' disabled' : '');
      col.setAttribute('data-col', String(idx));
      col.addEventListener('click', function () {
        if (state.selIdx !== idx) {
          state.selIdx = idx;
          highlightSelectedCol();
          drawCanvas();
        }
      });

      // 顶行：#编号 + 删除
      var head = document.createElement('div');
      head.className = 'pc-head';
      var badge = document.createElement('span');
      badge.className = 'pc-idx';
      badge.textContent = String(idx + 1);
      head.appendChild(badge);
      if (state.nodes.length > 1) {
        var del = document.createElement('button');
        del.type = 'button';
        del.className = 'pc-del';
        del.title = '删除此频段';
        del.textContent = '×';
        del.addEventListener('click', function (ev) {
          ev.stopPropagation();
          pushHistory();
          state.nodes.splice(idx, 1);
          state.selIdx = Math.max(0, Math.min(state.selIdx, state.nodes.length - 1));
          renderWorkbench();
          drawCanvas();
          saveNodesNow();
        });
        head.appendChild(del);
      }
      col.appendChild(head);

      // 行 1：滤波器型号药丸下拉按钮（带 SVG 图标）
      var ftBtn = document.createElement('button');
      ftBtn.type = 'button';
      ftBtn.className = 'ft-btn pc-body-dim';
      var ftL = document.createElement('span');
      ftL.className = 'ft-btn-l';
      ftL.appendChild(makeFilterSvg(nd.t || 'PK'));
      var ftTxt = document.createElement('span');
      ftTxt.textContent = filterMeta(nd.t || 'PK').short;
      ftL.appendChild(ftTxt);
      var ftCh = document.createElement('span');
      ftCh.className = 'ft-chev';
      ftCh.textContent = '▾';
      ftBtn.appendChild(ftL);
      ftBtn.appendChild(ftCh);
      ftBtn.addEventListener('click', function (ev) {
        ev.stopPropagation();
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        openFilterMenu(idx, ftBtn);
      });
      col.appendChild(ftBtn);

      // 行 2：单段启用开关
      var swRow = document.createElement('div');
      swRow.className = 'pc-sw-row';
      var sw = document.createElement('input');
      sw.type = 'checkbox';
      sw.className = 'switch-mini';
      sw.checked = nd.on !== false;
      sw.setAttribute('aria-label', '启用频段 ' + (idx + 1));
      sw.addEventListener('change', function (ev) {
        ev.stopPropagation();
        pushHistory();
        nd.on = sw.checked;
        col.classList.toggle('disabled', !nd.on);
        updateBandSummary();
        drawCanvas();
        saveNodesNow();
      });
      swRow.appendChild(sw);
      col.appendChild(swRow);

      // 行 3：标志性 MOONDROP 胶囊竖向推子 + (− 2.6 dB +)
      var fw = document.createElement('div');
      fw.className = 'pc-fader-wrap pc-body-dim' + (isPass ? ' is-pass' : '');
      var gVal = document.createElement('span');
      gVal.className = 'gs-val';
      gVal.textContent = (nd.g > 0 ? '+' : '') + Number(nd.g).toFixed(1) + ' dB';

      var fader = createCapsuleFader(
        GAIN_MIN, GAIN_MAX, 0.1, nd.g,
        function () {
          pushHistory();
          state.selIdx = idx;
          highlightSelectedCol();
          if (nd.on === false) { nd.on = true; sw.checked = true; col.classList.remove('disabled'); updateBandSummary(); }
        },
        function (v) {
          nd.g = v;
          gVal.textContent = (v > 0 ? '+' : '') + v.toFixed(1) + ' dB';
          syncGeqBoard();
          drawCanvas();
          scheduleSaveNodes();
        },
        function () { saveNodesNow(); }
      );
      fw.appendChild(fader);

      var gStep = document.createElement('div');
      gStep.className = 'gain-step';
      var gm = document.createElement('button');
      gm.type = 'button'; gm.className = 'gs-btn'; gm.textContent = '−';
      var gp = document.createElement('button');
      gp.type = 'button'; gp.className = 'gs-btn'; gp.textContent = '+';
      function bumpGain(delta) {
        pushHistory();
        nd.g = Math.max(GAIN_MIN, Math.min(GAIN_MAX, Math.round((nd.g + delta) * 10) / 10));
        state.selIdx = idx;
        updatePeqColValues(idx);
        highlightSelectedCol();
        syncGeqBoard();
        drawCanvas();
        saveNodesNow();
      }
      gm.addEventListener('click', function (ev) { ev.stopPropagation(); bumpGain(-0.2); });
      gp.addEventListener('click', function (ev) { ev.stopPropagation(); bumpGain(0.2); });
      gStep.appendChild(gm);
      gStep.appendChild(gVal);
      gStep.appendChild(gp);
      fw.appendChild(gStep);
      col.appendChild(fw);

      // 行 4：频率药丸微调框
      var fStep = document.createElement('div');
      fStep.className = 'pill-step pc-body-dim';
      var fm = document.createElement('button');
      fm.type = 'button'; fm.className = 'ps-btn'; fm.textContent = '−';
      var fi = document.createElement('input');
      fi.type = 'number'; fi.className = 'ps-in in-freq';
      fi.min = '20'; fi.max = '20000'; fi.step = '1';
      fi.value = String(Math.round(nd.f));
      var fp = document.createElement('button');
      fp.type = 'button'; fp.className = 'ps-btn'; fp.textContent = '+';
      function setFreq(val) {
        pushHistory();
        nd.f = Math.max(20, Math.min(20000, Math.round(val)));
        fi.value = String(nd.f);
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        saveNodesNow();
      }
      fm.addEventListener('click', function (ev) { ev.stopPropagation(); setFreq(nd.f - freqStepFor(nd.f)); });
      fp.addEventListener('click', function (ev) { ev.stopPropagation(); setFreq(nd.f + freqStepFor(nd.f)); });
      fi.addEventListener('change', function () { setFreq(Number(fi.value) || nd.f); });
      fStep.appendChild(fm); fStep.appendChild(fi); fStep.appendChild(fp);
      col.appendChild(fStep);

      // 行 5：Q 值药丸微调框
      var qStep = document.createElement('div');
      qStep.className = 'pill-step pc-body-dim' + (isPass ? ' is-pass' : '');
      var qm = document.createElement('button');
      qm.type = 'button'; qm.className = 'ps-btn'; qm.textContent = '−';
      var qi = document.createElement('input');
      qi.type = 'number'; qi.className = 'ps-in in-q';
      qi.min = '0.3'; qi.max = '10'; qi.step = '0.05';
      qi.value = Number(nd.q).toFixed(2);
      var qp = document.createElement('button');
      qp.type = 'button'; qp.className = 'ps-btn'; qp.textContent = '+';
      function setQ(val) {
        pushHistory();
        nd.q = Math.max(0.3, Math.min(10, Math.round(val * 100) / 100));
        qi.value = nd.q.toFixed(2);
        state.selIdx = idx;
        highlightSelectedCol();
        drawCanvas();
        saveNodesNow();
      }
      qm.addEventListener('click', function (ev) { ev.stopPropagation(); setQ(nd.q - 0.1); });
      qp.addEventListener('click', function (ev) { ev.stopPropagation(); setQ(nd.q + 0.1); });
      qi.addEventListener('change', function () { setQ(Number(qi.value) || nd.q); });
      qStep.appendChild(qm); qStep.appendChild(qi); qStep.appendChild(qp);
      col.appendChild(qStep);

      rack.appendChild(col);
    });

    if (state.nodes.length < 20) {
      var addCol = document.createElement('button');
      addCol.type = 'button';
      addCol.className = 'peq-col-add';
      var ico = document.createElement('span');
      ico.className = 'plus-ico';
      ico.textContent = '+';
      var tx = document.createElement('span');
      tx.textContent = '加频段';
      addCol.appendChild(ico);
      addCol.appendChild(tx);
      addCol.addEventListener('click', function () {
        pushHistory();
        var candidates = [60, 120, 250, 500, 1000, 2500, 4000, 6000, 10000, 15000];
        var pick = 1000;
        for (var c = 0; c < candidates.length; c++) {
          var close = state.nodes.some(function (x) { return Math.abs(Math.log2(x.f / candidates[c])) < 0.22; });
          if (!close) { pick = candidates[c]; break; }
        }
        state.nodes.push({ f: pick, g: 0, q: 1.4, t: 'PK', on: true });
        state.selIdx = state.nodes.length - 1;
        renderWorkbench();
        scrollColIntoView(state.selIdx);
        drawCanvas();
        saveNodesNow();
      });
      rack.appendChild(addCol);
    }

    rack.scrollLeft = prevScroll;
    $('peqBandSummary').textContent = '已启用 ' + activeCnt + ' / ' + state.nodes.length + ' 段';
  }

  function updateBandSummary() {
    var activeCnt = state.nodes.filter(function (n) { return n.on !== false; }).length;
    $('peqBandSummary').textContent = '已启用 ' + activeCnt + ' / ' + state.nodes.length + ' 段';
  }

  /* ========================================================= 12 段推子（同款胶囊推子） */
  var geqFaders = [];
  function buildGeqBoardOnce() {
    var board = $('geqBoard');
    if (board.children.length > 0) return;
    geqFaders = [];
    GEQ_FREQS.forEach(function (freq, idx) {
      var col = document.createElement('div');
      col.className = 'geq-col';
      var valEl = document.createElement('div');
      valEl.className = 'geq-val';
      valEl.id = 'geqV' + idx;
      valEl.textContent = '0.0';

      var fader = createCapsuleFader(
        GEQ_MIN, GEQ_MAX, 0.5, 0,
        function () { pushHistory(); },
        function (v) {
          valEl.textContent = (v > 0 ? '+' : '') + v.toFixed(1);
          applyGeqSlider(idx, v);
        },
        function () { saveNodesNow(); }
      );
      geqFaders.push(fader);

      var freqEl = document.createElement('div');
      freqEl.className = 'geq-freq';
      freqEl.textContent = GEQ_LABELS[idx];

      col.appendChild(valEl);
      col.appendChild(fader);
      col.appendChild(freqEl);
      board.appendChild(col);
    });
  }

  function applyGeqSlider(idx, gainVal) {
    if (state.nodes.length !== GEQ_FREQS.length || !state.nodes.every(function (n, i) { return n.f === GEQ_FREQS[i]; })) {
      var prev = state.nodes.slice();
      state.nodes = GEQ_FREQS.map(function (f) {
        var curG = prev.length ? evalAllNodes(prev, f) : 0;
        return { f: f, g: Math.max(GEQ_MIN, Math.min(GEQ_MAX, Math.round(curG * 2) / 2)), q: 1.5, t: 'PK', on: true };
      });
    }
    state.nodes[idx].g = gainVal;
    state.nodes[idx].on = true;
    state.selIdx = idx;
    drawCanvas();
    scheduleSaveNodes();
  }

  function syncGeqBoard() {
    buildGeqBoardOnce();
    GEQ_FREQS.forEach(function (f, i) {
      var exact = state.nodes.find(function (n) { return n.on !== false && Math.abs(n.f - f) <= f * 0.08 && n.t === 'PK'; });
      var v = exact ? exact.g : evalAllNodes(state.nodes, f);
      v = Math.max(GEQ_MIN, Math.min(GEQ_MAX, Math.round(v * 2) / 2));
      if (geqFaders[i]) positionCapsuleFader(geqFaders[i], v, GEQ_MIN, GEQ_MAX);
      var ve = $('geqV' + i);
      if (ve) ve.textContent = (v > 0 ? '+' : '') + v.toFixed(1);
    });
  }

  /* ========================================================= 自定义工作台保存与渲染 */
  function scheduleSaveNodes() {
    $('saveBadge').textContent = '调音中…';
    clearTimeout(state.saveTimer);
    state.saveTimer = setTimeout(saveNodesNow, 380);
  }

  async function saveNodesNow() {
    clearTimeout(state.saveTimer);
    state.saveTimer = null;
    var targetKey = activeBenchPreset();
    if (!state.nodes.length || !isCustomPreset(targetKey)) return;
    var confTxt = serializeNodesConf(state.nodes);
    if (document.activeElement !== $('txtIo')) {
      $('txtIo').value = serializeNodesApo(state.nodes);
    }

    if (isSlotPreset(targetKey)) {
      var sid = slotIdOf(targetKey);
      var slotObj = findSlot(sid);
      if (slotObj) slotObj.conf = confTxt;
      renderSlotGrid();
      renderHpSlotStrip();
      if (!state.bin) {
        $('saveBadge').textContent = '预览已保存';
        return;
      }
      state.holdPollUntil = Date.now() + 1400;
      $('saveBadge').textContent = '写入中…';
      var r = await spkeq('slot-save ' + shArg(sid) + ' ' + shDQuote(toBase64(confTxt)));
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        $('saveBadge').textContent = '已永久生效';
        if (r.stdout.indexOf('music_recommend=0') >= 0) showToast('已退出音乐推荐，槽位曲线已保存');
        setTimeout(function () { refresh(false); }, 550);
      } else {
        $('saveBadge').textContent = '写入失败';
        showToast('保存槽位曲线失败', 'err');
      }
      return;
    }

    if (targetKey === 'hp_custom') {
      state.hpConfText = confTxt;
      if (!state.bin) {
        $('saveBadge').textContent = '预览生效';
        return;
      }
      state.holdPollUntil = Date.now() + 1400;
      $('saveBadge').textContent = '写入中…';
      var rh = await spkeq('set-hp-conf-b64 "' + toBase64(confTxt) + '"');
      if (rh.code === 0 && rh.stdout.indexOf('OK') === 0) {
        $('saveBadge').textContent = '已永久生效';
        if (rh.stdout.indexOf('music_recommend=0') >= 0) showToast('已退出音乐推荐，耳机 PEQ 已保存');
        setTimeout(function () { refresh(false); }, 550);
      } else {
        $('saveBadge').textContent = '写入失败';
        showToast('保存耳机 PEQ 失败', 'err');
      }
      return;
    }

    state.legacyConf = confTxt;
    if (!state.bin) {
      $('saveBadge').textContent = '预览生效';
      return;
    }
    state.holdPollUntil = Date.now() + 1400;
    $('saveBadge').textContent = '写入中…';
    var r2 = await spkeq('set-conf-b64 "' + toBase64(confTxt) + '"');
    if (r2.code === 0 && r2.stdout.indexOf('OK') === 0) {
      $('saveBadge').textContent = '已永久生效';
      if (r2.stdout.indexOf('music_recommend=0') >= 0) showToast('已退出音乐推荐，自定义曲线已保存');
      setTimeout(function () { refresh(false); }, 550);
    } else {
      $('saveBadge').textContent = '写入失败';
      showToast('保存自定义曲线失败', 'err');
    }
  }

  async function selectHpPreset(key, label) {
    if (state.saveTimer) await saveNodesNow();
    state.hpPreset = key;
    state.editingCustom = false;
    state.loadedSlotKey = null;
    loadNodesForPreset(key, true);
    renderWorkbench();
    renderSlotGrid();
    drawCanvas();
    if (!state.bin) {
      showToast('耳机纯净 EQ 已切换：' + (label || getPresetLabel(key)) + '（预览）');
      return;
    }
    state.holdPollUntil = Date.now() + 1600;
    var r = await spkeq('set-multi hp_preset=' + shArg(key) + ' hp_eq_on=1');
    if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
      if (r.stdout.indexOf('music_recommend=0') >= 0) {
        showToast('已退出音乐推荐，耳机纯净 EQ 已切换为：' + (label || getPresetLabel(key)));
      } else {
        showToast('耳机纯净 EQ 已切换并启用：' + (label || getPresetLabel(key)));
      }
      setTimeout(function () { refresh(false); }, 500);
    } else {
      showToast('切换耳机槽位失败：' + (r.stdout || r.stderr), 'err');
      setTimeout(function () { refresh(false); }, 400);
    }
  }

  function renderHpSlotStrip() {
    var strip = $('hpSlotStrip');
    if (!strip) return;
    var isHp = (state.benchScene === 'hp');
    strip.classList.toggle('hidden', !isHp);
    if (!isHp) return;
    var sig = state.hpPreset + '|' + state.slots.map(function (s) { return s.id + ':' + s.name; }).join(',');
    if (sig === state.lastHpStripSig) return;
    state.lastHpStripSig = sig;
    strip.innerHTML = '';

    var leg = document.createElement('button');
    leg.type = 'button';
    leg.className = 'hp-slot-pill' + (state.hpPreset === 'hp_custom' ? ' active' : '');
    leg.textContent = '耳机默认槽';
    leg.addEventListener('click', function () { selectHpPreset('hp_custom', '耳机默认槽'); });
    strip.appendChild(leg);

    state.slots.forEach(function (s) {
      var key = 'slot:' + s.id;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'hp-slot-pill' + (state.hpPreset === key ? ' active' : '');
      btn.textContent = s.name;
      btn.addEventListener('click', function () { selectHpPreset(key, s.name); });
      strip.appendChild(btn);
    });

    if (state.slots.length < MAX_SLOTS) {
      var add = document.createElement('button');
      add.type = 'button';
      add.className = 'hp-slot-pill add';
      add.textContent = '+ 新建耳机槽位 (' + state.slots.length + '/' + MAX_SLOTS + ')';
      add.addEventListener('click', function () { openSlotModal('create', null, 'flat', ''); });
      strip.appendChild(add);
    }
  }

  function renderWorkbench() {
    var isHp = (state.benchScene === 'hp');
    var benchKey = activeBenchPreset();
    var isCustom = isCustomPreset(benchKey);
    var isEditing = isCustom && state.editingCustom;
    var isSlot = isSlotPreset(benchKey);
    var st = (state.data && state.data.status) || {};
    var curName = getPresetLabel(benchKey);

    if ($('segBenchScene')) setSeg('segBenchScene', state.benchScene);
    if ($('benchSceneTag')) {
      $('benchSceneTag').className = 'bench-scene-tag' + (isHp ? ' hp' : '');
      $('benchSceneTag').textContent = isHp
        ? (st.hpEqOn ? '纯净 EQ · 零外放算法' : '纯净 EQ · 当前暂停')
        : '双扬 1012 + 1115E';
    }
    renderHpSlotStrip();

    if (isCustom && state.loadedSlotKey !== benchKey) loadNodesForPreset(benchKey, true);

    $('customWorkbench').classList.toggle('hidden', !isEditing);
    $('canvasStage').style.touchAction = isEditing ? 'none' : 'pan-y';
    $('btnCopyToCustom').classList.toggle('hidden', isCustom || isHp);
    $('btnEditCustom').classList.toggle('hidden', !isCustom || isEditing);
    $('btnSaveCustom').classList.toggle('hidden', !isEditing);
    $('btnUndo').classList.toggle('hidden', !isEditing);
    $('btnRedo').classList.toggle('hidden', !isEditing);
    $('graphTitle').textContent = curName;

    if (isHp) {
      $('graphHint').textContent = isEditing
        ? '耳机纯净 EQ 编辑中 · 零外放增幅/1.5ms引擎/防削波干扰，拖点实时生效'
        : ('纯净直通曲线 · 仅对蓝牙/有线/USB 耳机生效' + (st.hpEqOn ? '（已开启，仅叠加杜比）' : '（当前已关闭，仅保留杜比）'));
    } else if (isEditing) {
      if (st.activeAppPkg && st.activeAppTarget !== state.preset) {
        $('graphHint').textContent = '编辑中 · 当前正由「' + (st.activeAppLabel || st.activeAppPkg) + '」专属规则接管';
      } else {
        $('graphHint').textContent = '直拖圆点或滑推子实时试听 · 调完点右侧「保存」锁定';
      }
    } else if (isCustom) {
      var calTxt = st.externalRoute
        ? '耳机纯净 EQ（已自动跳过扬声器校准）'
        : ((st.asym !== false) ? '已自动叠加双扬声场校准' : '纯自定义曲线（双扬校准已关）');
      if (st.activeAppPkg && st.activeAppTarget !== state.preset) {
        $('graphHint').textContent = '已锁定防误触 · 当前由「' + (st.activeAppLabel || st.activeAppPkg) + '」接管';
      } else {
        $('graphHint').textContent = '已锁定防误触 · ' + calTxt;
      }
    } else if (st.activeAppPkg) {
      $('graphHint').textContent = '当前由「' + (st.activeAppLabel || st.activeAppPkg) + '」专属接管：' + getPresetLabel(st.activeAppTarget);
    } else {
      $('graphHint').textContent = '系统级常驻生效，免后台 · 插耳机自动避让';
    }

    if (isCustom && !state.nodes.length) loadNodesForPreset(benchKey, true);
    if (!isEditing) {
      closeFilterMenu();
      return;
    }

    $('slotBarTag').textContent = isHp ? '耳机纯净槽' : (isSlot ? '自定义槽位' : '经典配置');
    $('slotBarName').textContent = curName;
    $('btnSlotRename').classList.toggle('hidden', !isSlot);
    $('btnSlotDelete').classList.toggle('hidden', !isSlot);
    $('btnSlotSaveAs').classList.toggle('hidden', isSlot);

    var delBtn = $('btnSlotDelete');
    var curSid = slotIdOf(benchKey);
    var confirming = isSlot && state.delSlotPendingId === curSid;
    delBtn.classList.toggle('confirm', confirming);
    delBtn.textContent = confirming ? '确认删除？' : '删除';

    if (!state.nodes.length) loadNodesForPreset(benchKey, true);
    if (state.selIdx >= state.nodes.length) state.selIdx = 0;

    syncUndoButtons();
    if (!state.faderDragging) {
      renderPeqRack();
      syncGeqBoard();
    }
    if (document.activeElement !== $('txtIo')) {
      $('txtIo').value = serializeNodesApo(state.nodes);
    }
  }

  /* ========================================================= 动态多槽位网格（奇偶对称） */
  function renderSlotGrid() {
    var grid = $('slotGrid');
    var sig = [
      state.benchScene, state.preset, state.hpPreset, state.editingCustom ? 1 : 0,
      state.slots.map(function (s) { return s.id + ':' + s.name + ':' + (s.conf || ''); }).join(',')
    ].join('|');
    if (sig === state.lastSlotGridSig) return;
    state.lastSlotGridSig = sig;
    grid.innerHTML = '';
    $('slotCount').textContent = state.slots.length + ' / ' + MAX_SLOTS;

    if (state.preset === 'custom') {
      var leg = document.createElement('button');
      leg.type = 'button';
      leg.className = 'slot-card active';
      var lt = document.createElement('div'); lt.className = 'p-top';
      var ln = document.createElement('span'); ln.className = 'p-name'; ln.textContent = '经典自定义';
      var ltag = document.createElement('span'); ltag.className = 'p-tag custom'; ltag.textContent = '旧版';
      lt.appendChild(ln); lt.appendChild(ltag);
      var ld = document.createElement('div'); ld.className = 'p-desc'; ld.textContent = '沿用旧版配置，可另存为命名槽位';
      leg.appendChild(lt); leg.appendChild(ld);
      leg.addEventListener('click', function () { selectPreset('custom', '经典自定义'); });
      grid.appendChild(leg);
    }

    state.slots.forEach(function (s) {
      var key = 'slot:' + s.id;
      var isSpkAct = (state.preset === key);
      var isHpAct = (state.hpPreset === key);
      var isBenchAct = (state.benchScene === 'hp') ? isHpAct : isSpkAct;
      var card = document.createElement('button');
      card.type = 'button';
      card.className = 'slot-card' + (isBenchAct ? ' active' : '');
      card.setAttribute('data-slot', s.id);

      var top = document.createElement('div'); top.className = 'p-top';
      var nm = document.createElement('span'); nm.className = 'p-name'; nm.textContent = s.name;
      top.appendChild(nm);
      if (isSpkAct || isHpAct) {
        var tg = document.createElement('span'); tg.className = 'p-tag custom';
        tg.textContent = (isSpkAct && isHpAct) ? '双场景' : (isHpAct ? '耳机 EQ' : '外放中');
        top.appendChild(tg);
      }
      var desc = document.createElement('div'); desc.className = 'p-desc';
      var parsed = parseEqText(s.conf);
      var onCnt = parsed.filter(function (x) { return x.on !== false; }).length;
      desc.textContent = parsed.length > 0
        ? (onCnt + ' / ' + parsed.length + ' 段启用 · ' + (isBenchAct ? (state.editingCustom ? '编辑中' : '已锁定，点上方编辑') : '点选切换'))
        : ('平直曲线 · ' + (isBenchAct ? (state.editingCustom ? '编辑中' : '点上方编辑调音') : '点选切换'));

      card.appendChild(top);
      card.appendChild(desc);
      card.addEventListener('click', function () { selectPreset(key, s.name); });
      grid.appendChild(card);
    });

    if (state.slots.length < MAX_SLOTS) {
      var add = document.createElement('button');
      add.type = 'button';
      add.className = 'slot-add';
      var plus = document.createElement('span'); plus.className = 'plus-ico'; plus.textContent = '+';
      var txt = document.createElement('span'); txt.textContent = state.slots.length === 0 ? '新建自定义调音' : '新建槽位';
      add.appendChild(plus); add.appendChild(txt);
      if (state.slots.length === 0) {
        var sub = document.createElement('span'); sub.className = 'slot-add-sub'; sub.textContent = '20Hz–20kHz 自由调音';
        add.appendChild(sub);
      }
      add.addEventListener('click', function () { openSlotModal('create', null, 'flat', ''); });
      grid.appendChild(add);
    }
  }

  function highlightPresetCards() {
    var isHp = (state.benchScene === 'hp');
    var cards = $('presetGrid').querySelectorAll('.p-card');
    for (var i = 0; i < cards.length; i++) {
      cards[i].classList.toggle('active', !isHp && cards[i].getAttribute('data-preset') === state.preset);
    }
    renderSlotGrid();
  }

  function selectPreset(presetKey, label) {
    if (state.benchScene === 'hp' && isSlotPreset(presetKey)) {
      selectHpPreset(presetKey, label);
      return;
    }
    var st = (state.data && state.data.status) || {};
    if (st.musicRecommend && !isCustomPreset(presetKey) && presetKey === state.preset && state.benchScene === 'spk') {
      showToast('当前已处于音乐推荐（轻盈原声），如需手动调音请先关闭音乐推荐');
      return;
    }
    if (state.saveTimer) saveNodesNow();
    state.benchScene = 'spk';
    state.delSlotPendingId = null;
    clearTimeout(state.delSlotTimer);
    closeFilterMenu();
    if (presetKey !== state.preset) state.editingCustom = false;
    state.preset = presetKey;
    state.loadedSlotKey = null;
    if (isCustomPreset(presetKey)) loadNodesForPreset(presetKey, true);
    highlightPresetCards();
    renderWorkbench();
    drawCanvas();
    setParam('preset', presetKey, '已切换：' + (label || getPresetLabel(presetKey)));
  }

  /* ========================================================= 弹窗管理 */
  function openModal(id) {
    closeFilterMenu();
    var m = $(id);
    if (!m) return;
    m.classList.remove('hidden');
    document.body.classList.add('modal-open');
  }
  function closeModal(id) {
    var m = $(id);
    if (m) m.classList.add('hidden');
    var allClosed = ['slotModal', 'appModal', 'btCodecModal'].every(function (mid) {
      var el = $(mid);
      return !el || el.classList.contains('hidden');
    });
    if (allClosed) {
      document.body.classList.remove('modal-open');
    }
  }

  function openSlotModal(mode, targetId, tpl, defaultName) {
    state.slotModalMode = mode;
    state.slotModalTargetId = targetId || null;
    state.slotModalTpl = tpl || 'flat';

    var isRename = (mode === 'rename');
    var isSaveAs = (mode === 'saveas');
    $('slotModalTitle').textContent = isRename ? '重命名调音槽位' : (isSaveAs ? '另存为新槽位' : '新建自定义调音');
    $('btnSlotModalConfirm').textContent = isRename ? '保存名称' : '创建并开始调音';
    $('slotTplWrap').classList.toggle('hidden', isRename || isSaveAs);
    $('inSlotName').value = defaultName || '';

    var pills = $('slotTplGrid').querySelectorAll('.tpl-pill');
    for (var i = 0; i < pills.length; i++) {
      pills[i].classList.toggle('active', pills[i].getAttribute('data-tpl') === state.slotModalTpl);
    }

    openModal('slotModal');
    setTimeout(function () { $('inSlotName').focus(); }, 60);
  }

  async function confirmSlotModal() {
    var name = $('inSlotName').value.replace(/[\r\n\t]/g, ' ').trim();
    if (state.slotModalMode === 'rename') {
      if (!name) { showToast('请输入槽位名称', 'warn'); return; }
      var sid = state.slotModalTargetId;
      var slot = findSlot(sid);
      if (!state.bin) {
        if (slot) slot.name = name;
        closeModal('slotModal');
        renderSlotGrid(); renderWorkbench(); renderAppRules();
        showToast('已重命名为：' + name + '（预览）');
        return;
      }
      state.holdPollUntil = Date.now() + 1500;
      var r = await spkeq('slot-rename ' + shArg(sid) + ' ' + shDQuote(toBase64(name)));
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        if (slot) slot.name = name;
        closeModal('slotModal');
        renderSlotGrid(); renderWorkbench(); renderAppRules();
        showToast('已重命名为：' + name);
        setTimeout(function () { refresh(false); }, 450);
      } else {
        showToast('重命名失败：' + (r.stdout || r.stderr), 'err');
      }
      return;
    }

    if (state.slots.length >= MAX_SLOTS) {
      showToast('最多可创建 ' + MAX_SLOTS + ' 个自定义槽位', 'warn');
      return;
    }
    var initNodes = (state.slotModalMode === 'saveas' && state.nodes.length)
      ? cloneNodes(state.nodes)
      : cloneBlueprint(state.slotModalTpl);
    var confTxt = serializeNodesConf(initNodes);
    var finalName = name || ('自定义 ' + (state.slots.length + 1));

    var isHpCreate = (state.benchScene === 'hp');
    if (!state.bin) {
      var nid = 's' + (++state.previewSlotSeq);
      state.slots.push({ id: nid, name: finalName, conf: confTxt });
      if (isHpCreate) state.hpPreset = 'slot:' + nid; else state.preset = 'slot:' + nid;
      state.nodes = initNodes;
      state.selIdx = 0;
      state.loadedSlotKey = 'slot:' + nid;
      state.editingCustom = true;
      resetHistory();
      closeModal('slotModal');
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已新建槽位：' + finalName + '（预览）');
      $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      return;
    }

    state.holdPollUntil = Date.now() + 1800;
    var rc = await spkeq('slot-create "' + toBase64(finalName) + '" "' + toBase64(confTxt) + '"' + (isHpCreate ? ' hp_preset' : ''));
    if (rc.code === 0 && rc.stdout.indexOf('OK ') === 0) {
      var createdId = rc.stdout.trim().split(/\s+/)[1];
      state.slots.push({ id: createdId, name: finalName, conf: confTxt });
      if (isHpCreate) state.hpPreset = 'slot:' + createdId; else state.preset = 'slot:' + createdId;
      state.nodes = initNodes;
      state.selIdx = 0;
      state.loadedSlotKey = 'slot:' + createdId;
      state.editingCustom = true;
      resetHistory();
      closeModal('slotModal');
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      var exitMrNote = rc.stdout.indexOf('music_recommend=0') >= 0 ? '（已退出音乐推荐）' : '';
      showToast((isHpCreate ? ('已新建耳机纯净槽「' + finalName + '」，拖点即可实时调音') : ('已新建「' + finalName + '」，调完点右上角保存即可锁定')) + exitMrNote);
      $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      setTimeout(function () { refresh(false); }, 650);
    } else {
      showToast('新建槽位失败：' + (rc.stdout || rc.stderr), 'err');
    }
  }

  async function handleDeleteActiveSlot() {
    var benchKey = activeBenchPreset();
    var isHpDel = (state.benchScene === 'hp');
    var sid = slotIdOf(benchKey);
    if (!sid) return;
    if (state.delSlotPendingId !== sid) {
      state.delSlotPendingId = sid;
      renderWorkbench();
      showToast('再次点击「确认删除？」将移除该槽位及对应应用规则', 'warn');
      clearTimeout(state.delSlotTimer);
      state.delSlotTimer = setTimeout(function () {
        state.delSlotPendingId = null;
        renderWorkbench();
      }, 4000);
      return;
    }
    clearTimeout(state.delSlotTimer);
    state.delSlotPendingId = null;

    var slot = findSlot(sid);
    var delName = slot ? slot.name : sid;
    var dropKey = 'slot:' + sid;

    if (!state.bin) {
      state.slots = state.slots.filter(function (x) { return x.id !== sid; });
      state.appRules = state.appRules.filter(function (x) { return x.target !== dropKey; });
      if (state.preset === dropKey) state.preset = 'k1_evo';
      if (state.hpPreset === dropKey) state.hpPreset = 'hp_custom';
      state.editingCustom = false;
      state.loadedSlotKey = null;
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已删除槽位：' + delName + '（预览）');
      return;
    }

    state.holdPollUntil = Date.now() + 1800;
    var rd = await spkeq('slot-delete ' + shArg(sid));
    if (rd.code === 0 && rd.stdout.indexOf('OK') === 0) {
      state.slots = state.slots.filter(function (x) { return x.id !== sid; });
      state.appRules = state.appRules.filter(function (x) { return x.target !== dropKey; });
      if (state.preset === dropKey) state.preset = 'k1_evo';
      if (state.hpPreset === dropKey) state.hpPreset = 'hp_custom';
      state.editingCustom = false;
      state.loadedSlotKey = null;
      highlightPresetCards(); renderWorkbench(); renderAppRules(); drawCanvas();
      showToast('已删除「' + delName + '」' + (isHpDel ? '' : '，切回 K1 进化版'));
      setTimeout(function () { refresh(false); }, 650);
    } else {
      showToast('删除失败：' + (rd.stdout || rd.stderr), 'err');
    }
  }

  /* ========================================================= 应用专属音效 UI */
  function fillTargetSelect(sel, selectedVal) {
    sel.innerHTML = '';
    var gBuiltin = document.createElement('optgroup');
    gBuiltin.label = '内置预设';
    BUILTIN_PRESETS.forEach(function (p) {
      var o = document.createElement('option');
      o.value = p.id; o.textContent = p.name;
      gBuiltin.appendChild(o);
    });
    sel.appendChild(gBuiltin);

    if (state.slots.length > 0) {
      var gSlots = document.createElement('optgroup');
      gSlots.label = '我的调音槽位';
      state.slots.forEach(function (s) {
        var o = document.createElement('option');
        o.value = 'slot:' + s.id; o.textContent = s.name;
        gSlots.appendChild(o);
      });
      sel.appendChild(gSlots);
    }

    if (selectedVal === 'custom') {
      var oLeg = document.createElement('option');
      oLeg.value = 'custom'; oLeg.textContent = '经典自定义';
      sel.appendChild(oLeg);
    }

    var gSpecial = document.createElement('optgroup');
    gSpecial.label = '直出模式';
    var oBp = document.createElement('option');
    oBp.value = 'bypass'; oBp.textContent = '原厂直出（暂停音效）';
    gSpecial.appendChild(oBp);
    sel.appendChild(gSpecial);

    sel.value = selectedVal || 'k1_evo';
    if (!sel.value) sel.value = 'k1_evo';
  }

  function renderAppRules() {
    var st = (state.data && state.data.status) || {};
    var activePkg = st.activeAppPkg || '';
    $('swAppAuto').checked = state.appAuto;
    $('appRulesBody').classList.toggle('paused', !state.appAuto);

    var pill = $('appLivePill');
    if (activePkg && state.appAuto) {
      var isBp = (st.activeAppTarget === 'bypass');
      var fTag = frameLabel(Number(st.activeAppFrameMs || 0));
      var vTag = (st.activeAppVolPct != null && Number(st.activeAppVolPct) >= 0) ? ('音量 ' + st.activeAppVolPct + '%') : '';
      var mTag = mbcModeLabel(st.activeAppMbcMode || '');
      var bTag = btModeLabel(st.activeAppBtMode || '');
      $('appLiveText').textContent = '正在生效：' + (st.activeAppLabel || activePkg)
        + ' → ' + getPresetLabel(st.activeAppTarget)
        + (vTag ? (' · ' + vTag) : '')
        + (mTag ? (' · ' + mTag) : '')
        + (bTag ? (' · ' + bTag) : '')
        + (fTag ? (' · ' + fTag) : '');
      pill.className = 'app-live-pill' + (isBp ? ' bypass' : '');
    } else {
      pill.classList.add('hidden');
    }

    var box = $('appRuleList');
    if (document.activeElement && box.contains(document.activeElement) && document.activeElement.tagName === 'SELECT') {
      return;
    }
    var rulesSig = [
      state.appAuto ? 1 : 0, activePkg, state.preset,
      state.slots.map(function (s) { return s.id + ':' + s.name; }).join(','),
      state.appRules.map(function (r) {
        return [r.pkg, r.target, r.frameMs, r.label, r.volPct, r.mbcMode, r.btMode, r.dapProfile].join(':');
      }).join(';')
    ].join('|');
    if (rulesSig === state.lastAppRulesSig) return;
    state.lastAppRulesSig = rulesSig;
    box.innerHTML = '';

    if (!state.appRules.length) {
      var empty = document.createElement('div');
      empty.className = 'app-empty';
      empty.textContent = '暂未设置专属应用 · 可为音乐、听书、视频或游戏单独指定音效';
      box.appendChild(empty);
      return;
    }

    state.appRules.forEach(function (r) {
      var row = document.createElement('div');
      var isHit = (state.appAuto && activePkg && activePkg === r.pkg);
      row.className = 'app-rule-row' + (isHit ? ' matching' : '');

      var top = document.createElement('div'); top.className = 'arr-top';
      var idWrap = document.createElement('div'); idWrap.className = 'arr-id';
      var av = document.createElement('span'); av.className = 'app-avatar'; av.textContent = avatarChar(r.label || r.pkg);
      var meta = document.createElement('div'); meta.className = 'app-meta';
      var nl = document.createElement('div'); nl.className = 'app-name-line';
      var nm = document.createElement('span'); nm.className = 'app-name'; nm.textContent = r.label || r.pkg;
      nl.appendChild(nm);
      if (isHit) {
        var mb = document.createElement('span'); mb.className = 'match-badge'; mb.textContent = '生效中';
        nl.appendChild(mb);
      }
      var pk = document.createElement('div'); pk.className = 'app-pkg'; pk.textContent = r.pkg;
      meta.appendChild(nl); meta.appendChild(pk);
      idWrap.appendChild(av); idWrap.appendChild(meta);

      var del = document.createElement('button');
      del.type = 'button'; del.className = 'row-del-btn';
      del.setAttribute('aria-label', '删除规则'); del.textContent = '✕';
      del.addEventListener('click', function () { deleteAppRule(r.pkg, r.label); });
      top.appendChild(idWrap); top.appendChild(del);

      var rVol = (r.volPct != null && Number(r.volPct) >= 0) ? Number(r.volPct) : -1;
      var rMbc = r.mbcMode || '';
      var rBt = r.btMode || '';
      var showFrame = isCompatFrameUiVisible();
      var ctrls = document.createElement('div');
      ctrls.className = 'arr-controls' + (showFrame ? '' : ' no-frame');
      var selT = document.createElement('select'); selT.className = 'pill-select';
      fillTargetSelect(selT, r.target);

      var selF = document.createElement('select');
      selF.className = 'pill-select compact' + (showFrame ? '' : ' hidden');
      [[0, '延迟：跟随'], [10, '低延迟'], [20, '均衡'], [40, '高解析']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = String(pair[0]); o.textContent = pair[1];
        selF.appendChild(o);
      });
      selF.value = String(r.frameMs || 0);

      var selV = document.createElement('select'); selV.className = 'pill-select compact';
      var volOpts = [[-1, '音量：跟随'], [20, '音量 20%'], [30, '音量 30%'], [40, '音量 40%'],
        [50, '音量 50%'], [60, '音量 60%'], [70, '音量 70%'], [80, '音量 80%'], [90, '音量 90%'], [100, '音量 100%']];
      if (rVol >= 0 && !volOpts.some(function (x) { return x[0] === rVol; })) volOpts.push([rVol, '音量 ' + rVol + '%']);
      volOpts.forEach(function (pair) {
        var o = document.createElement('option');
        o.value = String(pair[0]); o.textContent = pair[1];
        selV.appendChild(o);
      });
      selV.value = String(rVol);

      var selM = document.createElement('select'); selM.className = 'pill-select compact';
      [['', '动态：跟随'], ['standard', '动态：标准'], ['night', '动态：夜间'], ['cinema', '动态：影院']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = pair[0]; o.textContent = pair[1];
        selM.appendChild(o);
      });
      selM.value = rMbc;

      var selB = document.createElement('select'); selB.className = 'pill-select compact';
      [['', '蓝牙：跟随'], ['lowlat', '蓝牙：低延迟'], ['hires', '蓝牙：高音质']].forEach(function (pair) {
        var o = document.createElement('option');
        o.value = pair[0]; o.textContent = pair[1];
        selB.appendChild(o);
      });
      selB.value = rBt;
      var selD = $('selAssignDap').cloneNode(true);
      selD.removeAttribute('id');
      selD.value = r.dapProfile >= 0 ? String(r.dapProfile) : '';
      selD.addEventListener('change',saveRow);

      function saveRow() {
        upsertAppRule(r.pkg, selT.value, Number(selF.value), r.label || r.pkg, Number(selV.value), selM.value, selB.value, selD.value);
      }
      selT.addEventListener('change', saveRow);
      selF.addEventListener('change', saveRow);
      selV.addEventListener('change', saveRow);
      selM.addEventListener('change', saveRow);
      selB.addEventListener('change', saveRow);

      ctrls.appendChild(selT); ctrls.appendChild(selF);
      ctrls.appendChild(selV); ctrls.appendChild(selM); ctrls.appendChild(selD); ctrls.appendChild(selB);
      row.appendChild(top); row.appendChild(ctrls);
      box.appendChild(row);
    });
  }

  async function upsertAppRule(pkg, target, frameMs, label, volPct, mbcMode, btMode, dapProfile) {
    var cleanLabel = String(label || pkg).replace(/[\r\n\t]/g, ' ').trim() || pkg;
    var fm = (frameMs === 10 || frameMs === 20 || frameMs === 40) ? frameMs : 0;
    var vp = (volPct != null && Number(volPct) >= 0 && Number(volPct) <= 100) ? Math.round(Number(volPct)) : -1;
    var mm = (mbcMode === 'standard' || mbcMode === 'night' || mbcMode === 'cinema') ? mbcMode : '';
    var bm = (btMode === 'lowlat' || btMode === 'hires') ? btMode : '';
    var dp = /^[0-7]$/.test(String(dapProfile)) ? Number(dapProfile) : -1;
    var item = { dapProfile: dp, pkg: pkg, target: target, frameMs: fm, label: cleanLabel, volPct: vp, mbcMode: mm, btMode: bm };

    function updateLocal() {
      var found = false;
      for (var i = 0; i < state.appRules.length; i++) {
        if (state.appRules[i].pkg === pkg) {
          state.appRules[i] = item;
          found = true; break;
        }
      }
      if (!found) state.appRules.push(item);
    }

    if (!state.bin) {
      updateLocal(); renderAppRules();
      showToast(cleanLabel + ' → ' + getPresetLabel(target) + '（预览）');
      return true;
    }

    state.holdPollUntil = Date.now() + 1500;
    var r = await spkeq('app-set ' + shDQuote(pkg) + ' ' + shDQuote(target) + ' ' + shArg(fm) + ' ' + shDQuote(toBase64(cleanLabel)) + ' ' + shArg(vp) + ' ' + shDQuote(mm || 'follow') + ' ' + shDQuote(bm || 'follow') + ' ' + shDQuote(dp >= 0 ? dp : 'follow'));
    if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
      updateLocal(); renderAppRules();
      showToast('已设置：' + cleanLabel + ' → ' + getPresetLabel(target));
      setTimeout(function () { refresh(false); }, 550);
      return true;
    }
    showToast('保存规则失败：' + (r.stdout || r.stderr), 'err');
    return false;
  }

  async function deleteAppRule(pkg, label) {
    if (!state.bin) {
      state.appRules = state.appRules.filter(function (x) { return x.pkg !== pkg; });
      renderAppRules();
      showToast('已移除：' + (label || pkg) + '（预览）');
      return;
    }
    state.holdPollUntil = Date.now() + 1500;
    var r = await spkeq('app-del ' + shDQuote(pkg));
    if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
      state.appRules = state.appRules.filter(function (x) { return x.pkg !== pkg; });
      renderAppRules();
      showToast('已移除「' + (label || pkg) + '」专属音效');
      setTimeout(function () { refresh(false); }, 500);
    } else {
      showToast('移除失败：' + (r.stdout || r.stderr), 'err');
    }
  }

  /* ========================================================= 应用搜索选择器弹窗 */
  async function loadInstalledApps(forceRefresh) {
    if (state.appsLoading) return;
    if (!forceRefresh && Array.isArray(state.appsList) && state.appsList.length > 0) {
      renderAppPickerList(); return;
    }
    state.appsLoading = true;
    $('appPickCount').textContent = forceRefresh ? '正在重新扫描已安装应用…' : '正在读取应用列表…';
    $('appPickerList').innerHTML = '<div class="app-empty" style="margin-top:24px">正在读取手机上的应用列表，首次约需 1–3 秒…</div>';

    if (!state.bin) {
      state.appsList = MOCK_APPS.slice();
      state.appsLoading = false;
      renderAppPickerList();
      return;
    }

    var res = await spkeq(forceRefresh ? 'apps-refresh' : 'apps', 15000);
    state.appsLoading = false;
    if (res.code === 0 && res.stdout) {
      try {
        var parsed = JSON.parse(res.stdout);
        if (Array.isArray(parsed)) {
          state.appsList = parsed;
          renderAppPickerList();
          if (forceRefresh) showToast('已刷新，共读取 ' + parsed.length + ' 个应用');
          return;
        }
      } catch (_) {}
    }
    state.appsList = [];
    $('appPickCount').textContent = '读取失败，请点击右上角刷新重试';
    $('appPickerList').innerHTML = '<div class="app-empty" style="margin-top:24px">未能获取应用列表，请点击「↻ 刷新」重试</div>';
  }

  function renderAppPickerList() {
    var list = state.appsList || [];
    var q = $('inAppSearch').value.trim().toLowerCase();
    $('btnClearSearch').classList.toggle('hidden', !q);
    $('btnToggleSysApps').classList.toggle('active', state.showSysApps);

    var ruleMap = {};
    state.appRules.forEach(function (r) { ruleMap[r.pkg] = r; });

    var filtered = list.filter(function (a) {
      if (q) {
        return (a.n && a.n.toLowerCase().indexOf(q) >= 0)
            || (a.p && a.p.toLowerCase().indexOf(q) >= 0);
      }
      return state.showSysApps || !a.s;
    });

    $('appPickCount').textContent = q
      ? ('匹配到 ' + filtered.length + ' 个应用')
      : ('显示 ' + filtered.length + ' / ' + list.length + ' 个应用');

    var box = $('appPickerList');
    box.innerHTML = '';

    if (!filtered.length) {
      var empty = document.createElement('div');
      empty.className = 'app-empty';
      empty.style.marginTop = '24px';
      empty.textContent = q ? ('没有找到包含「' + $('inAppSearch').value.trim() + '」的应用') : '暂无可显示应用，可尝试点击「显示系统应用」或「刷新」';
      box.appendChild(empty);
      return;
    }

    var frag = document.createDocumentFragment();
    filtered.forEach(function (a) {
      var bound = ruleMap[a.p];
      var isSel = state.pickedApp && state.pickedApp.p === a.p;
      var btn = document.createElement('button');
      btn.type = 'button';
      btn.className = 'app-pick-row' + (isSel ? ' selected' : '');

      var left = document.createElement('div'); left.className = 'arr-id';
      var av = document.createElement('span'); av.className = 'app-avatar'; av.textContent = avatarChar(a.n || a.p);
      var meta = document.createElement('div'); meta.className = 'app-meta';
      var nm = document.createElement('div'); nm.className = 'app-name'; nm.textContent = a.n || a.p;
      var pk = document.createElement('div'); pk.className = 'app-pkg'; pk.textContent = a.p;
      meta.appendChild(nm); meta.appendChild(pk);
      left.appendChild(av); left.appendChild(meta);
      btn.appendChild(left);

      if (bound) {
        var tag = document.createElement('span'); tag.className = 'app-pick-tag bound';
        tag.textContent = getPresetLabel(bound.target);
        btn.appendChild(tag);
      } else if (a.s) {
        var stag = document.createElement('span'); stag.className = 'app-pick-tag'; stag.textContent = '系统';
        btn.appendChild(stag);
      }

      btn.addEventListener('click', function () {
        state.pickedApp = a;
        $('assignAppName').textContent = a.n || a.p;
        $('assignAppPkg').textContent = a.p;
        fillTargetSelect($('selAssignTarget'), bound ? bound.target : (isCustomPreset(state.preset) ? state.preset : 'k1_evo'));
        $('selAssignFrame').value = String(bound ? (bound.frameMs || 0) : 0);
        var bVol = (bound && bound.volPct != null && Number(bound.volPct) >= 0) ? String(Math.round(Number(bound.volPct))) : '-1';
        var selVol = $('selAssignVol');
        if (bVol !== '-1' && !Array.prototype.some.call(selVol.options, function (o) { return o.value === bVol; })) {
          var customOpt = document.createElement('option');
          customOpt.value = bVol;
          customOpt.textContent = bVol + '%';
          selVol.appendChild(customOpt);
        }
        selVol.value = bVol;
        $('selAssignMbc').value = (bound && bound.mbcMode) ? bound.mbcMode : '';
        $('selAssignDap').value = bound && bound.dapProfile >= 0 ? String(bound.dapProfile) : '';
        if ($('selAssignBtMode')) $('selAssignBtMode').value = (bound && bound.btMode) ? bound.btMode : '';
        $('appAssignBar').classList.remove('hidden');
        renderAppPickerList();
      });
      frag.appendChild(btn);
    });
    box.appendChild(frag);
  }

  function openAppPicker() {
    state.pickedApp = null;
    $('inAppSearch').value = '';
    $('btnClearSearch').classList.add('hidden');
    $('appAssignBar').classList.add('hidden');
    openModal('appModal');
    loadInstalledApps(false);
    setTimeout(function () { $('inAppSearch').focus(); }, 100);
  }

  /* ========================================================= 主 UI 状态同步 */
  var ROUTE_ZH = {
    speaker: '内置扬声器', speaker_safe: '安全扬声器', bt_a2dp: '蓝牙耳机',
    ble_headset: '蓝牙 LE 耳机', bt_sco: '蓝牙通话', usb_headset: 'USB 耳机',
    usb_device: 'USB 解码/小尾巴', wired_headset: '有线耳麦', wired_headphones: '有线耳机',
    earpiece: '听筒', unknown: '内置扬声器'
  };
  var PA_ZH = {
    stock: '原厂未开启', active: '硬件增压中', standby_bypass: '耳机避让待机',
    low_batt_fallback: '低电自动回退原厂', watchdog_tripped: '过载保护已熔断',
    unavailable: '未检测到功放', write_failed: '写入未通过'
  };

  function isCompatFrameUiVisible() {
    var st = (state.data && state.data.status) || null;
    if (!st) return false;
    return st.engineMode === 'fft' || st.activeEngine === 'compat_fft' || !!st.nativeFused || st.nativeAvailable === false;
  }

  function syncFrameModeVisibility() {
    var show = isCompatFrameUiVisible();
    $('frameModeWrap').classList.toggle('hidden', !show);
    var af = $('selAssignFrame');
    if (af) {
      af.classList.toggle('hidden', !show);
      if (af.parentElement) af.parentElement.classList.toggle('no-frame', !show);
    }
  }

  function overlayEngineConf(st, confText) {
    if (!confText || typeof confText !== 'string') return st;
    var out = Object.assign({}, st);
    var map = {
      preset: ['preset', 's'], engine_mode: ['engineMode', 's'], mbc_mode: ['mbcMode', 's'],
      hp_preset: ['hpPreset', 's'],
      drive: ['drive', 'i'], vbass: ['vbass', 'i'], width: ['width', 'i'],
      hpf_hz: ['hpfHz', 'i'], frame_ms: ['frameMs', 'i'], pa_drive: ['paDrive', 'i'],
      mbc: ['mbc', 'b'], deesser: ['deesser', 'b'], vol_adapt: ['volAdapt', 'b'], asym: ['asym', 'b'],
      smooth_custom: ['smoothCustom', 'b'], app_auto: ['appAuto', 'b'],
      notify_status: ['notifyStatus', 'b'],
      music_recommend: ['musicRecommend', 'b'], music_keep_dolby: ['musicKeepDolby', 'b'],
      music_hp_mode: ['musicHpMode', 's'],
      speaker_dap_guard: ['speakerDapGuard', 'b'], dolby_scene_auto: ['dolbySceneAuto', 'b'], dolby_split_hp: ['dolbySplitHp','b'], dolby_per_bt: ['dolbyPerBt','b'], bt_auto_restore: ['btAutoRestore', 'b'],
      bt_smart_abr: ['btSmartAbr', 'b'], hp_eq_on: ['hpEqOn', 'b'],
      bal_port: ['balPort', 'f'], bal_land: ['balLand', 'f'],
      bass_trim: ['bassTrim', 'f'], mid_trim: ['midTrim', 'f'], treble_trim: ['trebleTrim', 'f']
    };
    var lines = confText.split(/\r?\n/);
    for (var i = 0; i < lines.length; i++) {
      var ln = lines[i].trim();
      if (!ln || ln.charAt(0) === '#') continue;
      var eq = ln.indexOf('=');
      if (eq <= 0) continue;
      var k = ln.slice(0, eq).trim(), v = ln.slice(eq + 1).trim();
      var spec = map[k];
      if (!spec) continue;
      if (spec[1] === 's') out[spec[0]] = v;
      else if (spec[1] === 'b') out[spec[0]] = (v !== '0' && v.toLowerCase() !== 'false' && v.toLowerCase() !== 'off');
      else if (spec[1] === 'i') { var iv = parseInt(v, 10); if (!isNaN(iv)) out[spec[0]] = iv; }
      else if (spec[1] === 'f') { var fv = parseFloat(v); if (!isNaN(fv)) out[spec[0]] = fv; }
    }
    return out;
  }

  var musicBusy = false;
  function resolveMusicHpMode(st) {
    if (st && (st.musicHpMode === 'spatial' || st.musicHpMode === 'direct' || st.musicHpMode === 'keep')) {
      return st.musicHpMode;
    }
    return (st && st.musicKeepDolby) ? 'keep' : 'spatial';
  }
  function renderMusic(st, running, off) {
    var on = !!st.musicRecommend;
    var hpMode = resolveMusicHpMode(st);
    var auto = st.dolbySceneAuto !== false, db = st.dolby || {};
    $('musicBox').classList.toggle('is-on', on);
    $('swMusic').checked = on;
    $('swMusic').disabled = !running || musicBusy;
    var rendererTitle = db.atmosRenderer ? '杜比全景声' : '系统空间音频';
    if ($('segMusicHpMode')) {
      $('segMusicHpMode').querySelector('[data-val="direct"]').textContent = rendererTitle;
      setSeg('segMusicHpMode', hpMode);
      $('segMusicHpMode').classList.toggle('disabled', !running || !auto || musicBusy);
    }
    if ($('musicHpModeHint')) {
      var hints = {
        spatial: '推荐 · 手机端零染色杜比虚拟环绕，自动避开蓝牙冲突',
        direct: '双声道直出 + 自动开启' + rendererTitle,
        keep: '不自动干预杜比与空间音频，按你自己的设置运行'
      };
      $('musicHpModeHint').textContent = !auto ? '需开启「外放 / 耳机独立记忆」' : (hints[hpMode] || hints.spatial);
    }
    $('musicBadge').textContent = !running ? '服务未运行' : !on ? '已关闭' : off ? '总开关已关闭' : '已开启';
    var msg = '外放轻盈原声 · 耳机杜比虚拟环绕';
    if (on && off) {
      msg = '总开关已关闭 · 杜比按独立开关运行';
    } else {
      if (on) {
        if (st.reason === 'CALL_MODE' || st.reason === 'ROUTE_UNKNOWN') msg = '当前暂停处理';
        else if (st.externalRoute) msg = '耳机 · 已暂停独立 EQ';
        else msg = '外放 · 轻盈原声 · ' + (st.activeEngine === 'native_iir' ? '原生 IIR' :
            st.activeEngine === 'compat_fft' ? '兼容 FFT' : '等待引擎');
      }
      if (!auto) {
        msg += ' · 场景记忆关闭，保留个人杜比';
      } else if (hpMode === 'keep') {
        msg += ' · 沿用个人杜比';
      } else if (hpMode === 'spatial') {
        if (!on) msg += ' · 启用后外放直出、耳机杜比虚拟环绕';
        else if (st.externalRoute) {
          msg += (db.completeRead && db.dsOn && db.hvEnabled && !db.spatEnabled)
            ? ' · 杜比虚拟环绕生效中' : ' · 正在对齐杜比虚拟环绕';
        } else {
          msg += (!db.completeRead || db.dsOn || db.gameDapEnabled) ? ' · 外放杜比旁路未确认' : ' · 外放杜比已暂停';
        }
      } else {
        if (!on) msg += ' · 启用后双声道直出 + ' + rendererTitle;
        else if (!db.completeRead || db.dsOn || db.gameDapEnabled || st.reason === 'ROUTE_UNKNOWN') msg += ' · 杜比旁路未确认';
        else msg += st.externalRoute ? ' · 双声道直出 + ' + rendererTitle + '就绪' : ' · 杜比已暂停';
      }
    }
    $('musicState').textContent = msg;
  }
  async function changeMusic(key, val) {
    if (!state.bin) {
      if (key === 'music_hp_mode' && $('segMusicHpMode')) setSeg('segMusicHpMode', String(val));
      $('musicBox').classList.toggle('is-on', $('swMusic').checked);
      $('musicBadge').textContent = $('swMusic').checked ? '预览开启' : '已关闭';
      $('musicState').textContent = '预览模式 · 未写入设备';
      return;
    }
    if (musicBusy) return;
    musicBusy = true;
    state.actionSeq++;
    $('swMusic').disabled = true;
    if ($('segMusicHpMode')) $('segMusicHpMode').classList.add('disabled');
    if (key === 'music_hp_mode' && $('segMusicHpMode')) setSeg('segMusicHpMode', String(val));
    state.holdPollUntil = Date.now() + 5000;
    try {
      var cmd, field, expected;
      if (key === 'music_hp_mode') {
        var modeVal = String(val);
        cmd = 'set-multi music_hp_mode=' + modeVal + ' music_keep_dolby=' + (modeVal === 'keep' ? '1' : '0');
        field = 'musicHpMode';
        expected = modeVal;
      } else {
        var bVal = !!val;
        cmd = 'set ' + key + ' ' + (bVal ? '1' : '0');
        field = key === 'music_recommend' ? 'musicRecommend' : 'musicKeepDolby';
        expected = bVal;
      }
      var r = await spkeq(cmd);
      if (r.code || !/^OK /.test(r.stdout)) throw new Error(r.stdout || r.stderr || '写入失败');
      var waits = [100, 140, 180, 220, 260, 320, 380, 420];
      for (var i = 0; i < waits.length; i++) {
        await new Promise(function (resolve) { setTimeout(resolve, waits[i]); });
        var reply = await spkeq('get --lite');
        if (reply.code) continue;
        var bundle = null;
        try { bundle = JSON.parse(reply.stdout); } catch (_) { continue; }
        if (bundle && bundle.running && bundle.status && bundle.status[field] === expected) {
          state.holdPollUntil = 0;
          renderBundle(bundle);
          return;
        }
      }
      throw new Error('已写入，服务尚未确认');
    } catch (e) {
      showToast(String(e.message || e), 'err');
      await refresh(false, true);
    } finally {
      state.holdPollUntil = 0;
      musicBusy = false;
      var current = state.data || {};
      renderMusic(current.status || {}, current.running, current.masterOff);
    }
  }

  function renderBundle(bundle) {
    state.data = bundle;
    var running = !!bundle.running;
    var st = running ? (bundle.status || {}) : overlayEngineConf(bundle.status || {}, bundle.engineConf);
    var off = !!bundle.masterOff;
    var active = running && !off && !!st.active;
    renderMusic(st, running, off);

    if (Array.isArray(bundle.slots)) state.slots = bundle.slots;
    if (Array.isArray(bundle.appRules)) state.appRules = bundle.appRules;
    if (typeof bundle.customConf === 'string') state.legacyConf = bundle.customConf;
    if (bundle.hpConf != null) state.hpConfText = String(bundle.hpConf || '');
    state.appAuto = (st.appAuto !== false);
    state.abComparing = off;

    // The module version is independent of the unchanged DynEqService engine.
    if (st.version) $('verTag').title = 'DynEqService ' + st.version;

    var dot = $('statusDot'), pBtn = $('btnMaster'), abBtn = $('btnAB');
    var isNativeLive = (st.activeEngine === 'native_iir');
    var nativeName = st.limEnabled === false ? '原生 IIR · 限幅关闭' : '原生 IIR · 1.5 ms';
    if (st.nativeFlow === 'stalled') nativeName += ' · 帧计数停滞';
    if (st.nativeFlow === 'processing') nativeName += ' · 处理中';
    var engShort = isNativeLive ? nativeName : ('系统兼容 · ' + (st.effectiveFrameMs || st.frameMs || 20) + ' ms');
    if (!running) {
      dot.className = 'dot off'; pBtn.className = 'power-btn off'; $('masterTxt').textContent = '已停止';
      $('statusSub').textContent = '音效服务未运行，点击右上角开启';
    } else if (off) {
      dot.className = 'dot off'; pBtn.className = 'power-btn off'; $('masterTxt').textContent = '已关闭';
      $('statusSub').textContent = state.abComparing ? 'DSP 旁路对比中 · 杜比保持原设置' : 'DSP 已暂停，杜比按独立开关运行';
    } else if (st.reason === 'MUSIC_DIRECT') {
      dot.className = 'dot on'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '音乐推荐 · 耳机 EQ 已旁路';
    } else if (st.reason === 'ROUTE_UNKNOWN') {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '正在确认播放设备 · DSP 暂停';
    } else if (st.reason === 'CALL_MODE') {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '通话 / 语音通话中 · 已自动旁路原厂直出';
    } else if (st.reason === 'APP_BYPASS' && st.activeAppPkg) {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '正在播放 ' + (st.activeAppLabel || st.activeAppPkg) + ' · DSP 旁路';
    } else if (!active) {
      dot.className = 'dot bypass'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = '检测到 ' + (ROUTE_ZH[st.routeName] || '外部音频') + '，已自动避让';
    } else if (st.activeAppPkg) {
      dot.className = 'dot on'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = (st.activeAppLabel || st.activeAppPkg) + ' → ' + getPresetLabel(st.activeAppTarget) + ' · ' + engShort;
    } else {
      dot.className = 'dot on'; pBtn.className = 'power-btn on'; $('masterTxt').textContent = '开启';
      $('statusSub').textContent = st.externalRoute
        ? ('纯净 EQ · ' + (ROUTE_ZH[st.routeName] || '外接音频') + '（已跳过扬声器校准）')
        : ('生效中 · ' + engShort);
    }

    var cb = $('conflictBanner');
    if (cb) {
      var conflicts = Array.isArray(bundle.conflicts) ? bundle.conflicts.filter(Boolean) : [];
      if (conflicts.length > 0 && running && !off) {
        cb.textContent = '检测到第三方全局音效同时挂载（' + conflicts.join('、') + '），与本模块叠加可能导致破音，建议停用后再试';
        cb.classList.remove('hidden');
      } else {
        cb.classList.add('hidden');
      }
    }

    abBtn.classList.toggle('comparing', off);
    abBtn.textContent = off ? '切回调音' : '旁路对比';

    var curPreset = st.preset || 'k1_evo';
    var curHpPreset = st.hpPreset || 'hp_custom';
    if (!state.benchSceneInited) {
      state.benchSceneInited = true;
      if (st.externalRoute && st.hpEqOn) state.benchScene = 'hp';
    }
    if (Date.now() < state.holdPollUntil) {
      if (curPreset !== state.preset) curPreset = state.preset;
      if (curHpPreset !== state.hpPreset) curHpPreset = state.hpPreset;
    }
    var prevBenchKey = activeBenchPreset();
    state.preset = curPreset;
    state.hpPreset = curHpPreset;
    var nextBenchKey = activeBenchPreset();
    var presetChanged = (nextBenchKey !== prevBenchKey);
    if (presetChanged) state.editingCustom = false;
    if (isCustomPreset(nextBenchKey) && state.draggingIdx < 0 && !state.faderDragging && !state.saveTimer) {
      if (presetChanged || state.loadedSlotKey !== nextBenchKey) {
        loadNodesForPreset(nextBenchKey, true);
      }
    }
    highlightPresetCards();
    renderAppRules();

    setSeg('segDrive', String(st.drive != null ? st.drive : 1));
    setSeg('segFrame', String(st.frameMs || 20));
    setSeg('segMbcMode', st.mbcMode || 'standard');
    setSeg('segEngine', st.engineMode || 'auto');
    setRange('slBass', 'valBass', st.bassTrim || 0, ' dB', false);
    setRange('slMid', 'valMid', st.midTrim || 0, ' dB', false);
    setRange('slTreble', 'valTreble', st.trebleTrim || 0, ' dB', false);
    setRange('slHpf', 'valHpf', st.hpfHz != null ? st.hpfHz : 115, ' Hz', true);

    var vb = (st.vbass != null) ? Number(st.vbass) : 50;
    var wd = (st.width != null) ? Number(st.width) : 60;
    if (document.activeElement !== $('slVbass')) $('slVbass').value = vb;
    if (document.activeElement !== $('slWidth')) $('slWidth').value = wd;
    paintRange($('slVbass'));
    paintRange($('slWidth'));
    $('valVbass').textContent = vb <= 0 ? '已关闭' : (Math.round(vb) + '%');
    $('valWidth').textContent = wd <= 0 ? '已关闭' : (Math.round(wd) + '%' + (isNativeLive && !st.isLandscape ? ' (待机)' : ''));
    var isExtLive = !!st.externalRoute;
    $('nativeFxBox').classList.toggle('inactive', isExtLive || (running && !isNativeLive && st.activeEngine === 'compat_fft'));
    $('nativeFxPill').textContent = isExtLive ? '耳机已跳过' : (isNativeLive ? '原生 IIR' : '需原生引擎');
    $('tagVbass').className = 'mini-tag' + (!isExtLive && isNativeLive && vb > 0 ? ' live' : '');
    $('tagWidth').className = 'mini-tag' + (!isExtLive && isNativeLive && wd > 0 && st.isLandscape ? ' live' : '');
    $('tagVbass').textContent = isExtLive ? '已跳过' : (isNativeLive ? (vb > 0 ? '生效中' : '已关') : '未激活');
    $('tagWidth').textContent = isExtLive ? '已跳过' : (isNativeLive ? (wd <= 0 ? '已关' : (st.isLandscape ? '横屏生效' : '竖屏收回')) : '未激活');

    var bp = (st.balPort != null) ? Number(st.balPort) : 0;
    var bl = st.musicRecommend && st.effectiveBalLand != null
      ? Number(st.effectiveBalLand) : Number(st.balLand || 0);
    if (document.activeElement !== $('slBalPort')) $('slBalPort').value = bp;
    if (document.activeElement !== $('slBalLand')) $('slBalLand').value = bl;
    paintRange($('slBalPort'));
    paintRange($('slBalLand'));
    $('valBalPort').textContent = fmtBalance(bp, false);
    $('valBalLand').textContent = fmtBalance(bl, true);
    $('mbcModeWrap').style.opacity = (st.mbc === false) ? '0.48' : '';
    syncFrameModeVisibility();
    $('btnNativeReset').classList.toggle('hidden', !st.nativeFused);
    $('engineHint').textContent = st.nativeFused
      ? '已触发开机熔断，当前使用系统兼容'
      : (st.engineMode === 'fft'
        ? '已手动切至系统兼容（可随时切回）'
        : (st.nativeAvailable ? '自研低延迟引擎已就绪（1.5 ms）' : '重启后挂载自研引擎，当前使用系统兼容'));
    $('stEngine').textContent = isNativeLive
      ? nativeName
      : (st.activeEngine === 'compat_fft' ? ('系统兼容 (' + (st.effectiveFrameMs || st.frameMs || 20) + ' ms)') : '待机 / 已旁路');

    $('swMbc').checked = st.mbc !== false;
    if ($('swDeesser')) $('swDeesser').checked = st.deesser !== false;
    $('swVolAdapt').checked = st.volAdapt !== false;
    $('swAsym').checked = st.asym !== false;
    if ($('swNotifyStatus')) $('swNotifyStatus').checked = st.notifyStatus !== false;
    var devDisplay = (st.btCodec && st.btCodec.deviceName) || '';
    var blInfo = { daxEnhanced: false };
    // v4.0 杜比全景声实时总控（DAX3 完整 8 情景 + 20段 GEQ + GameDAP + 空间音频全栈）
    var db = st.dolby || {};
    var dbProfNames = { 0: '智能', 1: '影院', 2: '音乐', 3: '自定义', 4: '移动', 5: '随行', 6: '通勤', 7: '旅途' };
    var dbAvail = !!db.available;
    var isHpScene = (db.activeScene === 'headphone' || !!st.externalRoute);
    if ($('dolbyPill')) {
      $('dolbyPill').className = 'dolby-pill' + (dbAvail ? (db.dsOn ? ' live' : ' warn') : '');
      $('dolbyPill').textContent = !dbAvail ? '未连接'
        : (db.dsOn ? ('已开启 · ' + (dbProfNames[db.profile] || db.profileName || ('模式 ' + db.profile))) : '已关闭');
    }
    var isWiredOrUsb = (st.routeName === 'wired_headphones' || st.routeName === 'wired_headset'
      || st.routeName === 'usb_device' || st.routeName === 'usb_headset');
    var is35mm = (st.routeName === 'wired_headphones' || st.routeName === 'wired_headset');
    var wh = st.wiredHiFi || {};
    state.lastWiredHiFi = wh;
    state.lastRouteIsWired = isWiredOrUsb;
    state.lastRouteIs35mm = is35mm;
    state.lastWiredName = st.wiredName || '';
    if ($('dolbyScenePill')) {
      var scEl = $('dolbyScenePill');
      scEl.className = 'dolby-scene-pill' + (isHpScene ? ' hp' : '');
      scEl.style.cursor = '';
      scEl.title = '';
      if (isHpScene) {
        var shortDev = devDisplay.length > 18 ? (devDisplay.slice(0, 17) + '…') : devDisplay;
        scEl.textContent = shortDev || ((st.routeName === 'bt_a2dp' || st.routeName === 'ble_headset') ? '蓝牙耳机场景' : '耳机场景');
      } else {
        scEl.textContent = '外放场景';
      }
    }
    var bt = st.btCodec || {};
    state.lastBtCodec = bt;
    var btCodecName = bt.codec || '';
    var btSrKhz = bt.sampleRate ? ((bt.sampleRate % 1000 === 0) ? (bt.sampleRate / 1000) : (bt.sampleRate / 1000).toFixed(1)) : '';
    var btHiRes = /LHDC|LDAC|aptX HD/i.test(btCodecName) || (bt.sampleRate >= 96000);
    var whSrKhz = wh.sampleRate ? ((wh.sampleRate % 1000 === 0) ? (wh.sampleRate / 1000) : (wh.sampleRate / 1000).toFixed(1)) : '';
    if ($('btCodecPill')) {
      var bcEl = $('btCodecPill');
      if (isHpScene && btCodecName) {
        var bcTxt = btCodecName;
        if (btSrKhz) bcTxt += ' · ' + btSrKhz + 'kHz';
        if (bt.bits) bcTxt += '/' + bt.bits + 'bit';
        if (bt.bitrateKbps > 0) bcTxt += ' · ' + bt.bitrateKbps + 'k';
        var hCls = (bt.linkHealth === 'poor' || bt.linkHealth === 'warn') ? bt.linkHealth : 'good';
        bcEl.textContent = '';
        var dot = document.createElement('span');
        dot.className = 'bt-health-dot ' + hCls;
        bcEl.appendChild(dot);
        bcEl.appendChild(document.createTextNode(bcTxt + ' ▾'));
        bcEl.className = 'bt-codec-pill' + (btHiRes ? ' hires' : '');
      } else if (isHpScene && isWiredOrUsb) {
        var isUsbRoute = (st.routeName === 'usb_device' || st.routeName === 'usb_headset');
        var hiResCap = isUsbRoute ? '44.1~384kHz' : '44.1~192kHz';
        var whTxt = wh.hifiState ? 'Hi-Fi 防重采样' : '有线直通';
        if (whSrKhz) whTxt += ' · ' + whSrKhz + 'kHz' + (wh.bits ? ('/' + wh.bits + 'bit') : '');
        else if (wh.policyHiRes) whTxt += ' · ' + hiResCap;
        bcEl.textContent = '';
        var wDot = document.createElement('span');
        wDot.className = 'bt-health-dot good';
        bcEl.appendChild(wDot);
        bcEl.appendChild(document.createTextNode(whTxt));
        bcEl.className = 'bt-codec-pill' + ((wh.hifiState || wh.policyHiRes || wh.sampleRate >= 88200) ? ' hires' : '');
      } else {
        bcEl.className = 'bt-codec-pill hidden';
      }
    }
    if ($('swHpEqOn')) $('swHpEqOn').checked = !!st.hpEqOn;
    var hpRawTxt = '';
    var hpActiveLabel = '';
    if (isSlotPreset(state.hpPreset)) {
      var hpSlotObj = findSlot(slotIdOf(state.hpPreset));
      hpRawTxt = hpSlotObj ? (hpSlotObj.conf || '') : '';
      hpActiveLabel = hpSlotObj ? hpSlotObj.name : getPresetLabel(state.hpPreset);
    } else {
      hpRawTxt = state.hpConfText || '';
      var hpTitleMatch = hpRawTxt.match(/^#\s*(.+)$/m);
      hpActiveLabel = hpTitleMatch ? hpTitleMatch[1].trim() : '耳机独立槽';
    }
    var hpLines = hpRawTxt.split('\n').filter(function (l) {
      var t = l.trim(); return t && t.charAt(0) !== '#';
    });
    if ($('hpEqQuickRow')) {
      $('hpEqQuickRow').classList.toggle('active', !!st.hpEqOn && hpLines.length > 0);
    }
    if ($('hpEqBadge')) {
      $('hpEqBadge').textContent = hpLines.length > 0
        ? (hpLines.length + ' 段' + (st.hpEqOn ? ' · 生效中' : ' · 已暂停'))
        : '未配置';
    }
    if ($('hpEqSub')) {
      $('hpEqSub').textContent = hpLines.length > 0
        ? (hpActiveLabel + ' · 纯净直通无外放算法')
        : '仅蓝牙/有线耳机生效，与外放完全隔离';
    }
    if ($('swBtAutoRestore')) $('swBtAutoRestore').checked = (st.btAutoRestore !== false);
    if ($('swBtSmartAbr')) $('swBtSmartAbr').checked = !!st.btSmartAbr;
    if ($('swDolbySplitHp')) {
      $('swDolbySplitHp').checked = !!st.dolbySplitHp;
      $('swDolbySplitHp').disabled = st.dolbySceneAuto === false;
      $('swDolbyPerBt').checked = !!st.dolbyPerBt;
      $('swDolbyPerBt').disabled = !st.dolbySplitHp || !st.dolbySceneAuto;
      $('dolbyBtHint').textContent = $('swDolbyPerBt').disabled ? '先开启独立记忆和按连接方式记忆' :
        st.dolbyHpGroup === 'btDevice' ? '当前耳机单独保存。首次调节前沿用蓝牙预设，关闭后返回蓝牙共用设置。' :
        st.dolbyPerBt && st.dolbyHpGroup === 'bluetooth' ? '无法识别单个设备，调节将写入蓝牙共用设置。' : '为每副可识别的蓝牙耳机分别保存杜比情景。';
      var hpGroupName = ({bluetooth:'蓝牙',usb:'USB',wired:'有线'})[st.dolbyHpGroup];
      $('dolbyHpGroupHint').textContent = st.dolbySceneAuto === false ? '开启外放 / 耳机独立记忆后可用' :
        (st.dolbySplitHp && hpGroupName ? '当前使用' + hpGroupName + '预设。同类耳机共用，关闭后恢复共享设置。' :
         '蓝牙、USB、有线分别保存，首次调节前沿用共享设置。');
    }
    if ($('swDolbySceneAuto')) $('swDolbySceneAuto').checked = (st.dolbySceneAuto !== false);
    if ($('btCodecModal') && !$('btCodecModal').classList.contains('hidden')) {
      renderBtCodecModal();
    }
    if ($('dolbySub')) {
      $('dolbySub').textContent = (db.version ? (db.version + ' · ') : '')
        + (!dbAvail
            ? '未检测到杜比引擎 · 请检查当前元模块和挂载状态'
            : st.dolbySceneAuto === false ? '手动模式 · 语音和夜间设置随当前引擎保留，独立预设保持不变'
            : (isHpScene
                ? '蓝牙/USB/有线耳机独立场景 · 按当前杜比配置处理'
                : '外放与耳机独立记忆，切换设备自动同步'));
    }
    var musicHpMode = resolveMusicHpMode(st);
    if ($('dolbySub') && db.appProfile >= 0) $('dolbySub').textContent = '应用情景 · ' + dbProfNames[db.appProfile] + ' · 停止播放后恢复';
    var musicDolbyLocked = (!!st.musicDolbyManaged || !!st.musicBypassDap) && running && !off;
    $('dolbySpeakerQuick').hidden = !dbAvail || isHpScene || ![2,24].includes(st.routeType);
    $('segSpeakerPreset').querySelectorAll('button').forEach(function (b) { b.disabled = musicDolbyLocked; });
    $('swSpeakerGuard').checked = !!st.speakerDapGuard;
    var paused = [st.speakerBassPaused && '虚拟低音', st.speakerWidthPaused && '立体声拓宽'].filter(Boolean);
    $('speakerGuardHint').textContent = paused.length ? '精校引擎已暂停' + paused.join('和') + '，关闭对应杜比效果后恢复'
      : '杜比启用低音或扬声器环绕时，暂时关闭精校引擎中的同类效果。保留限幅和动态保护。';
    if ($('dolbyMusicLockBanner')) {
      $('dolbyMusicLockBanner').classList.toggle('hidden', !musicDolbyLocked);
      if (musicDolbyLocked && $('dolbyMusicLockMsg')) {
        if (isHpScene && db.gamePriority) {
          $('dolbyMusicLockMsg').textContent = db.spatEnabled ? '检测到游戏 5.1.2，等待空间音频让出输出。' : '游戏优先：已临时关闭空间音频，游戏结束后自动恢复。';
        } else if (isHpScene && musicHpMode === 'spatial') {
          $('dolbyMusicLockMsg').textContent = '音乐推荐（杜比虚拟环绕）托管中：已启用手机端零染色杜比耳机虚拟环绕，并自动关闭多声道 Spatializer 确保双声道生效；退出推荐即恢复原样';
        } else if (isHpScene && musicHpMode === 'direct') {
          $('dolbyMusicLockMsg').textContent = '音乐推荐托管中，已暂停耳机 DAP 并开启' + (db.atmosRenderer ? '杜比全景声' : '系统空间音频') + '；如需手动调节请切换为「沿用个人杜比」';
        } else {
          $('dolbyMusicLockMsg').textContent = '音乐推荐已自动暂停外放杜比以防与双扬校准冲突；如需手动调节请切换为「沿用个人杜比」';
        }
      }
    }
    if ($('dolbyBtSpatBanner')) {
      var btSpatConflict = !musicDolbyLocked && !!db.btSpatializerConflict;
      $('dolbyBtSpatBanner').classList.toggle('hidden', !btSpatConflict);
    }
    if ($('dolbySynergyBanner')) {
      var hasSyn = !musicDolbyLocked && !!(db.synergyConflict && String(db.synergyConflict).trim());
      $('dolbySynergyBanner').classList.toggle('hidden', !hasSyn);
      if (hasSyn && $('dolbySynergyMsg')) {
        $('dolbySynergyMsg').textContent = '协同提示：' + db.synergyConflict;
      }
    }
    if ($('swDolbyOn')) {
      $('swDolbyOn').disabled = !dbAvail || musicDolbyLocked;
      $('swDolbyOn').checked = dbAvail && !!db.dsOn;
    }
    if ($('btnDolbyReset')) {
      $('btnDolbyReset').disabled = !dbAvail || musicDolbyLocked;
    }
    if ($('dolbyHpQuickWrap')) {
      $('dolbyHpQuickWrap').classList.toggle('dimmed', !dbAvail);
    }
    if ($('segDolbyHpPreset')) {
      $('segDolbyHpPreset').classList.toggle('locked', musicDolbyLocked);
    }
    if ($('dolbyBody')) {
      $('dolbyBody').classList.toggle('hidden', !dbAvail);
      $('dolbyBody').classList.toggle('dimmed', !dbAvail || !db.dsOn);
      $('dolbyBody').classList.toggle('locked', musicDolbyLocked);
    }
    if ($('dolbyHpQuickWrap')) {
      $('dolbyHpQuickWrap').classList.toggle('hidden', !dbAvail || !isHpScene);
    }
    if ($('segDolbyProfile')) setSeg('segDolbyProfile', String(db.profile != null ? db.profile : 0));
    if ($('dolbyProfHint')) $('dolbyProfHint').textContent = db.rawDap && !db.completeRead
      ? '读取不完整，等待引擎恢复' : '实时切换，无需重启';
    if ($('dolbyProfDesc') && typeof updateDolbyProfDesc === 'function') {
      updateDolbyProfDesc(String(db.profile != null ? db.profile : 0));
    }
    var ieqVal = String(db.ieqPreset != null ? db.ieqPreset : 0);
    if ($('segDolbyIeq')) setSeg('segDolbyIeq', ieqVal);
    if (typeof updateDolbyIeqDesc === 'function') updateDolbyIeqDesc(ieqVal);
    if ($('slDolbyIeqAmt')) {
      var ieqOff = (ieqVal === '0');
      $('slDolbyIeqAmt').disabled = ieqOff;
      $('slDolbyIeqAmt').style.opacity = ieqOff ? '0.4' : '';
      if (document.activeElement !== $('slDolbyIeqAmt')) {
        var ieqA = Math.max(0, Math.min(16, Number(db.ieqAmount != null ? db.ieqAmount : 6)));
        $('slDolbyIeqAmt').value = ieqA;
        paintRange($('slDolbyIeqAmt'));
        if ($('valDolbyIeqAmt')) $('valDolbyIeqAmt').textContent = ieqOff ? '已关闭' : ('强度 ' + ieqA + ' / 16');
      }
    }
    if ($('slDolbyDeDuck') && document.activeElement !== $('slDolbyDeDuck')) {
      var duckV = Math.max(0, Math.min(16, Number(db.deDuck != null ? db.deDuck : 0)));
      $('slDolbyDeDuck').value = duckV;
      paintRange($('slDolbyDeDuck'));
      if ($('valDolbyDeDuck')) $('valDolbyDeDuck').textContent = duckV + ' / 16';
    }
    if ($('slDolbyVlIn') && document.activeElement !== $('slDolbyVlIn')) {
      var vlInDb = Math.max(-40, Math.min(0, Number(db.vlInTarget != null ? db.vlInTarget : -256) / 16));
      $('slDolbyVlIn').value = vlInDb;
      paintRange($('slDolbyVlIn'));
      if ($('valDolbyVlIn')) $('valDolbyVlIn').textContent = vlInDb + ' dB';
    }
    if ($('slDolbyVlOut') && document.activeElement !== $('slDolbyVlOut')) {
      var vlOutDb = Math.max(-40, Math.min(0, Number(db.vlOutTarget != null ? db.vlOutTarget : -256) / 16));
      $('slDolbyVlOut').value = vlOutDb;
      paintRange($('slDolbyVlOut'));
      if ($('valDolbyVlOut')) $('valDolbyVlOut').textContent = vlOutDb + ' dB';
    }
    if ($('slDolbyVssd') && document.activeElement !== $('slDolbyVssd')) {
      var vssdV = Math.max(4, Math.min(160, Number(db.stereoWidening != null ? db.stereoWidening : 4)));
      $('slDolbyVssd').value = vssdV;
      paintRange($('slDolbyVssd'));
      if ($('valDolbyVssd')) $('valDolbyVssd').textContent = vssdV + ' / 160';
    }
    if ($('segDolbyHpPreset')) {
      var hpAct = musicDolbyLocked ? ''
        : (!db.dsOn ? (db.completeRead ? 'hp_direct' : '')
        : (db.gameDapEnabled ? 'hp_game'
        : ((db.profile === 6) ? 'hp_commute'
        : ((db.profile === 1 && db.hvEnabled && db.deEnabled) ? 'hp_cinema'
        : ((db.profile === 2 && db.hvEnabled && db.ieqPreset === 0 && !db.beEnabled) ? 'hp_spatial' : '')))));
      setSeg('segDolbyHpPreset', hpAct);
      var gameBtn = $('segDolbyHpPreset').querySelector('[data-val="hp_game"]');
      if (gameBtn) gameBtn.disabled = !db.gameDapAvailable;
    }
    function syncDolbyCtrl(swId, slId, valId, ctrlId, on, amt, maxVal) {
      var sw = $(swId), sl = $(slId), vl = $(valId), ct = $(ctrlId);
      var cap = maxVal || 10;
      if (sw) sw.checked = !!on;
      var v = Math.max(0, Math.min(cap, Number(amt || 0)));
      if (sl && document.activeElement !== sl) { sl.value = v; paintRange(sl); }
      if (vl) vl.textContent = on ? (v + ' / ' + cap) : '已关闭';
      if (ct) ct.classList.toggle('off', !on);
    }
    syncDolbyCtrl('swDolbyDe', 'slDolbyDe', 'valDolbyDe', 'ctrlDolbyDe', db.deEnabled, db.deAmount, 16);
    syncDolbyCtrl('swDolbyVl', 'slDolbyVl', 'valDolbyVl', 'ctrlDolbyVl', db.vlEnabled, db.vlAmount, 10);
    if ($('rrNotice')) {
      $('rrNotice').hidden = !!db.rrAvailable;
      $('rrNotice').textContent = '混响抑制 (RR) · 当前引擎未开放独立控制';
    }
    if ($('ctrlDolbyRr')) $('ctrlDolbyRr').classList.toggle('hidden', !db.rrAvailable);
    syncDolbyCtrl('swDolbyRr', 'slDolbyRr', 'valDolbyRr', 'ctrlDolbyRr', db.rrEnabled, db.rrAmount, 10);
    if ($('swDolbySv')) $('swDolbySv').checked = !!db.svEnabled;
    if ($('swDolbyHv')) $('swDolbyHv').checked = !!db.hvEnabled;
    if ($('swDolbyBe')) $('swDolbyBe').checked = !!db.beEnabled;
    if ($('swDolbyVb')) $('swDolbyVb').checked = !!db.vbEnabled;
    $('swDolbyVqe').checked = !!db.vqeEnabled;
    $('swDolbyVqe').disabled = !db.vqeAvailable && !db.vqeEnabled;
    $('vqeHint').textContent = !db.vqeAvailable ? '当前固件未注册 VQE' :
      '临时处理混音输出，适合语音节目。可能收窄声场，请在听音乐前关闭。切换输出类型、通话或重启服务后关闭。';
    $('swDolbyPodcast').checked = !!db.podcastMode;
    if ($('swDolbyVoice')) $('swDolbyVoice').checked = !!db.voiceMode;
    if ($('swDolbyNight')) $('swDolbyNight').checked = !!db.nightMode;
    if ($('rowDolbyGameDap')) $('rowDolbyGameDap').classList.toggle('hidden', !db.gameDapAvailable);
    if ($('swDolbyGameDap')) $('swDolbyGameDap').checked = !!db.gameDapEnabled;
    if ($('swDolbyGeq')) $('swDolbyGeq').checked = !!db.geqEnabled;
    if (Array.isArray(db.geqGains) && db.geqGains.length === 20 && typeof syncDolbyGeqUi === 'function') {
      syncDolbyGeqUi(db.geqGains);
    }

    // v4.0 空间音频与底层解码栈状态同步
    var dsk = bundle.dolbyStack || null;
    if ($('mountBackend')) {
      var backend = dsk && dsk.mountBackend;
      var names = {'magic-mount-rs':'Magic Mount RS','magic-mount':'Magic Mount','hybrid-mount':'Hybrid Mount','overlayfs':'OverlayFS','nomount':'NoMount'};
      $('mountBackend').textContent = !names[backend]
        ? '元模块：待检测'
        : ('元模块：' + names[backend] + (backend === 'nomount'
            ? '（默认实时挂载）'
            : backend === 'overlayfs'
              ? '（离线实验镜像模式，部分设置仅安装时可选）'
              : '（离线实验路径，渲染器/头模/游戏挂载更改需重启）'));
    }
    if (dsk && $('dolbyStackBox')) {
      var badge = $('stackModeBadge');
      if (badge) {
        if (dsk.bootHealth === 'blocked' || dsk.bootHealth === 'inactive') {
          badge.textContent = dsk.bootHealth === 'blocked' ? '开机保护已触发' : '本次未加载';
          badge.className = 'stack-badge warn';
        } else if (dsk.bootHealth === 'checking') {
          badge.textContent = '开机检查中';
          badge.className = 'stack-badge muted';
        } else if (dsk.mode === 'integrated' && dsk.fixSpat && dsk.spatMonitor === false) {
          badge.textContent = '空间联动未运行';
          badge.className = 'stack-badge warn';
        } else if (dsk.extConflict) {
          badge.textContent = '存在独立版冲突';
          badge.className = 'stack-badge warn';
        } else if (dsk.mode === 'integrated') {
          badge.textContent = '内置全栈就绪';
          badge.className = 'stack-badge';
        } else if (dsk.mode === 'external') {
          badge.textContent = '兼容外置杜比栈';
          badge.className = 'stack-badge';
        } else {
          badge.textContent = '未检测到解码栈';
          badge.className = 'stack-badge warn';
        }
      }
      if ($('bootProtectRow')) {
        $('bootProtectRow').hidden = dsk.bootHealth !== 'blocked';
      }
      var spatOn = (typeof db.spatEnabled === 'boolean') ? db.spatEnabled : (Number(dsk.spatState) > 0);
      var htAvail = !!db.headTrackerAvailable;
      var tracker = db.trackerSetting;
      $('swTracker').checked = tracker === 2;
      $('swTracker').disabled = !spatOn || (tracker !== 1 && tracker !== 2);
      $('trackerHint').textContent = tracker === 0 ? '当前耳机未报告头追传感器，可使用固定声场'
        : tracker !== 1 && tracker !== 2 ? '无法确认单个支持头追的耳机，请检查媒体输出'
        : !spatOn ? '请先开启空间音频'
        : tracker === 1 ? '当前耳机已关闭头追，使用固定声场'
        : db.headTrackingActive ? '系统已进入头追模式'
        : htAvail ? '已开启，等待系统进入头追模式' : '已开启，等待耳机传感器连接';
      if ($('swDolbySpat')) {
        $('swDolbySpat').checked = spatOn;
        $('swDolbySpat').disabled = musicDolbyLocked && isHpScene;
      }
      var engine = db.atmosRenderer ? '杜比全景声' : '系统空间音频';
      setSeg('segRenderer', db.atmosRenderer ? 'dolby' : 'oplus');
      $('rendererName').textContent = engine;
      $('spatSwitchDesc').textContent = (db.atmosRenderer
        ? '杜比全景声（Dolby Atmos）使用手机端解码和双耳渲染。支持的播放器可将 DD+ JOC 片源解码为 7.1.4。通知显示渲染模式，不代表片源格式。'
        : '使用一加原厂空间音频，可选择下方四套头模。') + '开启后蓝牙双声道可能绕过 DAP。';
      var spatDescText = '';
      if (musicDolbyLocked && isHpScene) {
        spatDescText = db.gamePriority ? '游戏优先期间临时让出空间音频。实际渲染请查看链路检测。' : musicHpMode === 'spatial'
          ? '已由「音乐推荐 · 杜比虚拟环绕」自动关闭，避免蓝牙双声道绕过杜比虚拟环绕（退出推荐自动恢复原状态）'
          : '已由「音乐推荐 · ' + engine + '」自动开启：普通双声道零染色待机，播放 5.1/7.1.4 多声道自动切入' + engine;
      } else if (!spatOn) {
        spatDescText = '多声道空间音频未开启（仅处理 5.1/7.1.4 全景声；听普通立体声音乐建议保持关闭，让上方杜比虚拟环绕正常生效）';
      } else if (Number(dsk.spatState) === 3) {
        spatDescText = '扬声器空间音频正在运行';
      } else if (!db.headTrackingActive) {
        spatDescText = Number(dsk.spatState) === 2
          ? engine + '正在实时渲染（固定声场）'
          : engine + '已开启待机（等待多声道音轨）';
      } else if (Number(dsk.spatState) === 2) {
        spatDescText = engine + '正在渲染，系统已进入头追模式';
      } else {
        spatDescText = engine + '与头部追踪已就绪（待机）';
      }
      if ($('spatStateDesc')) $('spatStateDesc').textContent = spatDescText;
      if ($('spatLiveBadge')) {
        var sb = $('spatLiveBadge');
        if (spatOn && dsk.mode === 'integrated' && dsk.spatMonitor === false) {
          sb.textContent = dsk.fixSpat ? '渲染状态未知' : '空间联动已关闭';
          sb.className = 'stack-badge warn';
          $('spatStateDesc').textContent = '系统开关已打开，空间联动服务未运行。请在播放时核验实际音频链路。';
        } else if (!spatOn) {
          sb.textContent = engine + '关';
          sb.className = 'stack-badge muted';
        } else if (Number(dsk.spatState) === 2 || Number(dsk.spatState) === 3) {
          sb.textContent = Number(dsk.spatState) === 3 ? '扬声器空间生效中' : engine + '生效中';
          sb.className = 'stack-badge gold';
        } else {
          sb.textContent = engine + '待机';
          sb.className = 'stack-badge';
        }
      }
      if ($('btnRecenterSpat')) {
        $('btnRecenterSpat').disabled = !(spatOn && htAvail && db.headTrackingActive);
      }
      var hrirCur = String(dsk.hrir != null ? dsk.hrir : 2);
      if ($('segStackHrir')) setSeg('segStackHrir', hrirCur);
      if ($('stackHrirHint')) {
        var hNames = ['原厂标准', 'KU100', 'KEMAR', 'FABIAN'];
        $('stackHrirHint').textContent = (db.atmosRenderer ? '系统预设 · ' : '当前映射 · ') + (hNames[dsk.hrirLive] || '未知') + (dsk.hrirLive === dsk.hrir ? '' : ' · 映射未确认');
      }
      $('btnReloadHrir').disabled = db.atmosRenderer !== false || !spatOn || !isHpScene || musicDolbyLocked || dsk.hrirLive !== dsk.hrir;
      $('hrirReloadHint').textContent = db.atmosRenderer ? '切换到系统空间音频后可使用所选头模。PJZ110 蓝牙离线测试中，四套系统头模的杜比输出一致。'
        : '请暂停播放。重载会短暂重开系统空间音频，核验音乐与电影文件及系统加载结果。也可重连耳机。';
      if ($('stackHrirDesc') && typeof updateHrirDesc === 'function') {
        updateHrirDesc(hrirCur);
      }
      if ($('ac4LiveHint')) {
        var mcHint = dsk.ac4McLive == null ? '解码属性未知'
          : dsk.ac4Mc !== dsk.ac4McLive ? '多声道配置与运行属性不一致，请重新设置'
          : !dsk.ac4McLive ? '多声道已关闭'
          : !dsk.fixSpat || !dsk.spatMonitor ? '空间协同未就绪'
          : dsk.ac4DecoderSpat === 1 || dsk.ac4DecoderSpat === 2 ? '允许 7.1.4，实际输出请查播放链路'
          : '当前按双声道解码，等待耳机空间音频';
        $('ac4LiveHint').textContent = mcHint + ' · IMS ' + (dsk.ac4ImsLive == null ? '未知' : dsk.ac4ImsLive)
          + ' · 调音 ' + (dsk.ac4TuneLive == null ? '未知' : dsk.ac4TuneLive);
      }
      var ac4Cur = String(dsk.ac4Tune != null ? dsk.ac4Tune : 2);
      if ($('segStackAc4Tune')) setSeg('segStackAc4Tune', ac4Cur);
      if (typeof updateAc4Desc === 'function') updateAc4Desc(ac4Cur);
      var agCur = String(dsk.atmosGame != null ? dsk.atmosGame : 3);
      if ($('segStackAtmosGame')) setSeg('segStackAtmosGame', agCur);
      if (typeof updateAgDesc === 'function') updateAgDesc(agCur);
      $('gameRoutePanel').hidden = dsk.atmosGameLive !== 3 || !isHpScene;
      $('btnGameRoute').disabled = musicDolbyLocked || typeof db.spatEnabled !== 'boolean';
      $('btnGameRoute').dataset.next = spatOn ? '0' : '1';
      $('btnGameRoute').textContent = spatOn ? '关闭空间音频，优先游戏' : '开启空间音频';
      $('gameRouteHint').textContent = db.gamePriority ? '游戏优先中；如仍走空间线程，请重新进入游戏。'
        : musicDolbyLocked ? (musicHpMode === 'direct' && st.routeName === 'bt_a2dp' ? '蓝牙游戏 5.1.2 自动优先，结束后恢复空间音频。' : '音乐推荐正在托管空间音频')
        : (spatOn ? '空间线程可能绕过 GameDAP。' : '已关闭空间音频，等待游戏多声道输入。')
          + '切换会影响所有应用，可能短暂停音。退出游戏后可在此手动切回。';
      if ($('stackAgHint')) {
        $('stackAgHint').textContent = (dsk.atmosGameLive == null)
          ? '未检测到实时规则（修改需重启）'
          : ((dsk.atmosGame !== dsk.atmosGameLive) ? '已保存，重启后生效' : '规则一致（修改需重启）');
      }
      if ($('swStereoDap')) $('swStereoDap').checked = Number(dsk.stereoDap) === 1;
      if ($('swStackFixSpat')) $('swStackFixSpat').checked = (Number(dsk.fixSpat) !== 0);
      if ($('swStackAc4Ims')) $('swStackAc4Ims').checked = (Number(dsk.ac4Ims) === 1);
      if ($('swStackAc4Mc')) $('swStackAc4Mc').checked = (Number(dsk.ac4Mc) !== 0);
      if ($('swStackFixAc3')) $('swStackFixAc3').checked = (Number(dsk.fixAc3) !== 0);
      if ($('swStackFreezeOplus')) $('swStackFreezeOplus').checked = (Number(dsk.freezeOplus) === 1);
    }

    $('swAllDev').checked = !!bundle.allDevices;

    var pa = st.pa || {};
    var chip = $('paChip');
    chip.textContent = PA_ZH[pa.status] || '原厂未开启';
    chip.className = 'pa-chip ' + (pa.watchdogTripped ? 'danger' : (pa.status === 'active' ? 'active' : (pa.status === 'low_batt_fallback' ? 'warn' : '')));
    setSeg('segPa', String(st.paDrive != null ? st.paDrive : 0), state.paPendingTier != null ? String(state.paPendingTier) : null);
    $('btnPaReset').classList.toggle('hidden', !pa.watchdogTripped);

    $('stRoute').textContent = ROUTE_ZH[st.routeName] || st.routeName || '—';
    $('stVol').textContent = st.volume != null ? (st.volume + ' / ' + (st.maxVolume || 160)) : '—';
    $('stRot').textContent = st.rotation != null ? (st.rotation + '°' + (st.swapped ? ' 镜像' : '')) : '—';
    $('stBatt').textContent = pa.battMv ? ((pa.battMv / 1000).toFixed(2) + ' V') : '—';
    $('stPaAtt').textContent = pa.topAtt != null ? (pa.topAtt + ' / ' + pa.botAtt) : '原厂';
    $('stPaErr').textContent = (pa.errL || 0) + ' / ' + (pa.errR || 0);
    if (bundle.logs) $('logBox').textContent = bundle.logs;

    var editingInput = document.activeElement && $('peqRack').contains(document.activeElement);
    if (state.draggingIdx < 0 && !state.faderDragging && !editingInput && state.menuBandIdx < 0) {
      renderWorkbench();
      drawCanvas();
    } else if (state.draggingIdx < 0 && !state.faderDragging) {
      drawCanvas();
    }
  }

  function paintRange(sl) {
    if (!sl) return;
    var min = Number(sl.min || 0), max = Number(sl.max || 100), val = Number(sl.value || 0);
    var span = Math.max(1e-6, max - min);
    var pct = Math.max(0, Math.min(100, (val - min) / span * 100));
    if (min < 0 && max > 0) {
      var mid = (0 - min) / span * 100;
      sl.style.setProperty('--fa', Math.min(mid, pct).toFixed(2) + '%');
      sl.style.setProperty('--fb', Math.max(mid, pct).toFixed(2) + '%');
    } else {
      sl.style.setProperty('--fa', '0%');
      sl.style.setProperty('--fb', pct.toFixed(2) + '%');
    }
  }

  function setRange(slId, valId, val, unit, zeroAsOff) {
    var sl = $(slId);
    if (document.activeElement !== sl) sl.value = val;
    paintRange(sl);
    var n = Number(val);
    $(valId).textContent = (zeroAsOff && n <= 0) ? '已关闭'
      : ((n > 0 && !zeroAsOff ? '+' : '') + (zeroAsOff ? Math.round(n) : n.toFixed(1)) + unit);
  }

  function setSeg(groupId, activeVal, confirmVal) {
    var btns = $(groupId).querySelectorAll('.seg');
    for (var i = 0; i < btns.length; i++) {
      var v = btns[i].getAttribute('data-val');
      btns[i].classList.toggle('active', v === activeVal);
      btns[i].classList.toggle('confirm', confirmVal != null && v === confirmVal && v !== activeVal);
    }
  }

  function saveCachedBundle(bundle) {
    try {
      if (!bundle || !bundle.status) return;
      sessionStorage.setItem('spkeq_last_bundle', JSON.stringify({
        running: !!bundle.running,
        masterOff: !!bundle.masterOff,
        allDevices: !!bundle.allDevices,
        status: bundle.status,
        slots: Array.isArray(bundle.slots) ? bundle.slots : [],
        appRules: Array.isArray(bundle.appRules) ? bundle.appRules : [],
        conflicts: Array.isArray(bundle.conflicts) ? bundle.conflicts : [],
        dolbyStack: bundle.dolbyStack || null,
        hpConf: bundle.hpConf || ''
      }));
    } catch (_) {}
  }

  function stopPolling() {
    if (state.pollTimer) {
      clearTimeout(state.pollTimer);
      state.pollTimer = null;
    }
  }

  function schedulePoll(delayMs) {
    stopPolling();
    if (!state.bin || state.pageHidden || document.hidden) return;
    state.pollTimer = setTimeout(function () {
      state.pollTimer = null;
      if (state.pageHidden || document.hidden) return;
      refresh(true, true).finally(function () {
        schedulePoll(3000);
      });
    }, delayMs != null ? delayMs : 3000);
  }

  async function refresh(isAutoPoll, lite) {
    if (!state.bin) return;
    if (isAutoPoll && (state.pageHidden || document.hidden)) return;
    if (state.dolbyPending || musicBusy) return;
    if (isAutoPoll && (state.draggingIdx >= 0 || state.faderDragging || state.saveTimer || Date.now() < state.holdPollUntil)) return;
    if (state.refreshInFlight) {
      if (!isAutoPoll) {
        state.refreshPending = true;
        if (lite === false) state.refreshPendingFull = true;
      }
      return;
    }
    state.refreshInFlight = true;
    var reqSeq = state.actionSeq;
    var useLite = (lite === true);
    if (isAutoPoll) {
      state.pollCount = (state.pollCount + 1) % 6;
      useLite = (state.pollCount !== 0);
    }
    try {
      var res = await spkeq(useLite ? 'get --lite' : 'get', 5000);
      if (state.dolbyPending || musicBusy) return;
      if (isAutoPoll && reqSeq !== state.actionSeq) return;
      if (res.code === 0 && res.stdout) {
        try {
          var parsed = JSON.parse(res.stdout);
          renderBundle(parsed);
          saveCachedBundle(parsed);
        } catch (_) {}
      }
    } finally {
      state.refreshInFlight = false;
      if (state.refreshPending && !state.pageHidden && !document.hidden) {
        var needFull = state.refreshPendingFull;
        state.refreshPending = false;
        state.refreshPendingFull = false;
        refresh(false, !needFull);
      }
    }
  }

  async function setParam(key, val, tip) {
    state.actionSeq++;
    state.holdPollUntil = Date.now() + 900;
    if (!state.bin) {
      if (key === 'preset') { state.preset = val; highlightPresetCards(); renderWorkbench(); drawCanvas(); }
      if (key === 'app_auto') { state.appAuto = (val === '1'); renderAppRules(); }
      if (tip) showToast(tip + '（预览）');
      return;
    }
    var res = await spkeq('set ' + shArg(key) + ' ' + shArg(val));
    if (res.code === 0 && res.stdout.indexOf('OK') === 0) {
      if (res.stdout.indexOf('music_recommend=0') >= 0) showToast('已退出音乐推荐，改动已写入个人设置');
      else if (tip) showToast(tip);
      setTimeout(function () { refresh(false, true); }, 120);
    } else {
      showToast('设置失败：' + (res.stdout || res.stderr), 'err');
    }
  }

  /* ========================================================= 事件绑定 */
  function renderBtCodecModal(forceRebuild) {
    var bt = state.lastBtCodec || {};
    var caps = Array.isArray(bt.selectable) ? bt.selectable : [];
    var curType = bt.codecType != null ? Number(bt.codecType) : -1;
    var curSrMask = Number(bt.sampleRateMask || 0);
    var curBitsMask = Number(bt.bitsMask || 0);
    var curS1 = Number(bt.codecSpecific1 || 0);
    var curCap = null;
    for (var i = 0; i < caps.length; i++) {
      if (Number(caps[i].type) === curType) { curCap = caps[i]; break; }
    }
    if ($('btModalSummary')) {
      var sumEl = $('btModalSummary');
      sumEl.textContent = '';
      var topRow = document.createElement('div');
      topRow.className = 'bt-tel-top';
      var nameEl = document.createElement('span');
      nameEl.className = 'bt-tel-name';
      nameEl.textContent = bt.deviceName || (bt.codec ? '蓝牙音频设备' : '未连接蓝牙音频');
      topRow.appendChild(nameEl);
      var statEl = document.createElement('span');
      statEl.className = 'bt-tel-status';
      var hDot = document.createElement('span');
      hDot.className = 'bt-health-dot' + (bt.linkHealth === 'poor' ? ' poor' : (bt.linkHealth === 'warn' ? ' warn' : ''));
      statEl.appendChild(hDot);
      statEl.appendChild(document.createTextNode(
        bt.linkHealth === 'poor' ? '链路波动' : (bt.linkHealth === 'warn' ? '轻微丢包' : '链路稳定')
      ));
      topRow.appendChild(statEl);
      sumEl.appendChild(topRow);

      var specs = document.createElement('div');
      specs.className = 'bt-tel-specs';
      function addChip(txt, isAccent) {
        if (!txt) return;
        var sp = document.createElement('span');
        sp.className = 'bt-spec-chip' + (isAccent ? ' accent' : '');
        sp.textContent = txt;
        specs.appendChild(sp);
      }
      var isHr = bt.codec && (/LHDC|LDAC|aptX/i.test(bt.codec) || bt.sampleRate >= 88200);
      addChip(bt.codec || '未连接', isHr);
      if (bt.sampleRate) {
        addChip((bt.sampleRate % 1000 === 0 ? bt.sampleRate / 1000 : (bt.sampleRate / 1000).toFixed(1)) + ' kHz', bt.sampleRate >= 88200);
      }
      if (bt.bits) addChip(bt.bits + ' bit', bt.bits >= 24);
      if (bt.bitrateKbps > 0) addChip(bt.bitrateKbps + ' kbps', false);
      if (bt.qualityMode) addChip(bt.qualityMode, false);
      sumEl.appendChild(specs);

      if (bt.autoNote) {
        var noteEl = document.createElement('div');
        noteEl.className = 'bt-tel-note';
        noteEl.textContent = bt.autoNote;
        sumEl.appendChild(noteEl);
      }
    }
    if ($('btSavedSub')) {
      $('btSavedSub').textContent = bt.savedSummary
        ? ('已记住当前耳机：' + bt.savedSummary)
        : '按设备独立记忆编码、采样率、位深与码率';
    }
    if ($('btModalHint')) {
      var hintEl = $('btModalHint');
      var curMaxSr = 0;
      if (curCap) {
        var sm = Number(curCap.srMask || 0);
        curMaxSr = (sm & 0x20) ? 192000 : ((sm & 0x10) ? 176400 : ((sm & 0x08) ? 96000 : ((sm & 0x04) ? 88200 : ((sm & 0x02) ? 48000 : ((sm & 0x01) ? 44100 : 0)))));
      }
      if (bt.localMaxSr > 0 && curMaxSr > 0 && bt.localMaxSr > curMaxSr) {
        hintEl.textContent = '手机端已解锁至 ' + (bt.localMaxSr / 1000) + ' kHz，但当前耳机仅宣告最高 ' + (curMaxSr / 1000) + ' kHz；如需更高规格，请在耳机配套 App 中开启「高音质 / Hi-Res」并重连。';
        hintEl.classList.remove('hidden');
      } else {
        hintEl.classList.add('hidden');
      }
    }
    var modalSig = [
      curType, curSrMask, curBitsMask, curS1, bt.qualityMode || '', bt.lhdcSafeMode || '',
      caps.map(function (c) { return c.type + ':' + c.srMask + ':' + c.bitsMask; }).join(',')
    ].join('|');
    if (!forceRebuild && state.lastBtModalSig === modalSig) return;
    state.lastBtModalSig = modalSig;

    function markSegActive(container, activeBtn) {
      if (!container) return;
      var btns = container.querySelectorAll('.seg');
      for (var k = 0; k < btns.length; k++) btns[k].classList.toggle('active', btns[k] === activeBtn);
    }

    var segCodec = $('segBtCodec');
    if (segCodec) {
      segCodec.innerHTML = '';
      caps.forEach(function (c) {
        var btn = document.createElement('button');
        btn.type = 'button';
        btn.className = 'seg' + (Number(c.type) === curType ? ' active' : '');
        btn.textContent = c.name;
        btn.addEventListener('click', function () {
          markSegActive(segCodec, btn);
          applyBtCodec(String(c.type) + ' 0 0', '编码协议已切至 ' + c.name);
        });
        segCodec.appendChild(btn);
      });
    }
    var srOpts = [
      { mask: 0x01, label: '44.1k' },
      { mask: 0x02, label: '48k' },
      { mask: 0x04, label: '88.2k' },
      { mask: 0x08, label: '96k' },
      { mask: 0x10, label: '176.4k' },
      { mask: 0x20, label: '192k' }
    ];
    var segSr = $('segBtSr');
    if (segSr) {
      segSr.innerHTML = '';
      var availSr = curCap ? Number(curCap.srMask || 0) : curSrMask;
      srOpts.forEach(function (o) {
        var btn = document.createElement('button');
        btn.type = 'button';
        var ok = (availSr & o.mask) !== 0;
        btn.className = 'seg' + ((curSrMask & o.mask) !== 0 ? ' active' : '');
        btn.disabled = !ok;
        btn.textContent = o.label;
        btn.addEventListener('click', function () {
          markSegActive(segSr, btn);
          applyBtCodec(String(curType) + ' ' + o.mask + ' ' + curBitsMask, '采样率已切至 ' + o.label + 'Hz');
        });
        segSr.appendChild(btn);
      });
    }
    var btOpts = [
      { mask: 0x01, label: '16 bit' },
      { mask: 0x02, label: '24 bit' },
      { mask: 0x04, label: '32 bit' }
    ];
    var segBits = $('segBtBits');
    if (segBits) {
      segBits.innerHTML = '';
      var availBits = curCap ? Number(curCap.bitsMask || 0) : curBitsMask;
      btOpts.forEach(function (o) {
        var btn = document.createElement('button');
        btn.type = 'button';
        var ok = (availBits & o.mask) !== 0;
        btn.className = 'seg' + ((curBitsMask & o.mask) !== 0 ? ' active' : '');
        btn.disabled = !ok;
        btn.textContent = o.label;
        btn.addEventListener('click', function () {
          markSegActive(segBits, btn);
          applyBtCodec(String(curType) + ' ' + curSrMask + ' ' + o.mask, '位深已切至 ' + o.label);
        });
        segBits.appendChild(btn);
      });
    }
    var qBlock = $('btQualityBlock');
    var segQ = $('segBtQuality');
    var isLhdcV5 = (curType === 19);
    var isLhdcLegacy = (curType === 18 || curType === 12 || curType === 10 || curType === 9);
    var isLhdc = isLhdcV5 || isLhdcLegacy;
    var isLdac = (curType === 4);
    if (qBlock && segQ) {
      if (isLhdc || isLdac) {
        qBlock.classList.remove('hidden');
        segQ.innerHTML = '';
        var qOpts = isLhdcV5 ? [
          { s1: 32777, label: '自适应 ABR' },
          { s1: 32776, label: '1000k 极高' },
          { s1: 32775, label: '900k 高音质' },
          { s1: 32774, label: '500k 均衡' },
          { s1: 32773, label: '400k 稳定' },
          { s1: 32772, label: '320k 抗干扰' },
          { s1: 32771, label: '256k 低延迟' },
          { s1: 32770, label: '192k 省流' },
          { s1: 32769, label: '160k 基础' },
          { s1: 32768, label: '128k 最低' }
        ] : (isLhdcLegacy ? [
          { s1: 32772, label: '自适应 ABR' },
          { s1: 32771, label: '900k 音质' },
          { s1: 32770, label: '500k 均衡' },
          { s1: 32769, label: '400k 稳定' },
          { s1: 32768, label: '256k 低延迟' }
        ] : [
          { s1: 1003, label: '自适应 ABR' },
          { s1: 1000, label: '990k 音质' },
          { s1: 1001, label: '660k 均衡' },
          { s1: 1002, label: '330k 稳定' }
        ]);
        if ($('btQualityHint')) {
          var safeHint = isLhdc && (bt.lhdcSafeMode === 'v5' || bt.lhdcSafeMode === 'v3')
            ? 'LHDC ' + bt.lhdcSafeMode.toUpperCase() + ' 安全模式已生效。' : '';
          $('btQualityHint').textContent = safeHint + (isLhdcV5
            ? '若无法锁定 900k/1000k，可选「自适应 ABR」，实际码率取决于耳机和信号。'
            : (isLhdc
              ? 'ABR 遇干扰会自动降档；锁 500k/900k 可防掉至 256k'
              : 'ABR 会随信号自动调整；锁 990k/660k 可保稳定高码率'));
        }
        qOpts.forEach(function (o) {
          var btn = document.createElement('button');
          btn.type = 'button';
          var isAct = (curS1 === o.s1) || (curS1 === 0 && (o.s1 === 32777 || o.s1 === 32772 || o.s1 === 1003) && /ABR/i.test(bt.qualityMode || ''));
          btn.className = 'seg' + (isAct ? ' active' : '');
          btn.textContent = o.label;
          btn.addEventListener('click', function () {
            markSegActive(segQ, btn);
            applyBtCodec(String(curType) + ' ' + curSrMask + ' ' + curBitsMask + ' ' + o.s1, '码率模式已切至 ' + o.label);
          });
          segQ.appendChild(btn);
        });
      } else {
        qBlock.classList.add('hidden');
      }
    }
  }

  // The shell watchdog allows 13 s plus 1 s for termination. Leave room for
  // staging and cleanup without increasing timeouts for unrelated commands.
  var BT_CODEC_TIMEOUT_MS = 16000;

  function btCodecError(res) {
    var text = (res.stdout || '') + '\n' + (res.stderr || '');
    var match = text.match(/(?:^|\n)\s*ERR_BTCODEC\s+(\S+)/);
    var reason = match ? match[1] : '';
    if (res.code === -99 || reason === 'apply_timeout' ||
        (reason === 'bridge_failed' && /rc=(124|137|143)\b/.test(text))) {
      return '等待蓝牙编码回执超时，请刷新确认当前设置';
    }
    switch (reason) {
      case 'no_active_device': return '未连接蓝牙音频设备，请先连接耳机';
      case 'active_device_changed': return '播放设备已切换，请在当前耳机上重试';
      case 'no_bluetooth_manager':
      case 'bind_a2dp_failed':
      case 'bind_a2dp_timeout': return '蓝牙音频服务未就绪，请开启蓝牙并重连耳机';
      case 'no_codec_status':
      case 'no_selectable_capabilities': return '暂时读不到耳机编码能力，请重连后再试';
      case 'codec_not_selectable': return '当前耳机或系统不支持所选编码';
      case 'unsupported_mask': return '当前编码不支持所选采样率或位深';
      case 'target_not_selectable': return '耳机或系统拒绝了这组参数，请降低规格或尝试自适应码率';
      case 'busy': return '上一次蓝牙切换尚未完成，请稍候';
      case 'usage':
      case 'invalid_arguments':
      case 'invalid_type':
      case 'invalid_mask':
      case 'invalid_quality': return '蓝牙参数无效，请刷新后重新选择';
      case 'limit_override': return '无法临时调整码率限制，请尝试自适应码率';
      case 'limit_cleanup': return '临时码率限制未能恢复，请检查模块日志并重启手机';
      case 'save_preference': return '编码已切换，但未能保存耳机偏好';
      case 'android_runtime': return '无法读取安卓运行环境，请检查模块权限';
      case 'missing_bridge':
      case 'stage_dir':
      case 'stage_tmp':
      case 'stage_bridge':
      case 'lock': return '蓝牙桥接组件不可用，请检查模块安装和权限';
      default:
        if (res.code === -1) return '无法调用模块，请检查管理器的授权';
        return '未能确认蓝牙编码，请刷新状态或重连耳机';
    }
  }

  async function applyBtCodec(argStr, toastMsg) {
    state.holdPollUntil = Date.now() + 2600;
    state.lastBtModalSig = '';
    var res = await spkeq('btcodec ' + argStr, BT_CODEC_TIMEOUT_MS);
    state.lastBtModalSig = '';
    if (res.code === 0 && /^OK_BTCODEC\b/m.test(res.stdout)) {
      showToast(toastMsg || '蓝牙编码已更新');
    } else {
      showToast(btCodecError(res), 'err');
    }
    setTimeout(function () { refresh(false); }, 650);
    setTimeout(function () { refresh(false); }, 1600);
    setTimeout(function () { refresh(false); }, 2800);
  }


  function bindEvents() {
    $('btnTheme').addEventListener('click', function () {
      document.documentElement.classList.add('theme-anim');
      var next = _themeMode === 'auto' ? 'light' : (_themeMode === 'light' ? 'dark' : 'auto');
      applyTheme(next, true);
      var lbl = next === 'auto' ? '已切换：自动跟随系统明暗' : (next === 'light' ? '已切换：画廊暖纸浅色' : '已切换：暖中性石墨深色');
      showToast(lbl);
    });

    // 对照曲线 / 叠加视图 / 悬浮图例
    function setLegendVisible(vis) {
      state.legendVisible = !!vis;
      try { localStorage.setItem('spkeq_legend_show', state.legendVisible ? '1' : '0'); } catch (_) {}
      syncLegendUi();
    }
    ['mousedown', 'touchstart', 'pointerdown'].forEach(function (ev) {
      $('floatLegend').addEventListener(ev, function (e) { e.stopPropagation(); }, { passive: true });
    });
    $('selRefCurve').addEventListener('change', function () {
      state.refCurve = this.value;
      state.showRef = (this.value !== 'none');
      state.showRefBot = (this.value === 'music' || this.value === 'common');
      try { localStorage.setItem('spkeq_ref_curve', state.refCurve); } catch (_) {}
      drawCanvas();
    });
    $('btnStackView').addEventListener('click', function () {
      state.stackView = !state.stackView;
      try { localStorage.setItem('spkeq_stack_view', state.stackView ? '1' : '0'); } catch (_) {}
      drawCanvas();
      showToast(state.stackView ? '已切换：原厂 + 本模块叠加总响应' : '已切换：独立 EQ 曲线对照');
    });
    $('btnLegendShow').addEventListener('click', function () {
      setLegendVisible(!state.legendVisible);
    });
    $('btnLegendToggle').addEventListener('click', function (e) {
      e.stopPropagation();
      setLegendVisible(false);
    });
    $('lgRefItem').addEventListener('click', function () {
      state.showRef = !state.showRef;
      drawCanvas();
    });
    $('lgRefBotItem').addEventListener('click', function () {
      state.showRefBot = !state.showRefBot;
      drawCanvas();
    });
    $('lgBotItem').addEventListener('click', function () {
      state.showBot = !state.showBot;
      drawCanvas();
    });

    // 撤销 / 重做
    $('btnUndo').addEventListener('click', doUndo);
    $('btnRedo').addEventListener('click', doRedo);

    async function doToggleMaster() {
      if (!state.bin) { showToast('预览模式下无法切换硬件状态'); return; }
      state.actionSeq++;
      state.holdPollUntil = Date.now() + 900;
      var res = await spkeq('toggle');
      if (res.code === 0 && res.stdout.indexOf('OK') === 0) {
        var isOn = res.stdout.indexOf('OK on') >= 0;
        showToast(isOn ? '已恢复音效调音' : '已切至原厂直出（随时可一键切回）');
      } else {
        showToast('切换总开关失败：' + (res.stdout || res.stderr), 'err');
      }
      setTimeout(function () { refresh(false, true); }, 120);
    }
    $('btnMaster').addEventListener('click', doToggleMaster);
    $('btnAB').addEventListener('click', doToggleMaster);

    $('swMusic').addEventListener('change', function () { changeMusic('music_recommend', this.checked); });
    if ($('segMusicHpMode')) {
      $('segMusicHpMode').addEventListener('click', function (e) {
        var b = e.target.closest('.seg');
        if (!b || $('segMusicHpMode').classList.contains('disabled')) return;
        var mode = b.getAttribute('data-val');
        if (!mode) return;
        changeMusic('music_hp_mode', mode);
      });
    }
    $('presetGrid').addEventListener('click', function (e) {
      var card = e.target.closest('.p-card');
      if (!card) return;
      selectPreset(card.getAttribute('data-preset'), card.querySelector('.p-name').textContent);
    });

    $('btnCopyToCustom').addEventListener('click', function () {
      var base = PRESET_BLUEPRINTS[state.preset] ? state.preset : 'k1_evo';
      openSlotModal('create', null, base, getPresetLabel(base) + ' · 微调');
    });
    if ($('segBenchScene')) {
      $('segBenchScene').addEventListener('click', async function (e) {
        var b = e.target.closest('.seg');
        if (!b) return;
        var nextScene = b.getAttribute('data-val');
        if (!nextScene || nextScene === state.benchScene) return;
        if (state.saveTimer) await saveNodesNow();
        state.benchScene = nextScene;
        state.editingCustom = false;
        state.loadedSlotKey = null;
        var bk = activeBenchPreset();
        if (isCustomPreset(bk)) loadNodesForPreset(bk, true);
        highlightPresetCards();
        renderWorkbench();
        drawCanvas();
      });
    }
    $('btnEditCustom').addEventListener('click', function () {
      var bk = activeBenchPreset();
      if (!isCustomPreset(bk)) return;
      state.holdPollUntil = Date.now() + 1600;
      if (state.loadedSlotKey !== bk || !state.nodes.length) loadNodesForPreset(bk, true);
      state.editingCustom = true;
      highlightPresetCards();
      renderWorkbench();
      drawCanvas();
    });
    $('btnSaveCustom').addEventListener('click', async function () {
      var bk = activeBenchPreset();
      if (!isCustomPreset(bk)) return;
      await saveNodesNow();
      state.editingCustom = false;
      closeFilterMenu();
      highlightPresetCards();
      renderWorkbench();
      drawCanvas();
      if (state.benchScene === 'hp') {
        showToast('已保存耳机纯净 EQ 并锁定（零外放算法干扰）');
      } else {
        var asymOn = !state.data || !state.data.status || state.data.status.asym !== false;
        showToast(asymOn ? '已保存并锁定，当前显示双扬校准曲线' : '已保存并锁定调音');
      }
    });

    $('btnSlotRename').addEventListener('click', function () {
      var sid = slotIdOf(activeBenchPreset());
      var s = sid ? findSlot(sid) : null;
      if (s) openSlotModal('rename', sid, 'flat', s.name);
    });
    $('btnSlotDelete').addEventListener('click', handleDeleteActiveSlot);
    $('btnSlotSaveAs').addEventListener('click', function () {
      openSlotModal('saveas', null, 'flat', '我的调音');
    });

    $('slotTplGrid').addEventListener('click', function (e) {
      var b = e.target.closest('.tpl-pill');
      if (!b) return;
      state.slotModalTpl = b.getAttribute('data-tpl');
      var all = $('slotTplGrid').querySelectorAll('.tpl-pill');
      for (var i = 0; i < all.length; i++) all[i].classList.toggle('active', all[i] === b);
    });
    $('btnSlotModalConfirm').addEventListener('click', confirmSlotModal);
    $('inSlotName').addEventListener('keydown', function (e) {
      if (e.key === 'Enter') { e.preventDefault(); confirmSlotModal(); }
    });

    // 应用专属音效
    $('swAppAuto').addEventListener('change', function () {
      state.appAuto = this.checked;
      renderAppRules();
      setParam('app_auto', this.checked ? '1' : '0', this.checked ? '已开启应用专属音效自动切换' : '已暂停应用专属切换');
    });
    $('btnAddApp').addEventListener('click', openAppPicker);
    $('btnRefreshApps').addEventListener('click', function () { loadInstalledApps(true); });
    $('inAppSearch').addEventListener('input', renderAppPickerList);
    $('btnClearSearch').addEventListener('click', function () {
      $('inAppSearch').value = '';
      renderAppPickerList();
      $('inAppSearch').focus();
    });
    $('btnToggleSysApps').addEventListener('click', function () {
      state.showSysApps = !state.showSysApps;
      renderAppPickerList();
    });
    $('btnSaveAppRule').addEventListener('click', async function () {
      if (!state.pickedApp) return;
      var ok = await upsertAppRule(
        state.pickedApp.p,
        $('selAssignTarget').value,
        Number($('selAssignFrame').value || 0),
        state.pickedApp.n || state.pickedApp.p,
        Number($('selAssignVol').value),
        $('selAssignMbc').value || '',
        $('selAssignBtMode') ? ($('selAssignBtMode').value || '') : '',
        $('selAssignDap').value
      );
      if (ok) closeModal('appModal');
    });

    // 浮层与弹窗关闭
    document.addEventListener('click', function (e) {
      if (state.menuBandIdx >= 0 && !e.target.closest('#filterMenu') && !e.target.closest('.ft-btn')) {
        closeFilterMenu();
      }
      var target = e.target.closest('[data-close]');
      if (target) closeModal(target.getAttribute('data-close'));
    });
    $('peqRack').addEventListener('scroll', closeFilterMenu, { passive: true });
    document.addEventListener('keydown', function (e) {
      if (e.key === 'Escape') {
        closeFilterMenu();
        closeModal('slotModal');
        closeModal('appModal');
        closeModal('btCodecModal');
      }
    });

    $('btnFlatCurve').addEventListener('click', async function () {
      pushHistory();
      state.nodes = make12BandFlat();
      state.selIdx = 0;
      renderWorkbench();
      drawCanvas();
      await saveNodesNow();
      showToast('已重置为 12 段全频平直曲线');
    });

    $('wbTabs').addEventListener('click', function (e) {
      var tab = e.target.closest('.wb-tab');
      if (!tab) return;
      closeFilterMenu();
      var k = tab.getAttribute('data-tab');
      state.wbTab = k;
      var all = $('wbTabs').querySelectorAll('.wb-tab');
      for (var i = 0; i < all.length; i++) all[i].classList.toggle('active', all[i] === tab);
      $('panePeq').classList.toggle('hidden', k !== 'peq');
      $('paneGeq').classList.toggle('hidden', k !== 'geq');
      $('paneIo').classList.toggle('hidden', k !== 'io');
      if (k === 'peq') renderPeqRack();
      if (k === 'geq') syncGeqBoard();
      if (k === 'io') $('txtIo').value = serializeNodesApo(state.nodes);
    });

    var cv = $('eqCanvas');
    cv.addEventListener('mousedown', onPointerDown);
    window.addEventListener('mousemove', onPointerMove);
    window.addEventListener('mouseup', onPointerUp);
    cv.addEventListener('touchstart', onPointerDown, { passive: false });
    cv.addEventListener('touchmove', onPointerMove, { passive: false });
    cv.addEventListener('touchend', onPointerUp);
    cv.addEventListener('touchcancel', onPointerUp);

    $('btnImportIo').addEventListener('click', async function () {
      var parsed = parseEqText($('txtIo').value);
      if (!parsed.length) {
        showToast('未能识别有效频点，请检查格式', 'err');
        return;
      }
      pushHistory();
      state.nodes = parsed;
      state.selIdx = 0;
      renderWorkbench();
      drawCanvas();
      await saveNodesNow();
      showToast('已导入 ' + parsed.length + ' 个频段并实时生效');
    });

    $('btnCopyShare').addEventListener('click', function () {
      var txt = serializeNodesApo(state.nodes);
      $('txtIo').value = txt;
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(txt).then(function () {
          showToast('已复制 PEQ 曲线文本，可直接分享');
        }, function () {
          $('txtIo').select();
          showToast('已生成分享文本，可全选复制');
        });
      } else {
        $('txtIo').select();
        showToast('已生成分享文本，可全选复制');
      }
    });

    $('segDrive').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('drive', b.getAttribute('data-val'), '响度增强：' + b.textContent);
    });
    $('segFrame').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('frame_ms', b.getAttribute('data-val'), '已切换：' + b.textContent);
    });
    $('segMbcMode').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      setParam('mbc_mode', b.getAttribute('data-val'), '动态风格：' + b.textContent);
    });
    $('segEngine').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      var v = b.getAttribute('data-val');
      if (state.data && state.data.status) {
        state.data.status.engineMode = v;
        if (v === 'auto' && state.data.status.nativeAvailable && !state.data.status.nativeFused) {
          state.data.status.activeEngine = 'native_iir';
        } else if (v === 'fft') {
          state.data.status.activeEngine = 'compat_fft';
        }
      }
      setSeg('segEngine', v);
      syncFrameModeVisibility();
      renderAppRules();
      setParam('engine_mode', v, v === 'auto' ? '已设为自研低延迟引擎（1.5 ms）' : '已切换为系统兼容模式');
    });
    $('btnNativeReset').addEventListener('click', async function () {
      var r = await spkeq('native-reset');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        showToast('已清除原生引擎熔断标记，重启后重新启用');
      } else {
        showToast('解除熔断失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 550);
    });

    function bindPctRange(id, valId, key) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        var n = Math.round(Number(el.value));
        $(valId).textContent = n <= 0 ? '已关闭' : (n + '%');
      });
      el.addEventListener('change', function () {
        setParam(key, String(Math.round(Number(el.value))));
      });
    }
    bindPctRange('slVbass', 'valVbass', 'vbass');
    bindPctRange('slWidth', 'valWidth', 'width');
    $('btnResetFx').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      $('slVbass').value = 50; $('slWidth').value = 60;
      paintRange($('slVbass')); paintRange($('slWidth'));
      $('valVbass').textContent = '50%'; $('valWidth').textContent = '60%';
      if (!state.bin) { showToast('空间与低音已恢复默认值（预览）'); return; }
      var r = await spkeq('set-multi vbass=50 width=60');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        showToast(r.stdout.indexOf('music_recommend=0') >= 0
          ? '已退出音乐推荐，空间与低音已恢复默认（50% / 60%）'
          : '空间与低音已恢复默认（50% / 60%）');
      } else {
        showToast('恢复失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 500);
    });

    function bindBalRange(id, valId, key, isLand) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        $(valId).textContent = fmtBalance(el.value, isLand);
      });
      el.addEventListener('change', function () {
        setParam(key, Number(el.value).toFixed(1));
      });
      el.addEventListener('dblclick', function () {
        el.value = 0; paintRange(el); $(valId).textContent = '居中';
        setParam(key, '0.0');
      });
    }
    bindBalRange('slBalPort', 'valBalPort', 'bal_port', false);
    bindBalRange('slBalLand', 'valBalLand', 'bal_land', true);
    $('btnResetBal').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      $('slBalPort').value = 0; $('slBalLand').value = 0;
      paintRange($('slBalPort')); paintRange($('slBalLand'));
      $('valBalPort').textContent = '居中'; $('valBalLand').textContent = '居中';
      if (!state.bin) { showToast('横竖屏平衡已归中（预览）'); return; }
      var r = await spkeq('set-multi bal_port=0.0 bal_land=0.0');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        showToast(r.stdout.indexOf('music_recommend=0') >= 0
          ? '已退出音乐推荐，横竖屏平衡已归中'
          : '横竖屏平衡已归中');
      } else {
        showToast('归中失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 500);
    });

    function bindRange(id, valId, key, unit, zeroAsOff) {
      var el = $(id);
      paintRange(el);
      el.addEventListener('input', function () {
        paintRange(el);
        var n = Number(el.value);
        $(valId).textContent = (zeroAsOff && n <= 0) ? '已关闭'
          : ((n > 0 && !zeroAsOff ? '+' : '') + (zeroAsOff ? Math.round(n) : n.toFixed(1)) + unit);
      });
      el.addEventListener('change', function () {
        var v = zeroAsOff
          ? (Number(el.value) > 0 && Number(el.value) < 60 ? 60 : Math.round(Number(el.value)))
          : Number(el.value).toFixed(1);
        if (zeroAsOff) {
          el.value = v;
          paintRange(el);
          $(valId).textContent = v <= 0 ? '已关闭' : (v + unit);
        }
        setParam(key, v);
      });
      if (!zeroAsOff) {
        el.addEventListener('dblclick', function () {
          el.value = 0; paintRange(el); $(valId).textContent = '0.0' + unit;
          setParam(key, '0.0');
        });
      }
    }
    bindRange('slBass', 'valBass', 'bass_trim', ' dB', false);
    bindRange('slMid', 'valMid', 'mid_trim', ' dB', false);
    bindRange('slTreble', 'valTreble', 'treble_trim', ' dB', false);
    bindRange('slHpf', 'valHpf', 'hpf_hz', ' Hz', true);

    $('btnResetTrim').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1400;
      if (!state.bin) {
        setRange('slBass', 'valBass', 0, ' dB', false);
        setRange('slMid', 'valMid', 0, ' dB', false);
        setRange('slTreble', 'valTreble', 0, ' dB', false);
        showToast('三频微调已恢复归零（预览）');
        return;
      }
      var r = await spkeq('set-multi bass_trim=0.0 mid_trim=0.0 treble_trim=0.0');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        showToast(r.stdout.indexOf('music_recommend=0') >= 0
          ? '已退出音乐推荐，三频微调已恢复归零'
          : '三频微调已恢复归零');
      } else {
        showToast('恢复微调失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 500);
    });

    $('swMbc').addEventListener('change', function () { setParam('mbc', this.checked ? '1' : '0'); });
    if ($('swDeesser')) {
      $('swDeesser').addEventListener('change', function () {
        setParam('deesser', this.checked ? '1' : '0', this.checked ? '已开启独立动态去齿音' : '已关闭动态去齿音');
      });
    }
    $('swVolAdapt').addEventListener('change', function () { setParam('vol_adapt', this.checked ? '1' : '0'); });
    $('swAsym').addEventListener('change', function () {
      var on = this.checked;
      if (state.data && state.data.status) state.data.status.asym = on;
      renderWorkbench();
      drawCanvas();
      setParam('asym', on ? '1' : '0');
    });
    var controlQueue = Promise.resolve();
    function submitControl(arg, tip, timeoutMs) {
      if (!state.bin) { if (tip) showToast(tip + '（预览）'); return Promise.resolve(); }
      state.actionSeq++;
      state.dolbyPending = (state.dolbyPending || 0) + 1;
      var isStack = String(arg || '').indexOf('dolby-stack') === 0;
      controlQueue = controlQueue.then(async function () {
        var r = await spkeq(arg, timeoutMs || 15000);
        if (r.code !== 0 || !/^OK /.test((r.stdout || '').trim())) {
          throw new Error(r.stderr || r.stdout || '服务未确认');
        }
        if (/^OK pending-reboot /.test((r.stdout || '').trim())) showToast('已保存，重启手机后生效');
        else if (tip) showToast(tip);
      }).catch(function (e) {
        showToast('杜比设置失败：' + e.message, 'err');
        if (document.activeElement && document.activeElement.blur) document.activeElement.blur();
      }).finally(function () {
        if (--state.dolbyPending === 0) setTimeout(function () { refresh(false, !isStack); }, 60);
      });
      return controlQueue;
    }
    function setDolby(key, val, tip) {
      return submitControl('dolby ' + shArg(key) + (val != null && val !== '' ? ' ' + shArg(val) : ''), tip);
    }
    if ($('swDolbyOn')) {
      $('swDolbyOn').addEventListener('change', function () {
        setDolby('on', this.checked ? '1' : '0', this.checked ? '杜比全景声已开启' : '杜比全景声已关闭');
      });
    }
    if ($('btnDolbyReset')) {
      $('btnDolbyReset').addEventListener('click', function () {
        setDolby('reset', '', '引擎已接受当前情景重置请求');
      });
    }
    if ($('swDolbySplitHp')) {
      $('swDolbyPerBt').addEventListener('change', function () {
        setParam('dolby_per_bt', this.checked ? '1' : '0', this.checked ? '已开启每副耳机独立记忆' : '已恢复蓝牙共用设置');
      });
      $('swDolbySplitHp').addEventListener('change', function () {
        setParam('dolby_split_hp', this.checked ? '1' : '0',
          this.checked ? '已按连接方式记忆耳机杜比' : '已恢复共享耳机预设');
      });
    }
    if ($('swDolbySceneAuto')) {
      $('swDolbySceneAuto').addEventListener('change', function () {
        setParam('dolby_scene_auto', this.checked ? '1' : '0',
          this.checked ? '已开启外放 / 耳机杜比双场景独立记忆' : '已关闭杜比双场景自动切换');
      });
    }
    if ($('swBtAutoRestore')) {
      $('swBtAutoRestore').addEventListener('change', function () {
        setParam('bt_auto_restore', this.checked ? '1' : '0',
          this.checked ? '已开启蓝牙耳机重连自动恢复偏好' : '已关闭重连自动恢复');
      });
    }
    if ($('swBtSmartAbr')) {
      $('swBtSmartAbr').addEventListener('change', function () {
        setParam('bt_smart_abr', this.checked ? '1' : '0',
          this.checked ? '已开启强干扰智能防卡顿降档' : '已关闭智能防卡顿降档');
      });
    }
    function bindSeg(groupId, onPick) {
      var grp = $(groupId);
      if (!grp) return;
      grp.addEventListener('click', function (e) {
        var b = e.target.closest('.seg');
        if (!b) return;
        var v = b.getAttribute('data-val');
        setSeg(groupId, v);
        if (onPick) onPick(v, b);
      });
    }
    var DOLBY_PROF_DESC = {
      '0': '智能模式（Dynamic）：自动识别音频内容并实时优化声场；此模式下部分参数由杜比引擎动态接管',
      '1': '电影模式（Movie）：强化三维环绕声场与清晰人声对白，适合影剧与杜比全景声片源',
      '2': '音乐模式（Music）：呈现细腻器乐层次与均衡三频表现，适合流行与无损音乐',
      '3': '自定义模式（Custom）：完全开放 20 段图形均衡器与各项增强参数，按个人听感自由定制',
      '4': '移动默认（Mobility）：适配户外与日常移动听音环境，兼顾清晰度与耐听度',
      '5': '随行模式（On the Go）：针对步行与开放环境优化中频清晰度与动态响度',
      '6': '通勤模式（Commute）：针对地铁、公交低频噪声环境提升人声与节奏穿透力',
      '7': '旅途模式（Travel）：适配高铁、机舱等持续背景噪声，减少听觉疲劳'
    };
    window.updateDolbyProfDesc = function (v) {
      if ($('dolbyProfDesc')) $('dolbyProfDesc').textContent = DOLBY_PROF_DESC[String(v)] || DOLBY_PROF_DESC['0'];
    };
    var HRIR_DESC = {
      '0': '一加原厂房间模型，恢复系统默认的直达声与混响。',
      '1': 'SADIE II D1 · KU100，替换直达声，保留原厂早期反射和混响。',
      '2': 'SADIE II D2 · KEMAR，替换直达声，保留原厂早期反射和混响。',
      '3': 'FABIAN，替换直达声，保留原厂早期反射和混响。'
    };
    window.updateHrirDesc = function (v) {
      if ($('stackHrirDesc')) $('stackHrirDesc').textContent = HRIR_DESC[String(v)] || HRIR_DESC['2'];
    };
    if ($('segDolbyProfile')) {
      bindSeg('segDolbyProfile', function (v) {
        var names = { '0': '智能', '1': '电影', '2': '音乐', '3': '自定义', '4': '移动', '5': '随行', '6': '通勤', '7': '旅途' };
        updateDolbyProfDesc(v);
        setDolby('profile', v, '杜比场景已切换为：' + (names[v] || v));
      });
    }
    var DOLBY_IEQ_DESC = {
      '0': '关闭：保持原声频响曲线，不启用智能均衡动态补偿',
      '1': '细致（Detailed）：增强高频细节与空间空气感，突出乐器泛音与微动态（杜比全量程 0–16）',
      '2': '均衡（Balanced）：以平直自然为目标实时动态微调，兼顾三频平衡与耐听度（杜比全量程 0–16）',
      '3': '温暖（Warm）：适度柔化高频尖锐感并补厚中低频，人声更温润耐听（杜比全量程 0–16）'
    };
    window.updateDolbyIeqDesc = function (v) {
      if ($('dolbyIeqDesc')) $('dolbyIeqDesc').textContent = DOLBY_IEQ_DESC[String(v)] || DOLBY_IEQ_DESC['0'];
    };
    var AC4_TUNE_DESC = {
      '0': '原声直通：关闭内置调音，原样透传 AC-4 IMS 双耳流，不做额外均衡与增益',
      '1': '清澈均衡：+6 dB 响度，低频饱满、560 Hz 去闷，人声与器乐更清澈通透',
      '2': '动态均衡（默认）：+7.5 dB 响度，贴近杜比动态 EQ 听感，接近普通无损 + 杜比效果',
      '3': '高响厚实：+9 dB 响度，更强低频与厚度，内置软限幅防削波'
    };
    window.updateAc4Desc = function (v) {
      if ($('stackAc4Desc')) $('stackAc4Desc').textContent = AC4_TUNE_DESC[String(v)] || AC4_TUNE_DESC['2'];
    };
    var ATMOS_GAME_DESC = {
      '0': '原厂关闭：不修改系统游戏多声道配置，维持出厂默认行为',
      '1': '空间音频：开启 5.1.2 全景声并交由系统空间音频渲染为双耳声，支持头部追踪转头',
      '2': '双声道下混：开启 5.1.2 全景声并由系统按固定方式混成双声道，不经过空间音频',
      '3': 'GameDAP（默认）需要游戏输出 48 kHz 5.1.2。播放时可在链路检测中查看近期处理记录。'
    };
    window.updateAgDesc = function (v) {
      if ($('stackAgDesc')) $('stackAgDesc').textContent = ATMOS_GAME_DESC[String(v)] || ATMOS_GAME_DESC['3'];
    };
    if ($('segDolbyIeq')) {
      bindSeg('segDolbyIeq', function (v) {
        var names = { '0': '关闭', '1': '细致', '2': '均衡', '3': '温暖' };
        updateDolbyIeqDesc(v);
        if ($('slDolbyIeqAmt')) {
          var off = (v === '0');
          $('slDolbyIeqAmt').disabled = off;
          $('slDolbyIeqAmt').style.opacity = off ? '0.4' : '';
          if ($('valDolbyIeqAmt')) $('valDolbyIeqAmt').textContent = off ? '已关闭' : ('强度 ' + $('slDolbyIeqAmt').value + ' / 16');
        }
        setDolby('ieq', v, '杜比智能均衡：' + (names[v] || v));
      });
    }
    function bindDolbySlider(swId, slId, valId, ctrlId, onKey, amtKey, label, maxVal) {
      var sw = $(swId), sl = $(slId), vl = $(valId), ct = $(ctrlId);
      var cap = maxVal || 10;
      if (sl) paintRange(sl);
      if (sw) {
        sw.addEventListener('change', function () {
          if (ct) ct.classList.toggle('off', !this.checked);
          if (vl) vl.textContent = this.checked ? ((sl ? sl.value : 0) + ' / ' + cap) : '已关闭';
          setDolby(onKey, this.checked ? '1' : '0', label + (this.checked ? '已开启' : '已关闭'));
        });
      }
      if (sl) {
        sl.addEventListener('input', function () {
          paintRange(sl);
          if (vl) vl.textContent = sl.value + ' / ' + cap;
        });
        sl.addEventListener('change', function () {
          var v = Math.round(Number(sl.value));
          if (sw && !sw.checked && v > 0) {
            sw.checked = true;
            if (ct) ct.classList.remove('off');
            setDolby(onKey, '1');
          }
          setDolby(amtKey, String(v), label + '强度：' + v + ' / ' + cap);
        });
      }
    }
    bindDolbySlider('swDolbyDe', 'slDolbyDe', 'valDolbyDe', 'ctrlDolbyDe', 'de_on', 'de_amt', '对白增强', 16);
    bindDolbySlider('swDolbyVl', 'slDolbyVl', 'valDolbyVl', 'ctrlDolbyVl', 'vl_on', 'vl_amt', '音量平衡', 10);
    bindDolbySlider('swDolbyRr', 'slDolbyRr', 'valDolbyRr', 'ctrlDolbyRr', 'rr_on', 'rr_amt', '混响抑制', 10);
    $('swSpeakerGuard').addEventListener('change', function () {
      setParam('speaker_dap_guard',this.checked ? '1' : '0',this.checked ? '已开启外放防叠加' : '已恢复原有外放设置');
    });
    bindSeg('segSpeakerPreset', function (v) {
      setDolby('scene_preset', v, '已切换外放杜比预设');
    });
    if ($('segDolbyHpPreset')) {
      bindSeg('segDolbyHpPreset', function (v) {
        var names = {
          hp_direct: '已关闭耳机杜比，独立 EQ 保持原设置',
          hp_spatial: '透明空间音频（零 EQ 染色 + 双耳虚拟环绕）',
          hp_cinema: '影院沉浸（空间环绕 + 对白与稳压）',
          hp_game: '电竞听声（GameDAP + 脚步声空间定位）',
          hp_commute: '通勤清晰（通勤场景 + 对白增强 + 音量均衡）'
        };
        setDolby('scene_preset', v, '已应用：' + (names[v] || v));
      });
    }
    if ($('swDolbySv')) {
      $('swDolbySv').addEventListener('change', function () {
        setDolby('sv_on', this.checked ? '1' : '0', this.checked ? '扬声器虚拟环绕已开启' : '扬声器虚拟环绕已关闭');
      });
    }
    if ($('swDolbyHv')) {
      $('swDolbyHv').addEventListener('change', function () {
        setDolby('hv_on', this.checked ? '1' : '0', this.checked ? '耳机空间虚拟环绕已开启' : '耳机空间虚拟环绕已关闭');
      });
    }
    if ($('swDolbyBe')) {
      $('swDolbyBe').addEventListener('change', function () {
        setDolby('be_on', this.checked ? '1' : '0', this.checked ? '杜比低音增强已开启' : '杜比低音增强已关闭');
      });
    }
    if ($('swDolbyVb')) {
      $('swDolbyVb').addEventListener('change', function () {
        setDolby('vb_on', this.checked ? '1' : '0', this.checked ? '杜比虚拟低音已开启' : '杜比虚拟低音已关闭');
      });
    }
    $('swDolbyVqe').addEventListener('change', function () {
      setDolby('vqe_on', this.checked ? '1' : '0', this.checked ? '已启用 VQE，请播放语音并核验链路' : '已关闭 VQE');
    });
    $('swDolbyPodcast').addEventListener('change', function () {
      setDolby('podcast_mode', this.checked ? '1' : '0', this.checked ? '已开启播客模式' : '已恢复原情景');
    });
    $('swDolbyVoice').addEventListener('change', function () {
      setDolby('voice_mode', this.checked ? '1' : '0', this.checked ? '已应用语音预设' : '已恢复原情景');
    });
    $('vlTune').addEventListener('click', function () { setDolby('vl_tune','1','已匹配输入、输出电平'); });
    if ($('swDolbyNight')) {
      $('swDolbyNight').addEventListener('change', function () {
        setDolby('night_mode', this.checked ? '1' : '0', this.checked ? '已开启夜间听音模式' : '已关闭夜间听音模式');
      });
    }
    if ($('swDolbyGameDap')) {
      $('swDolbyGameDap').addEventListener('change', function () {
        setDolby('gamedap_on', this.checked ? '1' : '0', this.checked ? '游戏杜比引擎 (GameDAP) 已开启' : '游戏杜比引擎已关闭');
      });
    }
    if ($('btnEnableKeepDolby')) {
      $('btnEnableKeepDolby').addEventListener('click', function () {
        changeMusic('music_hp_mode', 'keep');
      });
    }
    if ($('btnDisableSpatForDap')) {
      $('btnDisableSpatForDap').addEventListener('click', function () {
        setDolby('spatializer_on', '0', '已关闭多声道空间音频，蓝牙立体声已切回杜比总控链路');
      });
    }
    if ($('btnSynergyAlign')) {
      $('btnSynergyAlign').addEventListener('click', function () {
        setDolby('synergy_align', '1', '已一键对齐杜比与扬声器精校协同');
      });
    }
    if ($('slDolbyIeqAmt')) {
      paintRange($('slDolbyIeqAmt'));
      $('slDolbyIeqAmt').addEventListener('input', function () {
        paintRange(this);
        if ($('valDolbyIeqAmt')) $('valDolbyIeqAmt').textContent = '强度 ' + this.value + ' / 16';
      });
      $('slDolbyIeqAmt').addEventListener('change', function () {
        setDolby('ieq_amt', String(Math.round(Number(this.value))), 'IEQ 强度：' + this.value + ' / 16');
      });
    }
    if ($('slDolbyDeDuck')) {
      paintRange($('slDolbyDeDuck'));
      $('slDolbyDeDuck').addEventListener('input', function () {
        paintRange(this);
        if ($('valDolbyDeDuck')) $('valDolbyDeDuck').textContent = this.value + ' / 16';
      });
      $('slDolbyDeDuck').addEventListener('change', function () {
        var v = Math.round(Number(this.value));
        if ($('swDolbyDe') && !$('swDolbyDe').checked && v > 0) {
          $('swDolbyDe').checked = true;
          if ($('ctrlDolbyDe')) $('ctrlDolbyDe').classList.remove('off');
          setDolby('de_on', '1');
        }
        setDolby('de_duck', String(v), '对白背景压低：' + v + ' / 16');
      });
    }
    ['In', 'Out'].forEach(function (side) {
      var sl = $('slDolbyVl' + side), label = $('valDolbyVl' + side);
      if (!sl) return;
      paintRange(sl);
      sl.addEventListener('input', function () {
        paintRange(sl);
        if (label) label.textContent = sl.value + ' dB';
      });
      sl.addEventListener('change', function () {
        var input = side === 'In';
        if ($('swDolbyVl') && !$('swDolbyVl').checked) setDolby('vl_on', '1');
        setDolby(input ? 'vl_in_target' : 'vl_out_target', String(Math.round(Number(sl.value)*16)),
          (input ? '输入参考电平 ' : '输出目标响度 ') + sl.value + ' dB');
      });
    });
    if ($('slDolbyVssd')) {
      paintRange($('slDolbyVssd'));
      $('slDolbyVssd').addEventListener('input', function () {
        paintRange(this);
        if ($('valDolbyVssd')) $('valDolbyVssd').textContent = this.value + ' / 160';
      });
      $('slDolbyVssd').addEventListener('change', function () {
        setDolby('vssd', String(Math.round(Number(this.value))), '虚拟声源距离：' + this.value + ' / 160');
      });
    }

    // 20 段杜比 GEQ 渲染与交互（严格对齐 dax-default.xml 48kHz 实际中心频点）
    var GEQ_FREQS = ['47','141','234','328','469','656','844','1k','1.3k','1.7k','2.2k','3k','3.8k','4.7k','5.8k','7.1k','9k','11.3k','13.9k','19.7k'];
    var DOLBY_GEQ_PRESETS = {
      flat:    [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0],
      open:    [0,8,16,8,0,0,8,16,24,32,40,48,48,40,32,32,24,16,8,0],
      rich:    [40,48,40,32,24,16,8,0,0,8,16,24,24,16,16,8,8,0,0,0],
      focused: [-16,-8,0,8,16,24,32,40,48,48,40,32,24,8,0,-8,-16,-16,-24,-24],
      bass:    [72,80,64,48,24,8,0,0,0,0,8,8,16,16,8,8,0,0,0,0],
      vocal:   [-24,-16,-8,0,8,16,24,32,48,56,56,48,32,16,0,-8,-16,-16,-24,-24]
    };
    var _geqVals = new Array(20).fill(0);
    function geqLimit() { return $('geqFullRange').checked ? 576 : 192; }
    function geqRange() {
      var limit = geqLimit();
      for (var i=0;i<20;i++) {
        var sl = $('geqSl_' + i);
        if (!sl) continue;
        sl.min = String(-limit);
        sl.max = String(limit);
        sl.step = $('geqFine').checked ? '1' : '8';
        sl.value = _geqVals[i];
      }
      drawDolbyGeqCurve();
    }
    $('geqFullRange').addEventListener('change', function () {
      if (!this.checked && _geqVals.some(function (g) { return Math.abs(g)>192; })) {
        this.checked=true; showToast('请先将全部频段调回 ±12 dB 以内'); return;
      }
      geqRange();
    });
    $('geqFine').addEventListener('change', geqRange);
    function drawDolbyGeqCurve() {
      var pathEl = $('dolbyGeqPath'), areaEl = $('dolbyGeqArea');
      if (!pathEl || !areaEl) return;
      var w = 380, h = 68, mid = 34, padX = 8, usableH = 26;
      var pts = [];
      for (var i = 0; i < 20; i++) {
        var x = padX + (i / 19) * (w - padX * 2);
        var y = mid - (_geqVals[i] / geqLimit()) * usableH;
        pts.push([x, y]);
      }
      var d = 'M ' + pts[0][0].toFixed(1) + ' ' + pts[0][1].toFixed(1);
      for (var j = 1; j < pts.length; j++) {
        var cx = ((pts[j - 1][0] + pts[j][0]) * 0.5).toFixed(1);
        d += ' Q ' + pts[j - 1][0].toFixed(1) + ' ' + pts[j - 1][1].toFixed(1) + ', ' + cx + ' ' + ((pts[j - 1][1] + pts[j][1]) * 0.5).toFixed(1);
      }
      var last = pts[pts.length - 1];
      d += ' L ' + last[0].toFixed(1) + ' ' + last[1].toFixed(1);
      pathEl.setAttribute('d', d);
      areaEl.setAttribute('d', d + ' L ' + last[0].toFixed(1) + ' ' + mid + ' L ' + pts[0][0].toFixed(1) + ' ' + mid + ' Z');
    }
    function initDolbyGeqRack() {
      var rack = $('dolbyGeqRack');
      if (!rack || rack.children.length) return;
      for (var i = 0; i < 20; i++) {
        (function (idx) {
          var col = document.createElement('div');
          col.className = 'geq-col';
          var valEl = document.createElement('span');
          valEl.className = 'geq-val';
          valEl.id = 'geqVal_' + idx;
          valEl.textContent = '0';
          var wrap = document.createElement('div');
          wrap.className = 'geq-slider-wrap';
          var sl = document.createElement('input');
          sl.type = 'range';
          sl.className = 'geq-slider';
          sl.id = 'geqSl_' + idx;
          sl.min = '-192';
          sl.max = '192';
          sl.step = '8';
          sl.value = '0';
          sl.addEventListener('input', function () {
            var raw = Math.round(Number(this.value));
            _geqVals[idx] = raw;
            var dbv = raw / 16;
            valEl.textContent = (dbv > 0 ? '+' : '') + String(dbv);
            drawDolbyGeqCurve();
          });
          sl.addEventListener('change', function () {
            setDolby('geq_gains', _geqVals.join(','), '已更新杜比 20 段 GEQ');
          });
          var freqEl = document.createElement('span');
          freqEl.className = 'geq-freq';
          freqEl.textContent = GEQ_FREQS[idx];
          wrap.appendChild(sl);
          col.appendChild(valEl);
          col.appendChild(wrap);
          col.appendChild(freqEl);
          rack.appendChild(col);
        })(i);
      }
      drawDolbyGeqCurve();
    }
    initDolbyGeqRack();
    window.syncDolbyGeqUi = function (arr, fromUser) {
      if (!fromUser && (state.dolbyPending || document.querySelector('#dolbyGeqRack input:active'))) return;
      if (arr.some(function(g) { return Math.abs(g)>192; })) $('geqFullRange').checked=true;
      if (arr.some(function(g) { return g%8 !== 0; })) $('geqFine').checked=true;
      geqRange();
      for (var i = 0; i < 20; i++) {
        var sl = $('geqSl_' + i), vl = $('geqVal_' + i);
        if (!sl || (!fromUser && sl.matches(':active'))) continue;
        var raw = Math.max(-576, Math.min(576, Number(arr[i] || 0)));
        _geqVals[i] = raw;
        sl.value = raw;
        if (vl) {
          var dbv = raw / 16;
          vl.textContent = (dbv > 0 ? '+' : '') + String(dbv);
        }
      }
      drawDolbyGeqCurve();
      if ($('segDolbyGeqPreset')) {
        var matchedKey = '';
        var pkeys = Object.keys(DOLBY_GEQ_PRESETS);
        for (var pk = 0; pk < pkeys.length; pk++) {
          var pa = DOLBY_GEQ_PRESETS[pkeys[pk]];
          var same = true;
          for (var j = 0; j < 20; j++) { if (pa[j] !== _geqVals[j]) { same = false; break; } }
          if (same) { matchedKey = pkeys[pk]; break; }
        }
        var pbtns = $('segDolbyGeqPreset').querySelectorAll('.geq-pre-btn');
        for (var bi = 0; bi < pbtns.length; bi++) {
          pbtns[bi].classList.toggle('active', pbtns[bi].getAttribute('data-val') === matchedKey);
        }
      }
    };
    if ($('segDolbyGeqPreset')) {
      $('segDolbyGeqPreset').addEventListener('click', function (e) {
        var b = e.target.closest('.geq-pre-btn');
        if (!b) return;
        var key = b.getAttribute('data-val');
        var arr = DOLBY_GEQ_PRESETS[key];
        if (!arr) return;
        var btns = $('segDolbyGeqPreset').querySelectorAll('.geq-pre-btn');
        for (var i = 0; i < btns.length; i++) btns[i].classList.toggle('active', btns[i] === b);
        window.syncDolbyGeqUi(arr, true);
        if (key === 'flat') {
          setDolby('geq_flat', '1', '杜比 20 段 GEQ 已归平');
        } else {
          setDolby('geq_gains', arr.join(','), '已应用杜比 GEQ 预设：' + b.textContent);
        }
      });
    }
    if ($('swDolbyGeq')) {
      $('swDolbyGeq').addEventListener('change', function () {
        setDolby('geq_on', this.checked ? '1' : '0', this.checked ? '杜比 20 段 GEQ 已开启' : '杜比 20 段 GEQ 已关闭');
      });
    }
    if ($('btnDolbyGeqFlat')) {
      $('btnDolbyGeqFlat').addEventListener('click', function () {
        window.syncDolbyGeqUi(DOLBY_GEQ_PRESETS.flat, true);
        setDolby('geq_flat', '1', '杜比 20 段 GEQ 已一键归平');
      });
    }

    // 实时音效链核验 (route-check)
    if ($('btnRouteCheck')) {
      $('btnRouteCheck').addEventListener('click', async function () {
        var resEl = $('routeCheckResult');
        if (resEl) { resEl.className = 'route-check-result'; resEl.textContent = '正在核验 AudioFlinger 链路…'; }
        if (!state.bin) { if (resEl) resEl.textContent = '预览模式'; return; }
        var r = await spkeq('route-check');
        if (r.code === 0 && r.stdout) {
          try {
            var info = JSON.parse(r.stdout.trim());
            var parts = [];
            if (info.layout && info.layout !== 'other') {
              parts.push((info.layout === 'mixed' ? '多轨混音' : info.layout) + (info.trackRate ? ' · ' + info.trackRate / 1000 + ' kHz 输入' : ''));
            }
            if (info.dap === 'attached') parts.push('DAP 已挂载');
            else if (info.dap === 'spatializer') parts.push(info.renderer === 'dolby' ? '杜比全景声渲染' : '系统空间音频渲染');
            else if (info.dap === 'idle') parts.push('当前无播放(待机)');
            else if (info.dap === 'missing' && info.game512) parts.push(info.spatThread ? '游戏空间线程未挂载渲染效果' : '游戏混音输出');
            else if (info.dap === 'missing' && info.spatThread === 1) parts.push(info.layout === '2.0' ? '双声道直通 · 未二次空间化' : '空间线程未挂载渲染效果');
            else if (info.dap === 'missing') parts.push('DAP 未挂载');
            else parts.push('多输出/未知');
            if (info.rate > 0) parts.push((info.rate / 1000) + ' kHz 输出');
            if (info.spkeq) parts.push('SpkEq 原生已挂载');
            else if (info.io && !info.spatThread && state.data && state.data.status && state.data.status.activeEngine === 'native_iir') parts.push('此输出无原生 IIR');
            if (info.vqe) parts.push(info.vqeProgress === 1 ? 'VQE 正在处理音频' :
              info.vqeProgress === 0 ? 'VQE 已挂载，未见处理帧增加' : 'VQE 已挂载，处理状态未知');
            if (info.gamedap) parts.push('GameDAP 效果链已挂载');
            if (info.gameLayout) {
              parts.push(info.gameLayout === 'mixed' ? '多条游戏轨，延迟未分离'
                : '游戏轨 ' + info.gameLayout + (info.gameRate ? ' · ' + info.gameRate/1000 + ' kHz' : ''));
              if (info.gameLatencyMs > 0) parts.push('系统估计游戏轨延迟 ' + Math.round(info.gameLatencyMs) + ' ms');
              if (info.gameLayout === '2.0') parts.push('当前游戏输出双声道，未提供 5.1.2 输入');
            }
            var gameMixer = info.game512 && info.mixer && !info.spatThread;
            if (info.game512) {
              if (info.spatThread && info.spat) parts.push('游戏轨走系统空间音频路径');
              else if (gameMixer && info.gameProcessRecent) parts.push('近 4 秒有 GameDAP 5.1.2 处理记录');
              else parts.push('尚未确认游戏 5.1.2 渲染');
              if (!gameMixer && info.gameProcessRecent) parts.push('近期 GameDAP 日志无法归属到当前线程');
            }
            if (info.spat && info.dap !== 'spatializer') parts.push(info.renderer === 'dolby' ? '杜比全景声' : '系统空间音频');
            if (resEl) {
              resEl.textContent = parts.join(' · ');
              var tone = info.dap === 'attached' ? 'ok' : info.dap === 'idle' ? 'warn' : 'err';
              if (info.game512) tone = gameMixer && info.gameProcessRecent ? 'ok' : 'warn';
              if (info.dap === 'spatializer' || (info.spatThread && info.spat)) tone = 'gold';
              resEl.className = 'route-check-result ' + tone;
            }
          } catch (_) {
            if (resEl) { resEl.textContent = r.stdout.trim(); resEl.className = 'route-check-result'; }
          }
        } else if (resEl) {
          resEl.textContent = '核验失败';
          resEl.className = 'route-check-result err';
        }
      });
    }

    $('swTracker').addEventListener('change', function () {
      if (!this.disabled) setDolby('head_tracking', this.checked ? '1' : '0',
        this.checked ? '已开启当前耳机的头追开关' : '已关闭当前耳机的头追开关');
    });
    $('btnGameRoute').addEventListener('click', function () {
      if (this.disabled) return;
      setDolby('spatializer_on', this.dataset.next, this.dataset.next === '0'
        ? '已关闭空间音频，请在游戏中检测处理链路' : '已开启空间音频');
    });
    $('btnPoseCheck').addEventListener('click', async function () {
      var result = $('poseResult');
      if (!state.bin) { result.textContent = '预览模式无法检测'; return; }
      this.disabled = true;
      result.textContent = '正在模拟左右转头和回正…';
      try {
        var r = await spkeq('pose-check', 15000);
        var m = /^POSE PASS ((?:-?\d+\.\d+ ){3}-?\d+\.\d+)$/m.exec(r.stdout || '');
        result.textContent = r.code === 0 && m
          ? '独立实例通过。0°、+45°、−45°、回正的左右能量比为 ' + m[1].split(' ').join('、') + ' dB。未测耳机或播放链路。'
          : '未通过，请检查杜比渲染库和固件兼容性。此项不检测耳机。';
      } catch (e) {
        result.textContent = '自检执行失败，请检查模块状态';
      } finally { this.disabled = false; }
    });
    // 空间音频开关 + 一键归中 + 底层解码栈控制 (dolby-stack)
    if ($('swDolbySpat')) {
      $('swDolbySpat').addEventListener('change', function () {
        setDolby('spatializer_on', this.checked ? '1' : '0', this.checked ? '已开启手机端双耳空间音频' : '已关闭手机端双耳空间音频');
      });
    }
    if ($('btnRecenterSpat')) {
      $('btnRecenterSpat').addEventListener('click', function () {
        if (this.disabled) return;
        setDolby('recenter_spatializer', '1', '空间音频头部追踪中心已归中');
      });
    }
    function setDolbyStack(key, val, tip, timeoutMs) {
      return submitControl('dolby-stack set ' + shArg(key) + ' ' + shArg(val), tip, timeoutMs);
    }
    if ($('btnBootReset')) {
      $('btnBootReset').addEventListener('click', async function () {
        if (!state.bin) { showToast('已清除开机保护锁（预览）'); return; }
        this.disabled = true;
        try {
          var r = await spkeq('boot-reset');
          if (r.code === 0) {
            showToast('已清除开机保护锁，重启后将重新尝试加载杜比栈');
            setTimeout(function () { refresh(false); }, 300);
          } else {
            showToast('解除保护失败：' + (r.stdout || r.stderr), 'err');
          }
        } finally {
          this.disabled = false;
        }
      });
    }
    bindSeg('segRenderer', function (v) {
      if (v !== 'dolby' && v !== 'oplus') return;
      if ($('segRenderer').classList.contains('locked')) return;
      $('segRenderer').classList.add('locked');
      showToast('正在切换耳机渲染器…');
      setDolbyStack('renderer', v, '已切换到' + (v === 'dolby' ? '杜比全景声' : '系统空间音频'), 30000).finally(function () { $('segRenderer').classList.remove('locked'); });
    });
    $('btnReloadHrir').addEventListener('click', function () {
      if (this.disabled) return;
      this.disabled = true;
      setDolbyStack('hrir_reload', '1', '头模文件校验通过，系统已确认加载房间模型');
    });
    if ($('segStackHrir')) {
      bindSeg('segStackHrir', function (v) {
        var n = { '0': '原厂标准头模', '1': 'Neumann KU 100', '2': 'KEMAR (Knowles)', '3': 'FABIAN' };
        updateHrirDesc(v);
        var dolby = state.data && state.data.status && state.data.status.dolby;
        setDolbyStack('hrir', v, '已选择系统头模 ' + (n[v] || v) +
          (dolby && dolby.atmosRenderer ? '，切换到系统空间音频后使用' : '，请重载或重连耳机'));
      });
    }
    if ($('segStackAc4Tune')) {
      bindSeg('segStackAc4Tune', function (v) {
        var n = { '0': '原声直通', '1': '清澈均衡', '2': '动态均衡', '3': '高响厚实' };
        updateAc4Desc(v);
        setDolbyStack('ac4_tune', v, 'AC-4 IMS 调音：' + (n[v] || v) + '（约 0.5 秒实时生效）');
      });
    }
    if ($('segStackAtmosGame')) {
      bindSeg('segStackAtmosGame', function (v) {
        var n = { '0': '原厂关闭', '1': '空间音频', '2': '双声道下混', '3': 'GameDAP' };
        updateAgDesc(v);
        setDolbyStack('atmos_game', v, '游戏全景声已设为：' + (n[v] || v) + '（重启生效）');
      });
    }
    if ($('swStereoDap')) $('swStereoDap').addEventListener('change', function () {
      setDolbyStack('stereo_dap', this.checked ? '1' : '0', this.checked ? '已允许蓝牙双声道 DAP' : '已关闭蓝牙双声道 DAP');
    });
    if ($('swStackFixSpat')) {
      $('swStackFixSpat').addEventListener('change', function () {
        setDolbyStack('fix_spat', this.checked ? '1' : '0', (this.checked ? '已开启' : '已关闭') + ' 空间音频协同（重启生效）');
      });
    }
    if ($('swStackAc4Ims')) {
      $('swStackAc4Ims').addEventListener('change', function () {
        setDolbyStack('ac4_ims', this.checked ? '1' : '0', this.checked ? 'AC-4 IMS 将交由空间音频转头（下首歌生效）' : 'AC-4 IMS 已切回双耳直通');
      });
    }
    if ($('swStackAc4Mc')) {
      $('swStackAc4Mc').addEventListener('change', function () {
        setDolbyStack('ac4_mc', this.checked ? '1' : '0', (this.checked ? '已开启' : '已关闭') + ' AC-4 多声道输出，请重新打开片源');
      });
    }
    if ($('swStackFixAc3')) {
      $('swStackFixAc3').addEventListener('change', function () {
        setDolbyStack('fix_ac3', this.checked ? '1' : '0', (this.checked ? '已开启' : '已关闭') + ' 系统 AC-3/E-AC-3 解码（重启生效）');
      });
    }
    if ($('swStackFreezeOplus')) {
      $('swStackFreezeOplus').addEventListener('change', function () {
        setDolbyStack('freeze_oplus', this.checked ? '1' : '0', (this.checked ? '将在重启后停用' : '将在重启后恢复') + ' OPLUS 音效中心');
      });
    }
    if ($('btCodecPill')) {
      $('btCodecPill').addEventListener('click', function () {
        if (state.lastRouteIsWired && !(state.lastBtCodec && state.lastBtCodec.codec)) {
          showToast('USB / 有线音频已连接，杜比双场景已自动同步');
          return;
        }
        renderBtCodecModal(true);
        openModal('btCodecModal');
      });
    }
    if ($('btnBtCodecBest')) {
      $('btnBtCodecBest').addEventListener('click', function () {
        applyBtCodec('best', '已拉满当前耳机最高编码规格');
      });
    }
    if ($('swHpEqOn')) {
      $('swHpEqOn').addEventListener('change', function () {
        setParam('hp_eq_on', this.checked ? '1' : '0',
          this.checked ? '已开启耳机独立 PEQ 调音槽' : '已关闭耳机独立 PEQ（仅保留杜比增益）');
      });
    }
    if ($('btnHpEqEdit')) {
      $('btnHpEqEdit').addEventListener('click', async function () {
        if (state.saveTimer) await saveNodesNow();
        state.benchScene = 'hp';
        state.loadedSlotKey = null;
        loadNodesForPreset(state.hpPreset, true);
        state.editingCustom = true;
        highlightPresetCards();
        renderWorkbench();
        drawCanvas();
        if ($('graphCard')) $('graphCard').scrollIntoView({ behavior: 'smooth', block: 'start' });
      });
    }

    if ($('swNotifyStatus')) {
      $('swNotifyStatus').addEventListener('change', function () {
        setParam('notify_status', this.checked ? '1' : '0',
          this.checked ? '已开启状态栏常驻通知' : '已关闭状态栏常驻通知');
      });
    }
    $('swAllDev').addEventListener('change', async function () {
      var checked = this.checked;
      state.holdPollUntil = Date.now() + 1400;
      if (!state.bin) {
        showToast(checked ? '耳机连接时也将保持生效（预览）' : '已恢复插耳机自动避让（预览）');
        return;
      }
      var r = await spkeq('all-devices ' + (checked ? '1' : '0'));
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        if (r.stdout.indexOf('music_recommend=0') >= 0) {
          showToast('已退出音乐推荐，耳机连接时将保持生效');
        } else {
          showToast(checked ? '耳机连接时也将保持生效' : '已恢复插耳机自动避让');
        }
      } else {
        showToast('切换失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 550);
    });

    $('segPa').addEventListener('click', function (e) {
      var b = e.target.closest('.seg'); if (!b) return;
      var tier = Number(b.getAttribute('data-val'));
      var cur = (state.data && state.data.status) ? Number(state.data.status.paDrive || 0) : 0;
      if (tier === cur && state.paPendingTier == null) return;
      if (tier === 0) {
        state.paPendingTier = null;
        clearTimeout(state.paConfirmTimer);
        if (cur === 0) {
          setSeg('segPa', '0', null);
          return;
        }
        setParam('pa_drive', '0', '已关闭硬件增压，恢复原厂状态');
        return;
      }
      if (state.paPendingTier !== tier) {
        state.paPendingTier = tier;
        setSeg('segPa', String(cur), String(tier));
        showToast('请 5 秒内再次点击「' + b.textContent + '」确认开启硬件增压', 'warn');
        clearTimeout(state.paConfirmTimer);
        state.paConfirmTimer = setTimeout(function () {
          state.paPendingTier = null;
          setSeg('segPa', String(cur), null);
        }, 5000);
      } else {
        state.paPendingTier = null;
        clearTimeout(state.paConfirmTimer);
        setParam('pa_drive', String(tier), '硬件增压已开启：' + b.textContent);
      }
    });

    $('btnPaReset').addEventListener('click', async function () {
      var r = await spkeq('pa-reset');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        showToast('已解除保护锁止并恢复原厂');
      } else {
        showToast('解除保护失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 650);
    });

    $('btnRefresh').addEventListener('click', function () { refresh(false); showToast('状态已刷新'); });
    $('btnRestart').addEventListener('click', async function () {
      showToast('正在重启音效服务…');
      var r = await spkeq('restart');
      if (r.code !== 0 || r.stdout.indexOf('OK') !== 0) {
        showToast('重启失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 1100);
    });
    $('btnResetAll').addEventListener('click', async function () {
      state.holdPollUntil = Date.now() + 1800;
      var r = await spkeq('reset');
      if (r.code === 0 && r.stdout.indexOf('OK') === 0) {
        state.loadedSlotKey = null;
        showToast('已恢复默认设置（自定义槽位与应用规则已保留）');
      } else {
        showToast('恢复默认失败：' + (r.stdout || r.stderr), 'err');
      }
      setTimeout(function () { refresh(false); }, 800);
    });

    window.addEventListener('resize', function () { closeFilterMenu(); drawCanvas(true); });
    document.addEventListener('visibilitychange', function () {
      state.pageHidden = !!document.hidden;
      if (state.pageHidden) {
        stopPolling();
      } else {
        _cssVarCacheTheme = '';
        _cssVarCache = null;
        if (window.requestAnimationFrame) {
          requestAnimationFrame(function () { drawCanvas(true); });
        } else {
          drawCanvas(true);
        }
        if (state.bin) {
          refresh(false, true).finally(function () { schedulePoll(3000); });
        }
      }
    });
    window.addEventListener('pagehide', function () {
      state.pageHidden = true;
      stopPolling();
    });
    window.addEventListener('pageshow', function (ev) {
      state.pageHidden = !!document.hidden;
      if (!state.pageHidden) {
        if (window.requestAnimationFrame) {
          requestAnimationFrame(function () { drawCanvas(true); });
        }
        if (ev && ev.persisted && state.bin) {
          refresh(false, true).finally(function () { schedulePoll(3000); });
        }
      }
    });
  }

  /* ========================================================= 启动 */
  window.__spkeqTest = Object.freeze({
    evalPresetNetDb: evalPresetNetDb,
    evalCustomNetDb: evalCustomNetDb,
    evalSingleNode: evalSingleNode,
    parseEqText: parseEqText
  });

  function startApp() {
    initPrefs();
    state.nodes = cloneBlueprint('k1_evo');
    bindEvents();
    if (findBridgeObj()) {
      try {
        var cachedRaw = sessionStorage.getItem('spkeq_last_bundle');
        if (cachedRaw) renderBundle(JSON.parse(cachedRaw));
      } catch (_) {}
    }
    highlightPresetCards();
    renderAppRules();
    renderWorkbench();
    drawCanvas(true);

    initBridge().then(function (ok) {
      if (ok) {
        refresh(false, false).finally(function () {
          schedulePoll(3000);
        });
      }
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', startApp);
  } else {
    startApp();
  }
})();
