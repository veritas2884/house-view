const assert=require('node:assert/strict');
const {chromium}=require('playwright-core');
const {pathToFileURL}=require('node:url');
const fs=require('node:fs');
const path=require('node:path');
const {execFileSync}=require('node:child_process');
const root=path.resolve(__dirname,'..');
const web=process.argv[2]||pathToFileURL(path.join(root,'build/public/index.html')).href;
const offline=name=>pathToFileURL(path.join(root,'build',name)).href;
const app=fs.readFileSync(path.join(root,'house-view.js'),'utf8');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true,args:['--disable-background-networking']});
 try{
  const errors=[];
  for(const [width,url] of [[1280,web],[390,web],[320,web],[768,offline('Set up House View.html')]]){
   const page=await browser.newPage({viewport:{width,height:830},reducedMotion:'reduce',acceptDownloads:true});
   page.setDefaultTimeout(5000);
   const requests=[];
   page.on('pageerror',e=>errors.push(e.message));
   page.on('console',m=>{if(m.type()==='error')errors.push(m.text().slice(0,120))});
   page.on('request',r=>{if(/^https?:/.test(r.url()))requests.push(r.url())});
   await page.goto(url,{waitUntil:'networkidle'});
   const before=requests.length;
   const click=s=>page.locator(s).click();
   const fill=(k,v)=>page.locator('[name='+k+']').fill(v);
   const fits=()=>page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth && [...document.querySelectorAll('dialog[open]')].every(x=>x.scrollWidth<=x.clientWidth+1));
   assert(await fits());
   if(width!==768){
    assert(await page.locator('.plate img').evaluate(i=>i.naturalWidth===1672));
    for(const mode of ['snow','mist','clear','rain']){
     await click('[data-mode='+mode+']');
     assert.equal(await page.getAttribute('[data-mode='+mode+']','aria-pressed'),'true');
     assert.equal(await page.evaluate(()=>{const c=document.querySelector('canvas');return c.getContext('2d').getImageData(0,0,c.width,c.height).data.some(x=>x)}),mode!=='clear');
    }
    await click('#motion');await page.waitForTimeout(120);await click('#motion');
    await click('.den');assert.equal(await page.getAttribute('.den','aria-pressed'),'false');
    await click('[data-panel="0"]');await click('#detail button:last-child');await click('#device .close');
    assert.match(await page.textContent('#zone0'),/72/);
    await click('[data-panel="2"]');await click('#detail button');await page.keyboard.press('Escape');
    assert.match(await page.textContent('#battery'),/Paused/);
    await click('#reset');await click('.release');
    assert.equal(await page.getAttribute('#downloads .release-link','href'),'https://github.com/veritas2884/house-view/releases/latest/download/House-View-Setup.zip');
    assert.match(await page.getAttribute('#downloads .aside a','href'),/\/blob\/main\/AI_SETUP\.md$/);
    await click('#downloads .close');await click('#setup');
   }
   await click('#next');await click('#next');assert(await page.locator('[name=photo]').evaluate(el=>document.activeElement===el));
   await fill('photo','example.png');await fill('weather','weather.sky');await fill('facing','360');
   await click('#next');assert(await page.locator('[name=facing]').evaluate(el=>document.activeElement===el));await fill('facing','235');
   await fill('title','Guest "Test": #1');await click('#next');assert(await fits());
   await fill('first','climate.main');await fill('vehicle','sensor.battery');await click('#next');
   assert(await fits());const yaml=await page.textContent('#yaml');
   const data=JSON.parse(execFileSync(process.env.PYTHON||'python3',['-c','import sys,yaml,json;print(json.dumps(yaml.safe_load(sys.stdin.read())))'],{input:yaml}));
   assert.deepEqual(data,{type:'custom:house-view',controls:false,title:'Guest "Test": #1',photo:'example.png',weather:'weather.sky',facing:235,first:'climate.main',vehicle:'sensor.battery'});
   const [download]=await Promise.all([page.waitForEvent('download'),click('#save')]);
   assert.equal(fs.readFileSync(await download.path(),'utf8'),yaml);
   await click('#next');await page.waitForFunction(()=>!document.querySelector('#wizard').open && !document.querySelector('[name=photo]').value);
   assert.equal(await page.textContent('#yaml'),'');
   assert.equal(requests.length,before);assert(requests.every(r=>new URL(r).origin===new URL(url).origin));
   assert(await page.evaluate(()=>!window.localStorage.length&&!window.sessionStorage.length));
   await page.close();
   const verify=await browser.newPage();await verify.setContent('<house-view></house-view>');
   await verify.addScriptTag({type:'module',content:app});
   await verify.evaluate(async cfg=>{await customElements.whenDefined('house-view');document.querySelector('house-view').setConfig(cfg)},data);
   await verify.close();
   console.log('PASS',width,'layout, wizard, YAML download, card acceptance, no form traffic');
  }
  const page=await browser.newPage();page.setDefaultTimeout(6500);
  page.on('pageerror',e=>errors.push(e.message));
  page.on('request',r=>{if(/^https?:/.test(r.url()))errors.push('Unexpected offline request')});
  await page.goto(offline('Try House View.html'));
  await page.waitForFunction(()=>[...document.querySelector('house-view').shadowRoot.querySelectorAll('img')].some(i=>i.naturalWidth>100));
  await page.click('[data-sky=snowy]');await page.click('#edit');assert(await page.locator('house-view-editor input').first().isVisible());
  assert.deepEqual(errors,[]);console.log('PASS offline card tour and editor');
 }finally{await browser.close()}
})().catch(e=>{console.error(e);process.exitCode=1});
