// Convert single-track fragmented AC-4 to ordinary MP4 locally. Never decode audio.
(function () {
  'use strict';
  function check(ok) {
    if (!ok) throw Error('仅支持未加密、时间连续的单音轨 AC-4 分片 MP4');
  }
  function words(...values) {
    const data = new Uint8Array(values.length*4), view = new DataView(data.buffer);
    values.forEach((v,i)=>{ check(Number.isInteger(v) && v>=0 && v<=0xffffffff); view.setUint32(i*4,v); });
    return data;
  }
  function box(type,...parts) {
    const body = new Blob(parts);
    return new Blob([words(body.size+8), type, body]);
  }
  async function flatten(file) {
    if (file.size > 64*1024*1024) throw Error('手机端支持 64 MiB 以内的音频，请用电脑工具处理较大的文件');
    const data = new Uint8Array(await file.arrayBuffer()), view = new DataView(data.buffer);
    const u = pos=>view.getUint32(pos);
    let budget=16000;
    function boxes(parent,skip=0) {
      let pos=parent.p+skip;
      const list=[];
      while (pos<parent.end) {
        check(--budget>0 && pos+8<=parent.end);
        const end=pos+u(pos);
        check(end>=pos+8 && end<=parent.end);
        list.push({type:String.fromCharCode(...data.subarray(pos+4,pos+8)),p:pos+8,end});
        pos=end;
      }
      check(pos===parent.end);
      return list;
    }
    function one(list,type) {
      const items=list.filter(x=>x.type===type);
      check(items.length===1);
      return items[0];
    }
    function raw(b) { return data.subarray(b.p-8,b.end); }
    const root=boxes({p:0,end:data.length}), ftyp=raw(one(root,'ftyp'));
    const moov=boxes(one(root,'moov')), trak=boxes(one(moov,'trak'));
    const mdia=boxes(one(trak,'mdia')), minf=boxes(one(mdia,'minf'));
    const table=boxes(one(minf,'stbl')), desc=one(table,'stsd');
    check(!trak.some(x=>x.type==='edts') && !moov.some(x=>x.type==='pssh'));
    check(u(desc.p+4)===1 && u(one(table,'stsz').p+8)===0);
    const sample=one(boxes(desc,8),'ac-4'), config=boxes(sample,28);
    check(config.length===1 && one(config,'dac4').end-config[0].p>=3);
    const mvhd=one(moov,'mvhd'), mdhd=one(mdia,'mdhd'), tkhd=one(trak,'tkhd');
    function field(b) {
      check(data[b.p]<=1 && b.end-b.p>=(data[b.p]?36:24));
      return b.p+(data[b.p]?20:12);
    }
    const movie=u(field(mvhd)), clock=u(field(mdhd)), id=u(field(tkhd));
    const trex=one(boxes(one(moov,'mvex')),'trex');
    check(movie && clock && id && trex.end-trex.p===24 && u(trex.p+4)===id);
    const sizes=[], runs=[], chunks=[];
    let ticks=0;
    for (let i=0;i<root.length;i++) {
      const frag=root[i];
      if (frag.type!=='moof') continue;
      const mdat=root[i+1];
      check(mdat && mdat.type==='mdat');
      const traf=boxes(one(boxes(frag),'traf'));
      check(traf.every(x=>['tfhd','tfdt','trun'].includes(x.type)));
      const hd=one(traf,'tfhd'), time=one(traf,'tfdt');
      const segments=traf.filter(x=>x.type==='trun');
      check(segments.length>0);
      const flags=u(hd.p);
      check((flags & ~0x3a)===0x20000 && u(hd.p+4)===id);
      let p=hd.p+8;
      check((flags&2 ? u((p+=4)-4) : u(trex.p+8))===1);
      const dt=flags&8 ? u((p+=4)-4) : u(trex.p+12);
      const sz=flags&16 ? u((p+=4)-4) : u(trex.p+16);
      check(p+((flags&32)?4:0)===hd.end);
      check(data[time.p]<=1 && time.end-time.p===(data[time.p]?12:8));
      check((data[time.p] ? u(time.p+4)*4294967296+u(time.p+8) : u(time.p+4))===ticks);
      // Data offsets are relative to moof. Subsequent runs may omit
      // the offset only when they immediately follow the preceding run.
      let cursor=mdat.p;
      for (const run of segments) {
        check(run.end-run.p>=8);
        const f=u(run.p)&0xffffff, count=u(run.p+4);
        check(data[run.p]<=1 && (f & ~0x705)===0 && !((f&4) && (f&1024)));
        check(count && sizes.length+count<=200000);
        p=run.p+8;
        if (f&1) {
          check(p+4<=run.end && frag.p-8+view.getInt32(p)===cursor);
          p+=4;
        } else check(cursor!==mdat.p);
        if (f&4) p+=4;
        const stride=4*((f>>8&1)+(f>>9&1)+(f>>10&1));
        check(p+stride*count===run.end);
        for (let j=0;j<count;j++) {
          const duration=f&256 ? u((p+=4)-4) : dt;
          const size=f&512 ? u((p+=4)-4) : sz;
          if (f&1024) p+=4;
          check(duration && size && ticks+duration<=0xffffffff && cursor+size<=mdat.end);
          if (runs[runs.length-1]===duration) runs[runs.length-2]++;
          else runs.push(1,duration);
          ticks+=duration;
          sizes.push(size);
          cursor+=size;
        }
      }
      check(cursor===mdat.end);
      chunks.push(data.subarray(mdat.p,mdat.end));
    }
    check(sizes.length && root.filter(b=>b.type==='mdat').length===chunks.length);
    function array32(values) {
      const out=new Uint8Array(values.length*4), v=new DataView(out.buffer);
      values.forEach((n,i)=>v.setUint32(i*4,n));
      return out;
    }
    const stbl=box('stbl',raw(desc),box('stts',words(0,runs.length/2),array32(runs)),
      box('stsc',words(0,1,1,sizes.length,1)),box('stsz',words(0,0,sizes.length),array32(sizes)),
      box('stco',words(0,1,ftyp.length+8)));
    function replace(b) {
      if (b.type==='mvex') return new Uint8Array();
      if (b.type==='stbl') return stbl;
      if (b===mvhd || b===mdhd || b===tkhd) {
        const copy=raw(b).slice(), offset=field(b)-b.p+(b===tkhd?16:12);
        const duration=b===mdhd ? ticks : Math.round(ticks*movie/clock);
        check(duration<=0xffffffff);
        copy.set(data[b.p] ? words(0,duration) : words(duration),offset);
        return copy;
      }
      const children=b.type==='trak'?trak:b.type==='mdia'?mdia:b.type==='minf'?minf:null;
      return children ? box(b.type,...children.map(replace)) : raw(b);
    }
    return new Blob([ftyp,box('mdat',...chunks),box('moov',...moov.map(replace))],{type:'audio/mp4'});
  }
  if (typeof module!=='undefined' && module.exports) module.exports=flatten;
  else window.flattenAc4=flatten;
})();
