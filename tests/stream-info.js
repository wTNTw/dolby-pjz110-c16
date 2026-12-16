const assert = require('node:assert/strict');
const {ac4,ddp,inspect} = require('../module/webroot/stream-info.js');
const hex = v => Buffer.from(v,'hex');
const box = (type, ...items) => {
  const d = Buffer.concat([Buffer.alloc(4),Buffer.from(type),...items]);
  d.writeUInt32BE(d.length);
  return d;
};
function sample(entry, tag, data) {
  let b = box('stsd',hex('0000000000000001'),box(entry,Buffer.alloc(28),box(tag,data)));
  for (const tag of ['stbl','minf','mdia','trak','moov']) b=box(tag,b);
  return b;
}
const ims=hex('20a402400000001fffffffe0020ff880000042000002501000000308c0010ff88000004200000250100000030080');
const bed=hex('20a401400000001fffffffe00113fa8000005880001dfd40400003bc42656e00c0');
const joc=hex('1400200f000110');
assert.match(ac4(ims),/IMS/);
assert.match(ac4(bed),/声道编码/);
assert.doesNotMatch(ddp(hex('0800200f00')),/JOC/);
assert.match(ddp(joc),/JOC/);
for (let n=0;n<ims.length;n++) assert.throws(()=>ac4(ims.subarray(0,n)));
// dac4 from Chromium ac4-only-ajoc-frag.mp4 (Dolby test vector).
assert.match(ac4(hex('20a601600000001fffffffe0010afb000001004527a00080')),/A-JOC/);
// Synthetic single object group with/without b_ajoc. No audio data.
function objectGroup(ajoc) {
  const fields=['11111','000','0','0'.repeat(19),'000','100','00000001','000',
    ajoc?'11000101':'0','0000','00000'].join('');
  const b=Buffer.from(fields.padEnd(Math.ceil(fields.length/8)*8,'0').match(/.{8}/g).map(v=>parseInt(v,2)));
  return Buffer.concat([bed.subarray(0,13),Buffer.from([b.length]),b]);
}
assert.match(ac4(objectGroup(true)),/A-JOC/);
assert.doesNotMatch(ac4(objectGroup(false)),/A-JOC/);
(async()=>{
  const f = sample('ac-4','dac4',ims);
  assert.match((await inspect(new Blob([f])))[0],/IMS/);
  assert.match((await inspect(new Blob([sample('ec-3','dec3',joc)])))[0],/JOC/);
  assert.deepEqual(await inspect(new Blob([box('mdat',f)])),[]);
  await assert.rejects(inspect(new Blob([f.subarray(0,f.length-1)])));
  console.log('MP4 metadata, AC-4, IMS, synthetic A-JOC and DD+ JOC passed');
})().catch(e=>{console.error(e); process.exitCode=1;});
