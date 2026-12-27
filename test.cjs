// Run with Node, playwright-core and CHROME_PATH pointing to a Chromium browser.
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const {chromium}=require('playwright-core');
async function test() {
  const browser=await chromium.launch({executablePath:process.env.CHROME_PATH,headless:true,args:['--disable-background-networking']});
  try {
    const page=await browser.newPage({reducedMotion:'reduce'});
    const errors=[],requests=[];
    page.on('pageerror',e=>errors.push(e.message));
    await page.route('**/*',route=>{requests.push(route.request().resourceType());return route.abort();});
    await page.setContent('<house-view></house-view><house-view-editor></house-view-editor>');
    await page.addScriptTag({type:'module',content:fs.readFileSync(path.join(__dirname,'house-view.js'),'utf8')+
      '\nwindow.testFunctions={sceneWeather,firstHit,meshFor,validate,runoff,SurfaceWeather,speechStage,PauseDetector,readAgenda};'});
    await page.waitForFunction(()=>window.testFunctions);
    await page.evaluate(async()=>{
      const {sceneWeather,firstHit,meshFor,validate}=window.testFunctions;
      const check=(yes,label)=>{ if(!yes) throw new Error(label); };
      const quad=y=>({kind:'roof',points:[[10,y],[70,y],[70,y+10],[10,y+10]],depth:[100,300]});
      const mesh=meshFor([quad(40),quad(20)]);
      for (const wind of [-.45,0,.45]) {
        const hit=firstHit(mesh,500-wind*235.25,wind,200);
        check(hit && Math.abs(hit.y-235.25)<.01 && Math.abs(hit.x-500)<.01,'first surface and wind');
      }
      check(!firstHit(mesh,400,0,50) && !firstHit(mesh,1400,0,200),'outside the mesh');
      for(const cfg of [{photo:'../a.jpg'},{photo:'https://test.invalid/a.png'},{photo:'a.svg'},
        {points:[{x:0,y:2,entity:'switch.load'}]},{first:'sensor.room'},{surfaces:[quad(99)]},
        {surfaces:[{...quad(20),depth:[100,50]}]},{facing:360}]) {
        let fail=false;try{validate(cfg);}catch{fail=true;}check(fail,'reject unsafe input');
      }
      const attrs={temperature_unit:'°C',temperature:0,wind_bearing:270,wind_speed:9,wind_speed_unit:'m/s'};
      const wx={state:'rainy',attributes:attrs};
      check(sceneWeather(wx).temp===0 && sceneWeather(wx).drift>0 && sceneWeather(wx,0).drift<0,'wind and zero temperature');
      check(!sceneWeather({state:'unknown'}).available && !sceneWeather({state:'constructor'}).available,'unknown');
      const card=document.querySelector('house-view'), editor=document.querySelector('house-view-editor');
      const read=sel=>card.shadowRoot.querySelector(sel);
      const cfg={type:'custom:house-view',title:'<b>Demo</b>',weather:'weather.demo',first:'climate.room',vehicle:'sensor.ev',surfaces:[quad(10)]};
      const data={connection:new EventTarget(),user:{id:'A'},states:{
        'weather.demo':wx,'climate.room':{state:'off',attributes:{current_temperature:19,temperature:20}},
        'light.desk':{state:'on',attributes:{friendly_name:'<script>unsafe</script>'}},
        'sensor.ev':{state:'0',attributes:{unit_of_measurement:'%'}}
      }};
      card.setConfig(cfg);card.hass=data;editor.setConfig(cfg);editor.hass=data;
      window.changes=[];editor.addEventListener('config-changed',e=>{window.changes.push(e.detail.config);card.setConfig(e.detail.config);});
      check(read('.title').textContent==='<b>Demo</b>'&&!read('b'),'no markup');
      check(read('.stats').textContent.includes('0%') && read('.stats').textContent.includes('19°'),'measurements');
      check(!card.animate && card.engine.cache.paths.some(p=>p.kind==='roof'),'reduced motion keeps static effects');
      const before=read('.stats').firstChild;
      card.hass={...data,states:{...data.states,'light.unrelated':{state:'on'}}};
      check(read('.stats').firstChild===before,'skip unrelated updates');
      for (const [state,effect] of [['pouring','rain'],['snowy','snow'],['fog','mist'],['cloudy','clear'],['unavailable','clear']]) {
        card.hass={...data,states:{...data.states,'weather.demo':{state,attributes:attrs}}};
        check(card.weather.effect===effect,'condition '+state);
      }
      card.hass=data;
      card.setConfig({...cfg,preview_weather:true,facing:270});
      card.trySnow.click();
      check(card.weather.effect==='snow' && read('.condition').textContent==='Actual · Rain','weather demo labeled');
      card.cancel.click();
      check(card.weather.effect==='rain' && read('.condition').textContent==='Rain','back to live');
      const north=sceneWeather({...wx,attributes:{...attrs,wind_bearing:0}},270);
      const south=sceneWeather({...wx,attributes:{...attrs,wind_bearing:180}},270);
      check(north.drift>0 && south.drift<0,'west facing house');
      card.setConfig(cfg);
      const past=new Date(Date.now()-7300000).toISOString();
      card.hass={...data,states:{...data.states,'weather.demo':{...wx,last_updated:past}}};
      check(card.weather.effect==='clear' && read('.temperature').textContent==='—' && read('.condition').textContent.includes('expired'),'expire stale precipitation');
      card.hass=data;
      data.connection.dispatchEvent(new Event('disconnected'));
      check(read('.temperature').textContent==='—' && !read('.stats').textContent.includes('19°'),'disconnect clears data');
      data.connection.dispatchEvent(new Event('ready'));
      check(read('.condition').textContent==='Rain','reconnect');
      const loads=[];
      const withSun={...data,states:{...data.states,'sun.sun':{state:'above_horizon'}},fetchWithAuth:async p=>{loads.push(p);return new Response(null,{status:404});}};
      card.hass=withSun;
      card.setConfig({...cfg,photo:'night.png',day_photo:'day.png'});
      card.hass={...withSun,states:{...withSun.states,'weather.demo':{...wx,state:'clear-night'}}};
      check(read('.condition').textContent==='Clear','sunrise before the next weather report');
      card.hass={...withSun,states:{...data.states,'sun.sun':{state:'below_horizon'}}};
      check(loads.join(',')==='/media/local/day.png,/media/local/night.png','solar switch');
      card.setConfig(cfg);
      let done;
      const fake=async(url,opts)=>{
        check(url==='/media/local/demo.png' && opts.method==='GET' && opts.redirect==='error','same host only');
        return new Promise(resolve=>{done=resolve;});
      };
      card.hass={...data,fetchWithAuth:fake};
      card.setConfig({...cfg,photo:'demo.png'});
      card.hass={...data,user:{id:'B'},fetchWithAuth:async()=>new Response('',{status:403})};
      done(new Response(new Blob(['old'],{type:'image/png'})));
      await new Promise(r=>setTimeout(r,30));
      check(!read('img').hasAttribute('src')&&read('.photo-status').textContent.includes('unavailable'),'reject prior user image');
      card.setConfig(cfg);card.hass=data;
      const stamp=new Date().toISOString();
      const report={type:'custom:house-view',first:'climate.one',second:'climate.two',
        first_label:'Office',second_label:'Bedroom',weather:'weather.demo',vehicle:'sensor.battery',
        vehicle_label:'Electric car',vehicle_photo:'car.png',charging:'sensor.status'};
      const example={...data,config:{unit_system:{temperature:'°F'}},states:{
        'climate.one':{state:'heat',attributes:{temperature:71,current_temperature:69.5}},
        'climate.two':{state:'heat_cool',attributes:{target_temp_low:65,target_temp_high:75,current_temperature:70,hvac_action:'idle'}},
        'sensor.battery':{state:'0',last_updated:stamp,attributes:{unit_of_measurement:'%'}},
        'sensor.status':{state:'charging',last_updated:stamp},
        'weather.demo':{...wx,attributes:{...attrs,humidity:57,cloud_coverage:65}}
      }};
      const requests=[];
      example.fetchWithAuth=async (url,init)=>{
        requests.push([url,init.method]);
        return new Response(null,{status:404});
      };
      card.hass=example;card.setConfig(report);
      const words=sel=>read(sel).textContent;
      check(words('.climate .key')==='Office' && words('.climate .value')==='69.5°F','zone label and units');
      check(words('.climate .target')==='71°F' && words('.climate .note')==='Heat mode','mode is not activity');
      check(words('.climate:nth-child(2) .target')==='65–75°F' && words('.climate:nth-child(2) .note')==='Idle','range and action');
      check(words('.weather-line').includes('Humidity') && words('.weather-line').includes('57%'),'preserve weather');
      check(words('.vehicle .value')==='0%' && words('.vehicle .note')==='Charging' && words('.reported').includes('HA updated'),'zero charge and state');
      card.hass={...example,states:{...example.states,'sensor.status':{state:'disconnected',last_updated:new Date(Date.now()-3600000).toISOString()}}};
      check(words('.vehicle .note')==='Unplugged' && card.shadowRoot.querySelectorAll('.reported').length===2,'separate EV timestamps');
      card.hass={...example,states:{...example.states,'sensor.status':{state:'unexpected'},'sensor.battery':{state:'150',attributes:{unit_of_measurement:'%'}},'climate.one':{state:'unavailable',attributes:{temperature:60,current_temperature:85}}}};
      check(words('.vehicle .value')==='—' && words('.vehicle .note')==='Status unknown' && !read('.reported'),'invalid charge');
      check(!words('.climate').includes('85') && !words('.climate').includes('60'),'stale thermostat attributes');
      check(requests.length===1 && requests[0][0]==='/media/local/car.png' && requests[0][1]==='GET','load only the vehicle artwork');
      card.hass={...example,connected:false};
      check(!words('.stats').includes('69.5') && !words('.stats').includes('Charging') && read('.vehicle img').hidden && !words('.weather-line'),'disconnect clears data');
      for(const input of [{charging:'switch.demo'},{vehicle_photo:'https://example.invalid/car.png'}]) {
        let fail=false;try{validate(input);}catch{fail=true;}check(fail,'reject invalid secondary inputs');
      }
      // Intersections in depth, runoff, mixed precipitation, snow retention.
      const {runoff,SurfaceWeather,speechStage}=window.testFunctions;
      for (const dz of [-.27,.35]) {
        const hit=firstHit(mesh,500,0,200-dz*235.25,dz);
        check(hit && Math.abs(hit.y-235.25)<.01 && Math.abs(hit.z-200)<.01,'depth intersection');
      }
      const second=firstHit(mesh,500,0,200,0,236);
      check(second && second.y>400,'drip cannot return to its source');
      const downwind=sceneWeather({...wx,attributes:{...attrs,wind_bearing:180}},180);
      check(downwind.depthWind<0 && Math.abs(downwind.drift)<.01,'toward facade');
      const lower={...quad(60),kind:'paving',depth:[301,650]};
      const roof=meshFor([quad(10),lower]);
      check(runoff(roof,.05,0).some(d=>d.lower?.kind==='paving'),'secondary impact');
      const sim=new SurfaceWeather([quad(10),lower]),canvas=document.createElement('canvas');
      const paint=(t,wind,mixed)=>sim.draw(canvas.getContext('2d'),300,150,t,'snow',true,wind,false,.1,mixed);
      paint(0,0,true);
      check(sim.cache.paths.some(p=>p.flake) && sim.cache.paths.some(p=>!p.flake),'sleet');
      const sheet=sim.layer;
      paint(.07,.1,true);
      check(sim.layer===sheet && sheet.age>0,'changing wind preserves deposits');
      sim.draw(canvas.getContext('2d'),300,150,1,'clear',true,0);
      check(!sim.layer && !sim.cache,'clear conditions reset deposits');

      // Only the explicitly configured device. Native more-info handles access.
      const assistant={name:'Guide',agent:'conversation.guide',pipeline:'guide',stt:'stt.demo',tts:'tts.demo'};
      const floors=[{label:'Loft',zone:'first',photo:'floor.png',x:53,y:24}];
      for (const invalid of [{controls:'yes'},{floors:[{...floors[0],photo:'../room.png'}]},
        {floors:[{...floors[0],x:101}]},{floors:[{...floors[0],zone:'vehicle'}]},
        {assistant:{...assistant,agent:'conversation.home_assistant'}},{assistant:{...assistant,stt:'switch.demo'}}]) {
        let blocked=false;try{validate({...cfg,...invalid});}catch{blocked=true;}
        check(blocked,'reject unsafe panel config');
      }
      let log=[],sent=[],swapped=false;
      const session={...data,entities:{'climate.room':{device_id:'one'},'select.mode':{device_id:'one'},
        'sensor.ev':{device_id:'car'},'lock.other':{device_id:'two'},'sensor.out':{device_id:'one',disabled_by:'user'}},
        states:{...data.states,'select.mode':{state:'normal',attributes:{friendly_name:'Mode'}},
          'lock.other':{state:'locked'},'sensor.out':{state:'1'},'conversation.guide':{state:'ok',attributes:{supported_features:0}}},
        fetchWithAuth:async url=>{log.push(url);return new Response(null,{status:404});},
        callWS:async req=>{
          if(req.type==='assist_pipeline/pipeline/list') return {pipelines:[{id:'guide',conversation_engine:swapped?'conversation.other':assistant.agent,
            stt_engine:assistant.stt,tts_engine:assistant.tts,language:'en'}]};
          sent.push(req);
          return {response:{speech:{plain:{speech:'<img>only text'}}},conversation_id:'turn'};
        }};
      let opened=[];
      card.addEventListener('hass-more-info',e=>opened.push(e.detail.entityId));
      card.setConfig({...cfg,floors,assistant,controls:true});card.hass=session;
      check(!log.length,'private plans load on demand');
      read('.stats .climate').click();
      check(log.length===1 && log[0]==='/media/local/floor.png','authenticated plan request');
      check(read('.marker .ring').textContent==='19°','live plan pin');
      card.hass={...session,states:{...session.states,'climate.room':{state:'heat',attributes:{current_temperature:20}}}};
      check(read('.marker .ring').textContent==='20°','pin updates without closing plan');
      read('.detail button').click();
      check(read('.devices').querySelectorAll('button').length===2 && opened.length===0,'related entries only');
      read('.devices button').click();check(opened.join()==='climate.room' && !card.panels.mode,'native more info');
      read('.type').click();let chat=card.panels.chat;
      const question=async value=>{chat.field.value=value;chat.field.oninput();await chat.send(true);};
      await question('What is the temperature inside?');
      check(sent.length===0 && chat.answer.includes('20°'),'answer dashboard question locally');
      await question('Say hi');await question('And again');
      check(sent.length===2 && sent.every(r=>r.type==='conversation/process' && r.agent_id===assistant.agent)
        && !sent[0].conversation_id && sent[1].conversation_id==='turn' && !read('.log img'),'pinned isolated chat and text output');
      swapped=true;await question('A new question');
      check(sent.length===2 && chat.field.value,'changed pipeline fails closed');
      card.hass={...session,user:{id:'B'}};
      check(chat.closed && !chat.field.value && !card.panels.chat && !read('dialog').open,'clear on user change');
      card.hass={...session,states:{...session.states,'conversation.guide':{state:'ok',attributes:{supported_features:1}}}};
      check(read('.ask').disabled,'refuse control-capable agent');
      card.setConfig({...cfg,controls:false});
      check(!read('.stats button') && !read('.ask'),'optional capabilities off by default');

      const {PauseDetector,readAgenda}=window.testFunctions;
      const gate=new PauseDetector(0);
      for(let i=1;i<=6;i++)check(gate.measure(.09,i*50)==='listen','speech continues');
      check(gate.measure(.002,1350)==='listen','short pause');
      check(gate.measure(.002,1500)==='finish','speech ended');
      const empty=new PauseDetector(0);
      empty.measure(.07,300);
      check(empty.measure(.001,8050)==='silent','do not submit noise');
      const agenda=readAgenda('<svg xmlns="http://www.w3.org/2000/svg" data-schema="1" data-first="2026-03-01" data-until="2026-03-15" data-sources="2" data-generated="12" data-zone="America/New_York">'+
        '<text data-start="2026-03-07" data-end="2026-03-09" data-slot="1"><tspan>Busy</tspan></text>'+
        '<text data-start="2026-03-09T02:00:00Z" data-end="2026-03-09T04:00:00Z" data-slot="0">Test &lt;script&gt;</text></svg>');
      check(agenda.events[0].last==='2026-03-08','exclusive all-day end');
      check(agenda.events[1].last==='2026-03-08' && agenda.events[1].first==='2026-03-08','midnight local end');
      check(agenda.events[1].title==='Test <script>','parse only plain text');
      for(const extra of [{agenda:'../test.svg'},{agenda:'https://test.invalid/a.svg'},
        {floors:[{...floors[0],cutaway:{photo:'floor.png',stack:'a.png',x:101,y:50}}]}]){
        let failed=false;try{validate({...cfg,...extra});}catch{failed=true;}check(failed,'invalid protected assets');
      }

      const frames=[];let unsub=0;
      const wire={connected:true,socket:{send:b=>frames.push(b)},subscribeMessage:async (cb,msg,opt)=>{
        check(!opt.resubscribe && msg.start_stage==='stt' && msg.end_stage==='stt','transcription only');
        cb({type:'run-start',data:{runner_data:{stt_binary_handler_id:7}}});
        cb({type:'stt-end',data:{stt_output:{text:'Draft'}}});
        return async()=>{unsub++;};
      }};
      const audio=await speechStage(wire,'guide','stt',{sample_rate:16000},new AbortController().signal,new Uint8Array(3210));
      await Promise.resolve();
      check(audio.text==='Draft' && frames.length===3 && frames[0].length===3201 &&
        frames[2].length===1 && frames.every(b=>b[0]===7) && unsub===1,'tagged frames and cleanup');
      card.setConfig(cfg);card.hass=data;

    });
    const editor=page.locator('house-view-editor');
    await editor.locator('select').last().selectOption('light.desk');
    await editor.locator('.scene').click({position:{x:60,y:40}});
    assert.equal(await page.locator('house-view .pin').count(),1);
    assert.equal(await page.locator('house-view script').count(),0);
    await editor.locator('.row select').first().selectOption('roof');
    for(const [x,y] of [[20,30],[120,30],[125,80],[15,80]])
      await editor.locator('.scene').click({position:{x,y}});
    assert.equal(await page.evaluate(()=>window.changes.at(-1).surfaces.length),2);
    await editor.getByText('Remove',{exact:true}).last().click();
    assert.equal(await page.evaluate(()=>window.changes.at(-1).surfaces.length),1);
    for(const width of [360,790,1560]){
      await page.setViewportSize({width,height:920});
      assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    }
    assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);
    console.log('PASS geometry, weather changes, privacy, reconnect, room and roof editor, responsive layout. No network requests.');
  } finally {await browser.close();}
}
test().catch(err=>{console.error(err);process.exitCode=1;});
