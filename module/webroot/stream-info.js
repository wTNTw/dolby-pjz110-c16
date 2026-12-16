// ISO BMFF sample entries and ETSI TS 103 190-2 Annex E. No shell or file upload.
(function () {
  'use strict';
  function check(ok) { if (!ok) throw new Error('Unsupported or truncated metadata'); }
  function bits(data) {
    let pos = 0;
    function skip(n) { pos += n; check(pos <= data.length * 8); }
    function get(n) {
      const start = pos;
      skip(n);
      let value = 0;
      for (let i = start; i < pos; i++) value = value * 2 + ((data[i >> 3] >> (7 - i % 8)) & 1);
      return value;
    }
    function align() { skip((8 - pos % 8) % 8); }
    function take(n) {
      check(pos % 8 === 0);
      skip(8 * n);
      return bits(data.subarray(pos / 8 - n, pos / 8));
    }
    return {get, skip, align, take};
  }
  function presentation(b, version) {
    const {get,skip,align} = b;
    const config = get(5);
    check(config === 31 || config <= 5);
    skip(3);
    const id = get(1) ? get(5) : null;
    skip(19);
    const mode = get(1) ? get(5) : null;
    if (mode !== null) {
      if (mode >= 11 && mode <= 14) skip(3);
      skip(24);
    }
    if (get(1) && get(1)) skip(2);
    if (get(1)) { check(get(1)); skip(8 * get(8)); }
    if (config !== 31) skip(1);
    const groups = config === 31 ? 1 : config < 3 ? 2 : config < 5 ? 3 : 2 + get(3);
    let ajoc = false, objects = false;
    for (let group = 0; group < groups; group++) {
      skip(2);
      const channels = get(1), count = get(8);
      check(count && count <= 64);
      for (let i = 0; i < count; i++) {
        skip(2);
        if (get(1)) skip(5);
        if (channels) skip(24);
        else {
          objects = true;
          if (get(1)) {
            ajoc = true;
            if (!get(1)) skip(4);
            skip(6);
          }
          skip(4);
        }
      }
      if (get(1)) {
        skip(3);
        if (get(1)) {
          const len = get(6);
          check(len >= 2 && len <= 41);
          skip(8 * len);
        }
      }
    }
    const virtual = get(1);
    if (get(1)) skip(15 * get(7));
    if (get(1)) skip(66);
    if (get(1)) { align(); skip(8 * get(16)); skip(11 * get(5)); }
    align();
    const ims = version === 2 && mode === 1 && id !== null && virtual;
    check(!(ims && objects));
    return {ims,ajoc,objects,mode};
  }
  function ac4(data) {
    const b = bits(data);
    check(b.get(3) === 1);
    const streamVersion = b.get(7);
    b.skip(5);
    const count = b.get(9);
    check(count && count <= 32);
    if (streamVersion > 1 && b.get(1)) { b.skip(16); if (b.get(1)) b.skip(128); }
    b.skip(66);
    b.align();
    const labels = [];
    for (let i = 0; i < count; i++) {
      const version = b.get(8);
      check(version === 1 || version === 2);
      let size = b.get(8);
      if (size === 255) size += b.get(16);
      const p = presentation(b.take(size), version);
      labels.push(p.ims ? 'IMS 双耳' : p.ajoc ? 'A-JOC 对象编码' : p.objects ? '对象子流'
        : p.mode === 1 ? '双声道' : '声道编码');
    }
    return 'AC-4 · ' + [...new Set(labels)].join(' / ');
  }
  function ddp(data) {
    check(data.length >= 5);
    let pos = 2;
    for (let i = 0; i <= (data[1] & 7); i++) {
      check(pos + 3 <= data.length);
      pos += (data[pos+2] & 30) ? 4 : 3;
    }
    check(pos <= data.length);
    if (pos === data.length) return 'Dolby Digital Plus';
    check(pos + 2 <= data.length && data[pos] === 1 && data[pos+1] >= 1 && data[pos+1] <= 16);
    return 'Dolby Digital Plus · JOC';
  }
  async function inspect(file, meta={}) {
    meta.tracks=0; meta.fragmented=false;
    const labels = [];
    let budget = 2048;
    async function bytes(start, n) {
      check(n <= 65536 && start+n <= file.size);
      const data = await file.slice(start,start+n).arrayBuffer();
      check(data.byteLength === n);
      return new DataView(data);
    }
    const containers = ['moov','trak','mdia','minf','stbl','stsd'];
    async function walk(start,end,depth,entry) {
      while (start < end) {
        check(--budget > 0 && end-start >= 8);
        const h = await bytes(start,8);
        const type = String.fromCharCode(...new Uint8Array(h.buffer,4));
        let size = h.getUint32(0), body = start+8;
        if (size === 1) {
          check(end-start >= 16);
          const ext = await bytes(body,8);
          size = ext.getUint32(0)*4294967296 + ext.getUint32(4);
          body += 8;
        } else if (!size) size = end-start;
        const next = start+size;
        check(next >= body && next <= end && Number.isSafeInteger(next));
        if (depth===0 && type==='moof') meta.fragmented=true;
        if (depth===1 && type==='trak') meta.tracks++;
        if (type === containers[depth]) {
          const child = body + (type === 'stsd' ? 8 : 0);
          check(child <= next);
          await walk(child,next,depth+1);
        } else if (depth === 6 && ['ac-4','ec-3','ac-3'].includes(type)) {
          check(next-body >= 28);
          const audio = await bytes(body,28);
          check(audio.getUint16(8) === 0);
          await walk(body+28,next,7,type);
        } else if (depth === 7 && type === {'ac-4':'dac4','ec-3':'dec3','ac-3':'dac3'}[entry]) {
          const data = new Uint8Array((await bytes(body,next-body)).buffer);
          check(data.length >= 3);
          labels.push(type === 'dac4' ? ac4(data) : type === 'dec3' ? ddp(data) : 'Dolby Digital');
        }
        start = next;
      }
    }
    await walk(0,file.size,0);
    return labels;
  }
  if (typeof module !== 'undefined' && module.exports) module.exports = {inspect,ac4,ddp};
  if (typeof document === 'undefined') return;
  const input = document.getElementById('dolbySourceFile');
  const output = document.getElementById('dolbySourceInfo');
  const save = document.getElementById('ac4Save');
  let selected;
  save.addEventListener('click', async function () {
    if (!selected || save.disabled) return;
    input.disabled=save.disabled=true;
    try {
      output.textContent='正在重建 AC-4 音轨索引…';
      const blob=await window.flattenAc4(selected);
      const path=await window.saveAc4Copy(blob, percent=>{
        output.textContent='正在保存兼容副本 '+percent+'%';
      });
      output.textContent=path ? '已保存到 '+path : '已请求浏览器保存，请检查下载结果';
    } catch (err) {
      output.textContent='保存失败。'+err.message;
    } finally {
      input.disabled=save.disabled=false;
    }
  });
  input.addEventListener('change', async function () {
    const file = input.files[0];
    if (!file) return;
    selected=null;
    save.hidden=true;
    input.disabled = true;
    output.textContent = '正在读取音轨信息…';
    try {
      const meta={};
      const labels = await inspect(file,meta);
      output.textContent = labels.length ? labels.join(' ｜ ') + '。仅表示文件声明，实际输出请在播放时核验。'
        : '未找到可识别的杜比音轨。仅支持未加密 MP4 / M4A。';
      if (meta.fragmented && meta.tracks===1 && labels.length===1 && labels[0].startsWith('AC-4')) {
        selected=file;
        save.hidden=false;
        output.textContent+=' 分片封装播放异常时，可保存普通 MP4 到 Movies。限单音轨、无视频、64 MiB 以内。';
      }
    } catch (_) { output.textContent = '无法确认音轨格式，文件可能不完整或使用了未支持的封装。'; }
    finally { input.value = ''; input.disabled = false; }
  });
})();
