const assert=require('node:assert/strict');
const flatten=require('../module/webroot/ac4-flat.js');
const {inspect}=require('../module/webroot/stream-info.js');
function words(...values) {
  const b=Buffer.alloc(values.length*4);
  values.forEach((x,i)=>b.writeUInt32BE(x,i*4));
  return b;
}
function box(type,...parts) {
  const body=Buffer.concat(parts);
  return Buffer.concat([words(body.length+8),Buffer.from(type),body]);
}
const dac4=Buffer.from('20a601600000001fffffffe0010afb000001004527a00080','hex');
function file({gap=0,encrypted=false,video=false,size=3,multi=false,delta=0}={}) {
  const entry=box(encrypted?'enca':'ac-4',Buffer.alloc(28),box('dac4',dac4));
  const stbl=box('stbl',box('stsd',words(0,1),entry),box('stsz',words(0,0,0)));
  const header=n=>words(0,0,0,n,0,0);
  const track=box('trak',box('tkhd',header(1)),box('mdia',box('mdhd',header(48000)),box('minf',stbl)));
  const moov=box('moov',box('mvhd',header(1000)),track,video?box('trak'):Buffer.alloc(0),
    box('mvex',box('trex',words(0,1,1,1920,0,0))));
  function fragment(time,bytes) {
    const make=offset=>box('moof',box('traf',box('tfhd',words(0x20000,1)),
      box('tfdt',words(0,time)),...(multi ? [
        box('trun',words(0x301,1,offset,640,1)),
        box('trun',multi==='implicit'?words(0x300,1,1280,2):words(0x301,1,offset+1+delta,1280,2))
      ]:[box('trun',words(0x201,1,offset,size))])));
    return Buffer.concat([make(make(0).length+8),box('mdat',Buffer.from(bytes))]);
  }
  return new Blob([box('ftyp',Buffer.from('mp42')),moov,fragment(0,'abc'),fragment(1920+gap,'def')]);
}
(async()=>{
  const meta={};
  assert.match((await inspect(file(),meta))[0],/A-JOC/);
  assert(meta.fragmented && meta.tracks===1);
  const fixed=await flatten(file());
  assert.match((await inspect(fixed,meta))[0],/A-JOC/);
  assert(!meta.fragmented);
  const b=Buffer.from(await fixed.arrayBuffer());
  assert.equal(b.readUInt32BE(b.indexOf('stts')+16),1920);
  assert.equal(b.readUInt32BE(b.indexOf('mdhd')+20),3840);
  const start=b.readUInt32BE(b.indexOf('stco')+12);
  assert.equal(b.subarray(start,start+6).toString(),'abcdef');
  for (const multi of ['implicit','explicit']) {
    const copy=Buffer.from(await (await flatten(file({multi}))).arrayBuffer());
    assert.equal(copy.readUInt32BE(copy.indexOf('mdhd')+20),3840);
    assert.equal(copy.readUInt32BE(copy.indexOf('stsz')+12),4);
    const p=copy.readUInt32BE(copy.indexOf('stco')+12);
    assert.equal(copy.subarray(p,p+6).toString(),'abcdef');
  }
  for (const delta of [-1,1]) await assert.rejects(flatten(file({multi:true,delta})));
  for(const bad of [{gap:1},{encrypted:true},{video:true},{size:4}]) await assert.rejects(flatten(file(bad)));
  await assert.rejects(flatten(file().slice(0,-1)));
  await assert.rejects(flatten(fixed));
  console.log('AC-4 remux, payload, timing, track count, encryption and truncation passed');
})().catch(e=>{console.error(e);process.exitCode=1});
