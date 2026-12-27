'use strict';
const find = s => document.querySelector(s);
const all = s => [...document.querySelectorAll(s)];
const put = (s,v) => {find(s).textContent=v};
const symbol = (s,id) => find(s+' use').setAttribute('href','#'+id);
const modes={rain:['Rain','46°',11],snow:['Snow','27°',7],mist:['Fog','53°',3],clear:['Clear','58°',4]};
const reduced=matchMedia('(prefers-reduced-motion: reduce)');
const weather=new SurfaceWeather(sampleSurfaces);
const canvas=find('canvas'), ctx=canvas.getContext('2d');
let mode='rain', playing=!reduced.matches, frame, previous=0;
function render(ms=performance.now()){
  cancelAnimationFrame(frame);
  if(document.hidden) return;
  const motion=playing && !find('dialog[open]');
  const w=Math.min(1672,Math.round(canvas.clientWidth*devicePixelRatio));
  if(w!==canvas.width){canvas.width=w;canvas.height=Math.round(w*941/1672)}
  if(!motion || !previous || ms-previous>=32){
    weather.draw(ctx,canvas.width,canvas.height,ms/1000,mode,motion,-.09,false,.04);
    previous=ms;
  }
  if(motion && mode!=='clear')frame=requestAnimationFrame(render);
}
function redraw(){previous=0;render()}
function setSky(name){
  mode=name;
  const [label,temp,wind]=modes[mode];
  put('#degrees',temp);put('#condition',label);put('#wind','Wind '+wind+' mph');
  symbol('.condition',mode);
  for(const b of all('[data-mode]'))b.setAttribute('aria-pressed',String(b.dataset.mode===mode));
  find('#motion').disabled=mode==='clear';
  redraw();
}
for(const b of all('[data-mode]'))b.onclick=()=>setSky(b.dataset.mode);
function animate(on){
  playing=on; symbol('#motion',on?'pause':'play');
  find('#motion').setAttribute('aria-label',on?'Pause animation':'Play animation');
  redraw();
}
find('#motion').onclick=()=>animate(!playing);
reduced.addEventListener('change',e=>animate(!e.matches));
document.addEventListener('visibilitychange',redraw);
new ResizeObserver(redraw).observe(canvas);
for(const windowLight of all('.window'))windowLight.onclick=()=>{
  windowLight.setAttribute('aria-pressed',String(windowLight.getAttribute('aria-pressed')!=='true'));
};
const device=find('#device'), detail=find('#detail'), wizard=find('#wizard');
for(const dialog of all('dialog')){
  dialog.querySelector('.close').onclick=()=>dialog.close();
  dialog.addEventListener('close',redraw);
}
const rooms=[69,68];
let targets=[71,68], charging=true;
function readings(){
  rooms.forEach((v,i)=>put('#zone'+i,(v===targets[i]?'Idle at ':v<targets[i]?'Heat to ':'Cool to ')+targets[i]+'°'));
  put('#battery',charging?'76% · Charging':'76% · Paused');
  find('.car').innerHTML=evSvg({soc:76,charging,limit:85,plugged:true});
}
function showDevice(i){
  put('#panelTitle',all('.label')[i].textContent);
  if(i<2){
    detail.innerHTML='<p></p><div class="tools"><button aria-label="Lower target">−</button><output aria-live="polite"></output><button aria-label="Raise target">+</button></div>';
    put('#detail p','Room temperature '+rooms[i]+'°F. Try changing the target.');
    const controls=all('#detail button');
    function adjust(delta){
      targets[i]=Math.max(55, Math.min(85,targets[i]+delta));
      put('output',targets[i]+'°F');controls[0].disabled=targets[i]===55;controls[1].disabled=targets[i]===85;
      readings();
    }
    controls[0].onclick=()=>adjust(-1);controls[1].onclick=()=>adjust(1);adjust(0);
  } else if(i===2){
    detail.innerHTML='<p>Battery 76% · Charge limit 85%</p><meter max="100" value="76" aria-label="Battery percentage"></meter><button class="primary"></button>';
    const action=find('#detail button');
    action.textContent=charging?'Pause charging':'Resume charging';
    action.onclick=()=>{charging=!charging;readings();action.textContent=charging?'Pause charging':'Resume charging'};
  } else {
    detail.innerHTML='<p>System online · CPU 18%</p><meter value="18" max="100" aria-label="CPU"></meter><p>Memory 42% · GPU 54°C</p><meter value="42" max="100" aria-label="Memory"></meter>';
  }
  device.showModal();redraw();
}
for(const b of all('[data-panel]'))b.onclick=()=>showDevice(+b.dataset.panel);
find('#reset').onclick=()=>{
  targets=[71,68];charging=true;readings();
  for(const b of all('.window'))b.setAttribute('aria-pressed','true');
  animate(!reduced.matches);setSky('rain');
};
const form=find('#wizard form'), panels=all('#wizard section');
let step=0;
function go(index){
  step=index;
  form.querySelector('.privacy').before(find('#result'));
  panels.forEach((el,i)=>{el.hidden=i!==step});
  put('#stepTitle',panels[step].dataset.title);
  put('#progress','Setup  /  '+(step+1)+' of '+panels.length);
  find('progress').value=step+1;
  find('#back').hidden=!step;
  put('#next',['Continue','Choose devices','Create card','Done'][step]);put('#result','');
  wizard.scrollTop=0;find('#stepTitle').focus({preventScroll:true});
}
function openWizard(){
  wizard.showModal();go(0);redraw();
}
function clearErrors(){
  put('#result','');
  for(const field of all('#wizard input')){
    field.removeAttribute('aria-invalid');field.removeAttribute('aria-describedby');
  }
}
wizard.addEventListener('close',()=>{
  form.reset();clearErrors();put('#yaml','');go(0);
});
find('#setup').onclick=openWizard;
find('.release').onclick=()=>{find('#downloads').showModal();redraw()};
find('#back').onclick=()=>{clearErrors();go(step-1)};
form.oninput=()=>{clearErrors();put('#yaml','')};
form.onsubmit=e=>{
  e.preventDefault();
  if(step===3){wizard.close();return}
  if(step===0){go(1);return}
  clearErrors();
  const result=makeCard(Object.fromEntries(new FormData(form)));
  const invalid=[...panels[step].querySelectorAll('input')].filter(el=>result.errors[el.name]);
  if(invalid.length){
    for(const el of invalid)el.setAttribute('aria-invalid','true');
    const first=invalid[0];
    put('#result',first.parentElement.firstChild.textContent.trim()+'. '+result.errors[first.name]);
    first.setAttribute('aria-describedby','result');
    first.parentElement.after(find('#result'));
    first.focus();return;
  }
  if(step===2){
    if(!result.yaml){go(1);put('#result','Check your house details.');return}
    put('#yaml',result.yaml);
  }
  go(step+1);
};
find('#copy').onclick=async()=>{
  try {
    await navigator.clipboard.writeText(find('#yaml').textContent);
    put('#result','Copied. Paste into a Manual card.');
  } catch {
    const range=document.createRange();range.selectNodeContents(find('#yaml'));
    getSelection().removeAllRanges(); getSelection().addRange(range);
    put('#result','Copy the selected YAML using your device’s Copy command.');
  }
};
find('#save').onclick=()=>{
  const a=document.createElement('a');
  a.href=URL.createObjectURL(new Blob([find('#yaml').textContent],{type:'text/yaml'}));
  a.download='house-view-card.yaml';a.click();setTimeout(()=>URL.revokeObjectURL(a.href),30000);
};
readings();animate(playing);setSky('rain');
window.addEventListener('hashchange',()=>{
  if(location.hash==='#setup' && !wizard.open && !document.querySelector('dialog[open]'))openWizard();
});
if(location.hash==='#setup'||document.body.dataset.offline){
  if(document.body.dataset.offline){
    put('#get','You have the setup kit. Keep the folder together and open README.md for the full guide.');
    find('.release').hidden=true;
  }
  openWizard();
}
