const fs=require('node:fs'), path=require('node:path');
const assert=require('node:assert/strict');
const {chromium}=require('playwright-core');
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true,args:['--mute-audio','--disable-background-networking']});
 try{
  const page=await browser.newPage({reducedMotion:'reduce'}),errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  await page.route('**/*',r=>{errors.push('external request');return r.abort();});
  await page.setContent('<style>body{background:#172337;font:16px system-ui}ha-card{display:block}</style><house-view></house-view>');
  await page.addScriptTag({type:'module',content:fs.readFileSync(path.join(__dirname,'house-view.js'),'utf8')+
    '\nwindow.helpers={readHealth,insights,localDetails,localReading,validate};'});
  await page.waitForFunction(()=>window.helpers);
  await page.evaluate(async()=>{
    const ok=(v,msg)=>{if(!v)throw Error(msg)};
    const el=window.card=document.querySelector('house-view'),root=el.shadowRoot;
    const one=s=>root.querySelector(s);
    const {readHealth,insights,localDetails,validate}=window.helpers;
    const stamp=new Date().toISOString(),at=Math.floor(Date.now()/1000);
    const obj=(state,attributes={})=>({state,attributes,last_updated:stamp,last_changed:stamp});
    const data={v:1,online:true,at,sample:at,free_pct:19,free_gb:200,processor:0,memory:33,
      plex:true,critical_ok:true,critical_time:at-3600,full_ok:false,full_time:at-86400};
    for(const bad of ['unknown','',JSON.stringify({...data,sample:at-400}),JSON.stringify({...data,at:at+60}),JSON.stringify({...data,v:0})])
      ok(!readHealth(obj(bad)).online,'stale or malformed server');
    ok(insights({zones:[],car:{}}).length===0,'no invented values');
    for(const invalid of [{health:'sensor.foo'},{charge_limit:'button.a'},{insights:1},{motion:[{label:'a',entity:'person.a'}]}]){
      let failed=false;try{validate(invalid)}catch{failed=true}ok(failed,'typed config');
    }
    const cfg={title:'Sample House',weather:'weather.test',first:'climate.main',second:'climate.loft',first_label:'Hall',
      first_humidity:'sensor.humidity',vehicle:'sensor.battery',charging:'sensor.status',charge_limit:'number.limit',
      charge_power:'sensor.power',ev_switch:'switch.charge',cable:'binary_sensor.cable',insights:true,controls:true,
      motion:[{entity:'binary_sensor.out',label:'Entry'}],health:'input_text.health',rain_rate:'sensor.rain',
      assistant:{name:'Guide',agent:'conversation.guide',pipeline:'demo',stt:'stt.demo',tts:'tts.demo'}};
    const pct={unit_of_measurement:'%'};
    const states={'climate.main':obj('heat',{current_temperature:68,temperature:71}),
      'climate.loft':obj('auto',{current_temperature:70,target_temp_low:68,target_temp_high:73}),
      'weather.test':obj('sunny',{temperature:54,temperature_unit:'°F'}),'sensor.rain':obj('8',{unit_of_measurement:'mm/h'}),
      'input_text.health':obj(JSON.stringify(data)),'binary_sensor.out':obj('on'),
      'sensor.humidity':obj('55',pct),'sensor.battery':obj('14',pct),'number.limit':obj('80',pct),
      'sensor.status':obj('charging'),'sensor.power':obj('7120',{unit_of_measurement:'W'}),
      'binary_sensor.cable':obj('on'),'switch.charge':obj('on'),'conversation.guide':obj('ok',{supported_features:0})};
    const sent=[],entities={};let unsub=0;
    for(const id of ['climate.main','sensor.humidity'])entities[id]={device_id:'room'};
    for(const id of ['sensor.battery','sensor.status','switch.charge','number.limit','binary_sensor.cable','sensor.power'])entities[id]={device_id:'ev'};
    const conn=new EventTarget();
    conn.subscribeMessage=async(cb,m)=>{
      ok(m.type==='weather/subscribe_forecast'&&m.forecast_type==='hourly','forecast read only');
      cb({forecast:[{datetime:stamp,condition:'cloudy',temperature:66,precipitation_probability:40}]});
      return async()=>{unsub++};
    };
    const hass={user:{id:'a'},connection:conn,entities,states,config:{unit_system:{temperature:'°F'}},callWS:async r=>sent.push(r)};
    window.demo={cfg,hass};
    el.setConfig(cfg);el.hass=hass;
    ok(el.weather.effect==='rain'&&el.heavy,'local rain controls effects');
    ok(one('.humidity').textContent==='55% RH','humidity');
    ok(one('.brief').children.length===3&&one('.brief').firstChild.textContent.includes('Backup'),'rank and truncate');
    ok(localDetails(el.facts,'why these highlights').includes('Backup needs attention'),'explain locally');
    ok(localDetails(el.facts,'is the car plugged in').includes('connected'),'actual cable');
    ok(localDetails(el.facts,'how is the server').includes('0% CPU'),'zero');
    ok(localDetails(el.facts,'is anyone home').includes('cannot confirm'),'no identity guesses');
    for(const q of ["Is there anyone at the house?", "Who's home?", "Any motion outside?", "Is anybody inside?"]){
      const answer=window.helpers.localReading({card:el,cfg},q);
      ok(answer.includes('Entry')&&answer.includes('cannot confirm'),'local exterior answer');
    }
    ok(localDetails({...el.facts,motion:[]},'anyone home').includes('No outdoor motion readings'),'no sensors');
    ok(localDetails({...el.facts,motion:[{state:'No motion'},{state:'Unavailable'}]},'any motion').includes('Some sensors are unavailable'),'partial motion');
    ok(!window.helpers.localReading({card:el,cfg},'Open the garage if anyone is home'),'no command');
    one('.system-links [data-open="system"]').click();
    ok(one('.health').textContent.includes('Error')&&one('.health').textContent.includes('Motion detected'),'health and events');
    el.panels.close();one('.system-links [data-open="weather"]').click();
    await Promise.resolve();ok(one('.timeline').textContent.includes('40% chance'),'hourly weather');
    el.panels.close();await Promise.resolve();await Promise.resolve();ok(unsub===1,'unsubscribed forecast');
    one('.stats .vehicle').click();
    ok(one('.ev-stage svg .ev-flow') && one('.telemetry').textContent.includes('7.1 kW'),'EV flow and W conversion');
    ok(!one('.ev-stage script')&&!one('.ev-stage image'),'local drawing');
    let open;el.addEventListener('hass-more-info',e=>open=e.detail.entityId);
    one('[data-control="charge_limit"]').click();ok(open==='number.limit'&&!sent.length,'native handoff only');
    ok(one('.readback').textContent.includes('80%')&&!one('.readback').textContent.includes('→'),'initial setting only');
    const latest=new Date(Date.now()+1000).toISOString();
    const limit={...states['number.limit'],state:'75',last_updated:latest,context:{user_id:null}};
    el.hass={...hass,states:{...states,'number.limit':limit}};
    ok(one('.readback').textContent.includes('80% → 75%')&&one('.readback').textContent.includes('Reported')&&
      !/you (changed|set)|done|success/i.test(one('.readback').textContent),'timestamped HA state without causal claim');
    el.hass={...hass,states:{...states,'number.limit':{...limit,state:'unavailable'}}};
    ok(one('.readback').textContent.includes('unavailable')&&!one('.readback').textContent.includes('75%'),'lost readback');
    el.hass={...hass,user:{id:'other'}};
    ok(!one('.readback').textContent&&!el.panels.watch,'viewer change drops readback');
    el.hass=hass;
    one('.stats .climate').click();one('[data-control="first"]').click();
    ok(open==='climate.main'&&!sent.length,'thermostat native handoff');
    const sample={...states['climate.main'].attributes,current_temperature:69};
    el.hass={...hass,states:{...states,'climate.main':{...states['climate.main'],attributes:sample,last_updated:latest}}};
    ok(!one('.readback').textContent.includes('→'),'ambient temperature not an acknowledgement');
    el.hass={...hass,states:{...states,'climate.main':{...states['climate.main'],attributes:{...sample,temperature:72},last_updated:latest}}};
    ok(one('.readback').textContent.includes('71°F → Heat · 72°F'),'climate update');
    one('.readback button').click();
    ok(!one('.readback').textContent&&!el.panels.watch,'dismiss clears watch');
    el.hass=hass;
    one('.why').click();
    ok(one('.why').getAttribute('aria-expanded')==='true'&&one('.reason-list').textContent.includes('55%')&&
      one('.reason-list').textContent.includes('Full backup reported an error.'),'live explanations');
    el.hass={...hass,states:{...states,'sensor.humidity':obj('unavailable',pct),
      'sensor.status':{...states['sensor.status'],last_updated:new Date(Date.now()-14400000).toISOString()}}};
    ok(!one('.reason-list').textContent.includes('55%')&&one('.reason-list').textContent.includes('Humidity unavailable')&&
      one('.reason-list').textContent.includes('Older charging report')&&one('.reason-list').textContent.includes('4 h ago'),'no stale diagnosis');
    ok(!one('.reason-list button')&&!one('.reason-list a'),'no share surface');
    one('dialog').dispatchEvent(new Event('cancel',{cancelable:true}));
    ok(root.activeElement===one('.why') && one('.why').getAttribute('aria-expanded')==='false','return focus after explanation');
    el.hass=hass;
    one('.stats .climate').click();
    ok(one('.climate-focus')&&one('.telemetry').textContent.includes('55%'),'climate overview');
    el.panels.close();
    el.hass={...hass,entities:{...entities,'binary_sensor.cable':{device_id:'other'}}};
    ok(el.facts.car.cable===null,'wrong vehicle fails closed');
    el.hass={...hass,connected:false};
    ok(!one('.brief').childElementCount&&!one('.system-links').childElementCount,'disconnect');
    el.hass=hass;one('.actions .type').click();
    const chat=el.panels.chat;
    chat.direct=true;
    chat.auto=true;
    chat.setCall(true);
    chat.field.value='An unrelated question';
    chat.field.oninput();
    await chat.send();
    ok(!chat.calling&&!chat.auto&&chat.field.value==='An unrelated question'&&chat.state.textContent.includes('Draft only')&&!sent.length,
      'no automatic cloud voice requests');
    chat.field.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',cancelable:true}));
    await Promise.resolve();
    ok(!sent.length&&chat.field.value,'Enter keeps nonlocal draft');
    const originalCall=hass.callWS;
    hass.callWS=async req=>{
      if(req.type==='assist_pipeline/pipeline/list')return {pipelines:[{id:'demo',conversation_engine:'conversation.guide',stt_engine:'stt.demo',tts_engine:'tts.demo'}]};
      sent.push(req);return {response:{speech:{plain:{speech:'An answer'}}}};
    };
    chat.sendButton.click();
    await new Promise(resolve=>setTimeout(resolve,0));
    ok(sent.length===1 && sent[0].type==='conversation/process'&&sent[0].text==='An unrelated question' && !chat.field.value,'explicit Send makes one agent request');
    hass.callWS=originalCall;sent.length=0;
    chat.field.value='What was the last backup?';
    chat.field.oninput();await chat.send();
    ok(chat.answer.includes('critical backup')&&!sent.length,'automatic local read');

    let turns=0,stopped=0;
    chat.context={state:'running',close:async()=>{}};
    chat.capture=()=>{turns++;chat.stream={getTracks:()=>[{stop:()=>stopped++}]};chat.setBusy('recording','Listening');};
    chat.auto=true;chat.setCall(true);chat.afterReply(chat.signal.signal);
    await new Promise(done=>setTimeout(done,550));
    ok(turns===1 && chat.calling,'follow-up after playback');
    chat.endCall('End');ok(!chat.calling&&!chat.stream&&stopped===1,'hangup releases mic');
    chat.context={state:'running',close:async()=>{}};chat.auto=true;chat.setCall(true);chat.afterReply(chat.signal.signal);
    el.hass={...hass,user:{id:'b'}};
    await new Promise(done=>setTimeout(done,550));ok(chat.closed&&turns===1&&!sent.length,'cancel on user change');
    el.hass=hass;
  });
  for(const width of [360,820,1440,1920]){
    await page.setViewportSize({width,height:1060});
    await page.evaluate(()=>{window.card.panels.close();window.card.shadowRoot.querySelector('.why').focus()});
    await page.keyboard.press('Enter');
    assert(await page.evaluate(()=>window.card.panels.mode==='explain'&&window.card.panels.box.contains(window.card.shadowRoot.activeElement)));
    await page.keyboard.press('Escape');
    await page.waitForFunction(()=>window.card.shadowRoot.activeElement===window.card.panels.why&&!window.card.panels.box.open,null,{timeout:3000});
    for(const mode of ['home','vehicle','first','systems','explain']){
      const overflow=await page.evaluate(k=>{
        const p=window.card.panels;p.close();
        if(k==='systems')p.systems();else if(k==='explain')p.explain();else if(k!=='home')p.device(k);
        const node=k==='home'?document.documentElement:p.box;
        return node.scrollWidth-node.clientWidth;
      },mode);
      assert(overflow<=1,mode+' '+width+' overflow '+overflow);
      if(process.env.HOUSE_TEST_ART&&width===820)await page.screenshot({path:path.join(process.env.HOUSE_TEST_ART,mode+'.png')});
    }
  }
  assert.deepEqual(errors,[]);console.log('PASS insights, rain, humidity, health expiry, EV binding, native readback, forecast, local voice consent, diagnosis, keyboard and layouts');
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1});
