// Run with node --test tests/web/*.mjs. Set CHROME_BIN outside Windows.
import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,mkdtempSync,rmSync,existsSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {pathToFileURL} from 'node:url';
import {Script} from 'node:vm';
const html=readFileSync(new URL('../../src/main/resources/web/map.html',import.meta.url),'utf8');
test('whole inline script parses',()=>new Script(html.split('<script>')[1].split('</script>')[0]));
const chrome=process.env.CHROME_BIN || 'C:/Program Files/Google/Chrome/Application/chrome.exe';
const mock=`<script>
const errors=[];
window.onerror=m=>errors.push(m);
window.onunhandledrejection=e=>errors.push(String(e.reason));
let posts=0, calls=0, fail=true, denied=false, stored=false;
localStorage.setItem('map-code',JSON.stringify('DEMO'));
window.confirm=()=>true;
window.fetch=async(path,opts)=>{
  if(path==='/api/info'){
    calls++;
    if(fail) throw new TypeError('offline');
    if(denied) return new Response('',{status:403});
    return Response.json({worlds:{A:[0,0],B:[2,2]},world:'A',center:[0,0],claims:[],marks:[],admin:true,edit:true,drawing:false,players:true,heights:true});
  }
  if(path==='/api/road'){ posts++; stored=true; throw new TypeError('reply lost'); }
  if(path.startsWith('/api/layers')) return Response.json({
    claims:[],facilities:[],regions:[{name:'Test',boxes:[[0,0,4,4]]}],
    overlays:[{name:'Metro',group:'rail',color:'#abcdef',lines:stored?[[[0,0],[0,8]]]:[],ids:stored?['abc']:[],points:[]}]});
  if(path.startsWith('/api/regions'))return new Response(new ArrayBuffer(4));
  if(path.startsWith('/api/heights'))return new Response(null,{status:204});
  return Response.json([]);
};
</script>`;
const suite=`<script>
const check=(ok,label)=>{if(!ok)errors.push(label)};
const pause=ms=>new Promise(resolve=>setTimeout(resolve,ms));
setTimeout(async()=>{
try {
  check(!info && key==='DEMO' && disconnected,'offline');
  fail=false;
  await pause(2200);draw();
  check(info && !disconnected && key==='DEMO','backoff recovery');
  check(!document.querySelector('#g-other').parentElement.hidden,'players');
  const aside=document.querySelector('aside');
  check(aside.scrollWidth<=aside.clientWidth+1,'horizontal overflow');
  check($('show-regions').getBoundingClientRect().width>=(innerWidth<=720?22:18),'targets');
  const all=$('g-terrain').parentElement.querySelector('input');
  all.click(); all.click(); all.click();
  check(all.checked && !all.indeterminate && $('h-thin').checked,'terrain');
  details(1,1); check(!$('detail').hidden,'details');
  $('show-regions').click();check($('detail').hidden,'hidden layer details');
  $('layerSearch').value='Metro';groups();
  const box=()=>document.querySelector('#g-rail li input');
  check(box().checked && $('g-admin').parentElement.hidden,'search');
  $('layerSearch').value='';$('layerFilter').value='off';groups();
  check(box().checked && box().closest('li').hidden,'filter');
  $('layerFilter').value='all';groups();box().click();
  const slider=document.querySelector('#g-rail input[type=range]');
  slider.value=45;slider.oninput();
  $('grid').click(); $('labels').click();
  go('B');await pause(80);draw();
  check(box().checked && $('grid').checked,'independent worlds');
  go('A');await pause(80);draw();
  check(!box().checked && !$('grid').checked && !$('labels').checked && alpha(drawingKey({group:'rail',name:'Metro'}))===.45,'restore');
  $('resetLayers').click();check(box().checked && $('grid').checked,'reset');
  cx=123;cz=42;scale=4;info.drawing=true;fail=true;
  await poll();check(disconnected,'lost poll');
  fail=false;dispatchEvent(new Event('online'));await pause(100);
  check(!disconnected && !info.drawing && cx===123 && cz===42 && scale===4,'reconnect');
  await saveRoad('add,abc,0,0,0,8,g').catch(()=>{});
  check(posts===1 && notebook('A').size===1,'uncertain write');
  await resume(); await pause(80);
  check(posts===1 && !$('draft').hidden,'no POST replay');
  await $('draftApply').onclick();
  check(posts===1 && notebook('A').size===0,'already applied');
  stageDraft('edit,abc,0,0,0,15',{a:[0,0],b:[0,10]});
  await $('draftApply').onclick();
  check(posts===1 && notebook('A').size===1,'conflict');
  $('draftDrop').click();
  check(!notebook('A').size,'discard');
  denied=true;await load(false);
  check(!info && !key && !localStorage.getItem('map-code') && $('road').hidden,'refused');
} catch(e){errors.push(String(e)+' '+e.stack)}
document.body.textContent=JSON.stringify({errors,width:innerWidth,calls,posts});
},100);
</script>`;
for (const size of ['1366,768','500,840']) test('Chrome map '+size,{skip:!existsSync(chrome)},()=>{
  const root=mkdtempSync(join(tmpdir(),'worldmap-'));
  try{
    const file=join(root,'check.html');
    writeFileSync(file,html.replace('<script>',()=>mock+'<script>').replace('</body>',()=>suite+'</body>'));
    const result=execFileSync(chrome,['--headless=new','--disable-gpu','--no-first-run','--disable-background-networking','--no-default-browser-check','--user-data-dir='+join(root,'profile'),'--force-device-scale-factor=1','--window-size='+size,'--virtual-time-budget=5000','--dump-dom',pathToFileURL(file).href],{encoding:'utf8',windowsHide:true,timeout:25000,stdio:['ignore','pipe','ignore']});
    const json=result.match(/<body>(\{.*\})<\/body>/)?.[1];
    assert.ok(json,'browser did not finish');
    const report=JSON.parse(json);
    assert.deepEqual(report.errors,[]);
    assert.equal(report.width<=720,size.startsWith('500'));
  } finally {
    if(root.startsWith(join(tmpdir(),'worldmap-')))rmSync(root,{recursive:true,force:true,maxRetries:5});
  }
});
