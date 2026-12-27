// House View 0.6 · Home Assistant dashboard card with optional native controls and conversation.
// Raw HA state, labels and configuration never enter HTML markup.
const TYPE = 'house-view';
const LIMIT = 12;
const validPhoto = name => typeof name === 'string' && /^[A-Za-z0-9][A-Za-z0-9_-]{0,79}\.(?:jpe?g|webp|png)$/i.test(name);
const validId = (value, domain) => typeof value === 'string' && value.startsWith(domain + '.') && /^[a-z_]+\.[a-z0-9_]+$/.test(value);
const fields = [
  ['weather','Weather','weather'], ['first','Thermostat','climate'], ['second','Second thermostat','climate'],
  ['vehicle','Vehicle battery (%)','sensor'], ['system','Server metric','sensor'], ['gpu','GPU metric','sensor']
];
// All optional measurements are bound to explicitly chosen entities. A timestamp
// on a sensor can be its last change, not the time the hardware was polled.
const extraFields=[
  ['first_humidity','First zone humidity','sensor'],['second_humidity','Second zone humidity','sensor'],
  ['cable','Charge cable','binary_sensor'],['charge_limit','Charge limit','number'],
  ['charge_power','Charger power','sensor'],['charge_rate','Charge rate','sensor'],
  ['charge_eta','Charge completion','sensor'],['ev_switch','Charging control','switch'],
  ['ev_port','Charge port','cover'],['ev_climate','Cabin climate','climate'],
  ['health','Server health helper','input_text'],['rain_rate','Local rain rate','sensor']
];
const scalar=(x,min=-1e6,max=1e6)=>normal(x)&&+x>=min&&+x<=max?+x:null;
const show=(v,suffix='')=>v===null||v===undefined?'—':decimal(v)+suffix;
const instant=s=>Date.parse(s?.last_reported||s?.last_updated);
const recent=(at,seconds)=>Number.isFinite(at)&&Date.now()-at>=-30000&&Date.now()-at<seconds*1000;
const localTime=t=>Number.isFinite(t)?new Date(t).toLocaleString([], {month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}):'—';
function readHealth(state) {
  const missing={online:false};
  if (!available(state)) return missing;
  try {
    const d=JSON.parse(state.state);
    if (d.v!==1 || d.online!==true || !recent(d.at*1000,360) || !recent(d.sample*1000,360)) return missing;
    const age=v=>typeof v==='number' && v>0 && v*1000<=Date.now()+5000?Math.max(0,(Date.now()-v*1000)/3600000):null;
    const flag=v=>typeof v==='boolean'?v:null;
    return {online:true,asOf:d.sample*1000,processor:scalar(d.processor,0,100),memory:scalar(d.memory,0,100),
      freePct:scalar(d.free_pct,0,100),freeGb:scalar(d.free_gb,0,1e9),plex:flag(d.plex),
      backupHours:age(d.critical_time),backupOk:flag(d.critical_ok),fullHours:age(d.full_time),fullOk:flag(d.full_ok)};
  } catch {return missing;}
}
function houseFacts(cfg,hass,wx) {
  const states=hass?.states||{},get=k=>states[cfg[k]], registry=hass?.entities;
  const unit=hass?.config?.unit_system?.temperature;
  const linked=(key,base)=>{
    const s=get(key),dev=registry?.[cfg[base]]?.device_id;
    if(!available(s)||!dev||registry?.[cfg[key]]?.device_id!==dev) return null;
    return s;
  };
  const percent=s=>available(s)&&s.attributes?.unit_of_measurement==='%'?scalar(s.state,0,100):null;
  const zones=['first','second'].filter(k=>cfg[k]).map(key=>{
    const s=get(key),a=available(s)?s.attributes||{}:{},temp=scalar(a.current_temperature);
    const low=scalar(a.target_temp_low),high=scalar(a.target_temp_high),target=s?.state==='off'?null:
      low!=null&&high!=null&&temp!=null?Math.max(low,Math.min(high,temp)):scalar(a.temperature);
    return {key,label:caption(cfg[key+'_label'])||caption(a.friendly_name)||'Thermostat',temp,target,
      humidity:percent(get(key+'_humidity'))??scalar(a.current_humidity,0,100)};
  });
  const ev=k=>linked(k,'vehicle');
  const cable=ev('cable'), power=ev('charge_power'),rate=ev('charge_rate'),status=ev('charging');
  const charging=['charging','starting','stopped','no_power','complete','disconnected','scheduled'].includes(status?.state)?status.state:null;
  const kw=power?.attributes?.unit_of_measurement==='kW'?scalar(power.state,0,1000):
    power?.attributes?.unit_of_measurement==='W'&&scalar(power.state,0)!==null?+power.state/1000:null;
  const car=cfg.vehicle?{battery:percent(get('vehicle')),charging,limit:percent(ev('charge_limit')),kw,
    cable:cable?.state==='on'?true:cable?.state==='off'?false:null,rate:scalar(rate?.state,0),
    rateUnit:caption(rate?.attributes?.unit_of_measurement),eta:Date.parse(ev('charge_eta')?.state),
    updated:instant(status),cableAt:instant(cable)}:null;
  const server=cfg.health?readHealth(get('health')):null;
  const weather=wx?.available?{temp:wx.unit===unit?wx.temp:null,rain:wx.effect==='rain',
    humidity:scalar(get('weather')?.attributes?.humidity,0,100)}:null;
  const motion=(cfg.motion||[]).map(m=>{
    const s=states[m.entity];
    return {label:caption(m.label),state:s?.state==='on'?'Motion detected':s?.state==='off'?'No motion':'Unavailable',
      active:s?.state==='on',time:Date.parse(s?.last_changed)};
  });
  return {unit,zones,car,server,weather,motion,serverName:caption(cfg.server_label).toLowerCase()};
}
function insights(f) {
  // Priority per category. Never infer a fault from charging inactivity or
  // a room's occupancy from an exterior motion sensor.
  const best=new Map();
  const add=(key,priority,title,detail)=>{
    if(!best.has(key)||best.get(key).priority<priority) best.set(key,{key,priority,title,detail});
  };
  const s=f.server,c=f.car,w=f.weather;
  if(s) {
    if(!s.online) add('system',3,'Server data unavailable','Check the last update');
    else {
      if(s.backupOk===false || s.fullOk===false) add('system',3,'Backup needs attention','Last run reported an error');
      if(s.freePct!==null && s.freePct<=15) add('system',s.freePct<=8?3:2,'Storage running low',show(s.freePct,'% free'));
      if(s.backupHours!==null && s.backupHours>=36) add('system',2,'Check critical backup',Math.floor(s.backupHours)+' hours since last run');
      if(s.plex===false) add('system',2,'Plex check failed','Open server status');
    }
  }
  if(c && recent(c.updated,7200)) {
    if(c.charging==='no_power') add('vehicle',3,'Charger reports no power','Check charging controls');
    if(c.charging==='charging') add('vehicle',1,'Charging'+(c.kw!==null?' at '+show(c.kw,' kW'):''),
      show(c.battery,'%')+(c.limit!==null?' · Limit '+show(c.limit,'%'):''));
    else if(c.cable===true && c.charging==='stopped' && c.limit!==null && c.battery!==null && c.battery<c.limit)
      add('vehicle',c.battery<=20?2:1,'Charging paused','Connected · Below charge limit');
    else if(c.battery!==null && c.battery<=20 && c.cable===false)
      add('vehicle',2,'Low battery',show(c.battery,'%')+' · Cable disconnected');
  }
  const band=f.unit==='°C'?1.5:3;
  for(const z of f.zones){
    const {temp:t,target:tg,humidity:h,label}=z;
    if(t!==null && tg!==null && Math.abs(t-tg)>=band) add(z.key,1,label,show(Math.abs(t-tg),'°')+(t>tg?' above':' below')+' target');
    if(h!==null && (h<=30 || h>=60)) add(z.key,h>=70?2:1,label,show(h,'%')+(h<=30?' · Dry air':' · High humidity'));
    if(w?.temp!=null && !w.rain && t!==null && tg!==null && t>=tg+band && w.temp<t-band)
      add('weather',1,'Cooler outside',show(t-w.temp,'°')+' cooler than '+label);
  }
  if(w?.rain) add('weather',1,'Rain reported','See the next 12 hours');
  if(w?.temp!=null && w.temp<=(f.unit==='°C'?0:32)) add('weather',2,'Freezing outside',show(w.temp,f.unit)+' · See forecast');
  for(const sensor of f.motion||[]) if(sensor.active) add('activity',2,sensor.label,'Motion detected');
  return [...best.values()].sort((a,b)=>b.priority-a.priority).slice(0,3);
}
function localDetails(f,q) {
  const car=f?.car,s=f?.server;
  if(!f) return '';
  if(/^(why|why these highlights|explain (the |these |my )?highlights|what needs attention|whats wrong)$/.test(q)){
    const leads=insights(f);
    return leads.length?leads.map(i=>i.title+'. '+i.detail+'.').join(' '):'None of the available readings currently meets a highlight threshold.';
  }
  if(/\b(summary|briefing|anything need|attention|house status)\b/.test(q)){
    return insights(f).map(i=>i.title+'. '+i.detail+'.').join(' ')||'There are no current highlights from the available readings.';
  }
  if(/\b(?:occupied|occupancy|motion|movement|(?:anyone|anybody|somebody|someone|whos|who is) (?:is )?(?:still )?(?:at (?:the )?(?:house|home)|home(?! assistant)|in(?:side)?\b|outside))\b/.test(q)){
    const active=f.motion.filter(m=>m.active).map(m=>m.label);
    const available=f.motion.filter(m=>m.state!=='Unavailable').length;
    const report=active.length?'Motion detected at '+active.join(', ')+'. ':
      available?'No motion reported by available outdoor sensors. ':'No outdoor motion readings are available. ';
    const missing=available && available<f.motion.length?'Some sensors are unavailable. ':'';
    return report+missing+'I cannot confirm whether anyone is inside.';
  }
  if(s && (/\b(backup|backups|server|disk|storage|plex|cpu|memory)\b/.test(q) || (f.serverName&&q.includes(f.serverName)))){
    if(!s.online)return 'Server readings are unavailable or out of date.';
    return [s.plex===true?'Plex answered the last check.':s.plex===false?'The Plex check failed.':'Plex status is unknown.',
      s.freeGb===null?'':show(s.freeGb,' GB free.'),s.processor===null?'':show(s.processor,'% CPU.'),
      s.backupOk==null||s.backupHours==null?'Critical backup status is unknown.':
      'The last critical backup '+(s.backupOk?'succeeded':'reported an error')+' about '+Math.round(s.backupHours)+' hours ago.'].filter(Boolean).join(' ');
  }
  if(car && /\b(cable|plugged|charge limit|charger|why .*charg\w*|kilowatts)\b/.test(q)){
    const parts=[car.cable==null?'Cable status unknown.':'Last reported cable '+(car.cable?'connected':'disconnected')+'.'];
    if(car.charging)parts.push('Charging status was '+car.charging.replaceAll('_',' ')+'.');
    if(car.limit!=null)parts.push('Limit '+decimal(car.limit)+' percent.');
    if(car.kw!=null)parts.push(decimal(car.kw)+' kilowatts reported.');
    if(car.charging==='stopped'&&car.cable)parts.push('The car does not report the reason here. Check the charging schedule.');
    if(!recent(car.updated,7200))parts.push('The charging report may be out of date.');
    return parts.join(' ');
  }
  if(/\b(humidity|humid|dry)\b/.test(q)){
    if(/\b(outside|outdoor)\b/.test(q))return f.weather?.humidity==null?'Outdoor humidity is unavailable.':show(f.weather.humidity,'% outside.');
    const selected=f.zones.filter(z=>z.label.toLowerCase().split(/\s+/).some(w=>q.includes(w)) ||
      (z.key==='first'?/downstairs|main floor|first floor/:/upstairs|upper floor|second floor/).test(q));
    return (selected.length?selected:f.zones).map(z=>z.label+' '+(z.humidity==null?'unavailable':show(z.humidity,'%'))).join('. ');
  }
  return '';
}

const recentForecast=(v,now)=>Number.isFinite(Date.parse(v))&&Date.parse(v)>=now-3600000&&Date.parse(v)<now+12*3600000;
const evSvg = ({ plugged, charging, limit, soc }) => {
  const n = (v) => Math.max(0, Math.min(100, Number(v) || 0));
  const live = charging ? '#a8e4ff' : '#4d6884';
  const wheel = (x) => `<g transform="translate(${x} 130)">
    <circle r="25" fill="#070b11"/>
    <circle r="16" fill="#18222e" stroke="#4d6884" stroke-width="1.5"/>
    <circle r="9" fill="none" stroke="#8fb6d9" stroke-width="9" stroke-dasharray="5 6.31" opacity=".8"/>
    <circle r="3.5" fill="#0b1118"/></g>`;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 480 180" aria-hidden="true" focusable="false">
  <defs>
    <linearGradient id="hv-b" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#43566c"/><stop offset=".45" stop-color="#212d3b"/><stop offset="1" stop-color="#0c1219"/>
    </linearGradient>
    <linearGradient id="hv-g" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="#b9e4ff" stop-opacity=".6"/><stop offset="1" stop-color="#16324f" stop-opacity=".9"/>
    </linearGradient>
    <linearGradient id="hv-e"><stop offset="0" stop-color="#2f7bff"/><stop offset="1" stop-color="#a8e4ff"/></linearGradient>
  </defs>
  <ellipse cx="244" cy="157" rx="214" ry="7" fill="#000" opacity=".4"/>
  <path d="M16 157.5H464" stroke="#4d6884" opacity=".5"/>
  <path d="M50 128C45 116 48 103 62 98C86 90 124 84 154 79C174 62 192 48 214 44C252 36 314 36 352 46C384 54 408 70 422 84C433 88 438 98 438 112L436 126Q435 134 426 134L380 134A30.3 30.3 0 1 0 320 134L160 134A30.3 30.3 0 1 0 100 134L60 134Q52 134 50 128Z"
    fill="url(#hv-b)" stroke="#7fa6c9" stroke-opacity=".35"/>
  <path d="M166 78C182 62 198 52 218 49C256 42 310 42 340 50C360 54 376 62 386 73Z" fill="url(#hv-g)"/>
  <path d="M268 43L267 78M338 47L344 76" stroke="#2a3848" stroke-width="5"/>
  <path d="M172 72h14l3 7h-15z" fill="#141c26"/>
  <path d="M96 96C170 88 300 86 420 93" fill="none" stroke="#9fd0ff" stroke-width="1.2" opacity=".35"/>
  <path d="M170 80C166 100 168 118 172 133M268 78V133M340 76C338 96 318 100 316 133" fill="none" stroke="#05080c" stroke-width="1.2" opacity=".55"/>
  <path d="M60 103L90 96" stroke="#d6f1ff" stroke-width="3" stroke-linecap="round"/>
  <path d="M414 89L431 96" stroke="#3d8bff" stroke-width="3" stroke-linecap="round"/>
  <rect x="168" y="120" width="144" height="8" rx="4" fill="#070b11"/>
  ${soc == null ? '' : `<rect x="168" y="120" width="${1.44 * n(soc)}" height="8" rx="4" fill="url(#hv-e)"/>`}
  ${limit == null ? '' : `<path d="M${168 + 1.44 * n(limit)} 116v16" stroke="#d6f1ff" stroke-width="2" stroke-linecap="round"/>`}
  ${wheel(130)}${wheel(350)}
  <circle cx="398" cy="100" r="4.5" fill="${plugged ? live : '#0b1118'}" stroke="#4d6884"/>
  ${plugged ? `<rect x="454" y="78" width="16" height="77" rx="5" fill="#1a2430" stroke="#4d6884"/>
  <rect x="460" y="86" width="4" height="14" rx="2" fill="${live}"/>
  <path ${charging ? 'class="ev-flow" ' : ''}d="M460 106C458 154 412 152 399 103" fill="none" stroke="${live}" stroke-width="3" stroke-linecap="round"/>` : ''}
</svg>`;
};

function validate(cfg) {
  if (!cfg || typeof cfg !== 'object') throw Error('Choose a card configuration.');
  for (const [key,label,domain] of fields) {
    if (cfg[key] && !validId(cfg[key],domain)) throw Error('Check the entity for ' + label);
  }
  for (const [key,label,domain] of extraFields)
    if(cfg[key] && !validId(cfg[key],domain))throw Error('Check the entity for '+label);
  if(cfg.insights!==undefined && typeof cfg.insights!=='boolean')throw Error('Insights must be true or false.');
  if(cfg.motion!==undefined && (!Array.isArray(cfg.motion)||cfg.motion.length>12||
    cfg.motion.some(m=>!validId(m?.entity,'binary_sensor')||!caption(m.label))))throw Error('Check motion sensor labels and entities.');
  if (cfg.controls !== undefined && typeof cfg.controls!=='boolean') throw Error('Controls must be true or false.');
  if (cfg.floors !== undefined && (!Array.isArray(cfg.floors) || cfg.floors.length>6)) throw Error('Use up to six floor plans.');
  for (const floor of cfg.floors||[]) {
    if (!floor || !caption(floor.label) || !validPhoto(floor.photo) ||
        (floor.zoom!=null && !(Number.isFinite(floor.zoom) && floor.zoom>=1 && floor.zoom<=2)))
      throw Error('Each floor needs a label and My media picture. Optional zoom is 1 to 2.');
    if (floor.zone!=null && (!['first','second'].includes(floor.zone) || !cfg[floor.zone] ||
        ![floor.x,floor.y].every(n=>Number.isFinite(n) && n>=0 && n<=100) ||
        Math.abs(floor.x-50)*(floor.zoom||1)>50)) throw Error('Choose a mapped thermostat and visible percentage coordinates.');
  }
  if (cfg.agenda!==undefined && (typeof cfg.agenda!=='string' || !/^[a-zA-Z0-9_-]{1,80}\.svg$/.test(cfg.agenda)))
    throw Error('Use an agenda SVG filename in My media.');
  for(const f of cfg.floors||[]) {
    const cut=f.cutaway;
    if (cut!==undefined && (!cut || !validPhoto(cut.photo) || !validPhoto(cut.stack) ||
      (f.zone && ![cut.x,cut.y].every(n=>Number.isFinite(n)&&n>=0&&n<=100)))) throw Error('Check the cutaway image and position.');
  }
  const voice=cfg.assistant;
  if (voice!==undefined && (!voice || !validId(voice.agent,'conversation') || voice.agent==='conversation.home_assistant' ||
    typeof voice.pipeline!=='string' || !/^[A-Za-z0-9_-]{1,72}$/.test(voice.pipeline) ||
    !validId(voice.stt,'stt') || !validId(voice.tts,'tts'))) throw Error('Choose a dedicated conversation agent and speech pipeline.');
  if (cfg.charging && !validId(cfg.charging,'sensor')) throw Error('Choose a charging status sensor.');
  if (cfg.vehicle_photo && !validPhoto(cfg.vehicle_photo)) throw Error('Use a vehicle filename in My media.');
  if ((cfg.photo && !validPhoto(cfg.photo)) || (cfg.day_photo && !validPhoto(cfg.day_photo))) throw Error('Use a simple JPEG, PNG or WebP filename in My media.');
  if (cfg.points !== undefined && (!Array.isArray(cfg.points) || cfg.points.length > LIMIT)) throw Error('Use up to 12 light markers.');
  if (cfg.facing != null && (!Number.isFinite(cfg.facing) || cfg.facing < 0 || cfg.facing >= 360))
    throw Error('Use a front door bearing between 0 and 359 degrees.');
  if (cfg.surfaces !== undefined && (!Array.isArray(cfg.surfaces) || cfg.surfaces.length > 32))
    throw Error('Use up to 32 surfaces.');
  for (const s of cfg.surfaces || []) {
    if (!s || !['roof','ground','ledge','paving'].includes(s.kind) || !Array.isArray(s.points) || s.points.length!==4 ||
        !s.points.every(p=>Array.isArray(p) && p.length===2 && p.every(n=>Number.isFinite(n) && n>=0 && n<=100)))
      throw Error('Use four corners in image percentages for each surface.');
    if (s.depth !== undefined && !(Array.isArray(s.depth) && s.depth.length===2 && s.depth.every(n=>Number.isFinite(n) && n>=0 && n<=1500) && s.depth[0]<s.depth[1]))
      throw Error('The near edge must be closer than the back edge.');
  }
  for (const pin of cfg.points || []) {
    if (!pin || !validId(pin.entity,'light') || ![pin.x,pin.y].every(n => Number.isFinite(n) && n >= 0 && n <= 100)) {
      throw Error('A light needs an entity and two positions from 0 to 100.');
    }
  }
}
function el(tag, css, text) {
  const node = document.createElement(tag);
  if (css) node.className = css;
  if (text != null) node.textContent = text;
  return node;
}
const available = s => Boolean(s && s.state && !['unknown','unavailable'].includes(s.state));
const normal = v => (typeof v === 'number' || (typeof v === 'string' && v.trim() !== '')) && Number.isFinite(Number(v));
const decimal = v => String(Math.round(Number(v)*10)/10);
const caption = v => typeof v === 'string' ? v.trim().slice(0,70) : '';
const offline = hass => !hass || hass.connected === false || hass.connection?.connected === false;

function sceneWeather(state, facing=180) {
  const none = { available: false, temp: null, unit: "", label: "Unavailable", effect: "clear", drift: 0 };
  if (!state || typeof state !== "object") return none;
  const cond = typeof state.state === "string" ? state.state.toLowerCase() : "";
  if (!cond || cond === "unavailable" || cond === "unknown") return none;
  const a = state.attributes && typeof state.attributes === "object" ? state.attributes : {};
  const num = (v) => (typeof v === "number" || (typeof v === "string" && v.trim() !== "")) && Number.isFinite(+v) ? +v : null;

  const map = {
    "clear-night": ["Clear night", "clear"], sunny: ["Sunny", "clear"],
    partlycloudy: ["Partly cloudy", "clear"], cloudy: ["Cloudy", "clear"],
    fog: ["Fog", "mist"], windy: ["Windy", "clear"], "windy-variant": ["Windy, cloudy", "clear"],
    rainy: ["Rain", "rain"], pouring: ["Heavy rain", "rain"], lightning: ["Thunderstorm", "clear"],
    "lightning-rainy": ["Thunderstorm, rain", "rain"], hail: ["Hail", "clear"],
    snowy: ["Snow", "snow"], "snowy-rainy": ["Sleet", "snow"], exceptional: ["Exceptional", "clear"],
  };
  if (!Object.hasOwn(map, cond)) return none;
  const [label, effect] = map[cond];

  const u = a.temperature_unit;
  const unit = u === "°C" || u === "°F" ? u : "";
  const temp = unit ? num(a.temperature) : null;

  const toKmh = { "km/h": 1, mph: 1.609344, "m/s": 3.6, kn: 1.852, "ft/s": 1.09728 };
  const k = toKmh[a.wind_speed_unit];
  const spd = num(a.wind_speed);
  const brg = num(a.wind_bearing);
  let drift = 0, depthWind = 0;
  if (Number.isFinite(k) && spd !== null && spd > 0 && brg !== null) {
    // Bearing = direction wind comes FROM; it travels toward bearing+180. With a south-facing door the camera looks north.
    const x = -Math.sin(((brg-facing+180) * Math.PI) / 180);
    const wind=Math.min(spd*k/60,1);
    depthWind=-Math.cos((brg-facing)*Math.PI/180)*.42*wind;
    drift=x*wind*.45;
  }
  return { available: true, temp, unit, label, effect, drift, depthWind, mixed:cond==="snowy-rainy" };
}

// Orthographic camera. In image units, y = world-down + 0.28 * z.
// Each convex quadrilateral is ordered far left, far right, near right, near left.
// Its two depth values specify the back and front in a common camera space.
// Resolve both wind axes in projected space. Solve the first impact
// against the two triangles of every visible patch once, then reuse the flight.
const W = 1672, H = 941;
const rand = (n,k) => { const f = Math.sin(37.23*n+257.72*k)*14736.3; return f-Math.floor(f); };
const fraction = v => v-Math.floor(v);
function meshFor(surfaces) {
  return surfaces.map(({kind,points,depth}) => {
    const range = depth || ({roof:[250,470], ledge:[500,600], ground:[700,1500], paving:[700,1500]})[kind];
    const face = points.map(([x,y],i)=>[x*W/100,y*H/100,range[i<2?0:1]]);
    const [a,b,c,d] = face;
    return {kind,face,triangles:[[a,b,c],[a,c,d]]};
  });
}
function firstHit(mesh, intercept, slope, z, depth=0, start=-Infinity, skip=null) {
  let first;
  for (const patch of mesh) {
    const [a,b,c,d] = patch.face;
    if (patch===skip || (!depth && (z<a[2] || z>d[2]))) continue;
    for (const [p,q,r] of patch.triangles) {
      // Project along the flight vector to the (x - slope*y, z - depth*y) plane.
      const px = p[0]-slope*p[1], ax = q[0]-slope*q[1]-px, bx = r[0]-slope*r[1]-px;
      const pz = p[2]-depth*p[1], az=q[2]-depth*q[1]-pz, bz=r[2]-depth*r[1]-pz;
      const det = ax*bz-bx*az;
      if (Math.abs(det)<1e-7) continue;
      const u = ((intercept-px)*bz-(z-pz)*bx)/det, v = (ax*(z-pz)-az*(intercept-px))/det;
      if (u < -1e-6 || v < -1e-6 || u+v > 1.000001) continue;
      const y = p[1]+u*(q[1]-p[1])+v*(r[1]-p[1]);
      if (y>start && (!first || y<first.y)) first = {x:intercept+slope*y,y,z:z+depth*y,kind:patch.kind,patch};
    }
  }
  return first;
}
function samplePatch(patch, u, v) {
  const [a,b,c,d] = patch.face;
  return a.map((n,i)=>(n+(b[i]-n)*u)*(1-v)+(d[i]+(c[i]-d[i])*u)*v);
}
// Secondary runoff starts just beyond the eave. Check each lower surface,
// including the porch, before allowing a droplet into the foreground.
function runoff(mesh,slope,depth) {
  const drops=[];
  for (const patch of mesh) {
    if (patch.kind!=='roof' && patch.kind!=='ledge') continue;
    const [,,a,b]=patch.face;
    const count=Math.ceil(Math.hypot(a[0]-b[0],a[1]-b[1])/34);
    for (let j=0;j<count;j++) {
      const i=drops.length+40;
      const [x,y,z]=samplePatch(patch,(j+.2+.6*rand(i,30))/count,1);
      const dx=slope*.32, dz=.18+.38*rand(i,31)+depth*.32;
      const lower=firstHit(mesh,x-dx*y,dx,z-dz*y,dz,y+.05,patch);
      const distance=lower?lower.y-y:35+rand(i,32)*47;
      const duration=Math.sqrt(distance/980);
      drops.push({x,y,dx,lower,duration,period:duration+.22+rand(i,33)*.75,phase:rand(i,34)});
    }
  }
  return drops;
}
function drawRunoff(c,drops,t,heavy) {
  for (const p of drops) {
    const dt=fraction(t*(heavy?1.18:1)/p.period+p.phase)*p.period;
    if (dt<p.duration) {
      const dy=980*dt*dt, x=p.x+p.dx*dy, y=p.y+dy, len=2+dt*21;
      c.globalAlpha=(heavy?.64:.49)*(p.lower?1:1-dt/p.duration);
      c.lineWidth=1.65;c.beginPath();
      c.moveTo(x-len*p.dx,y-len);c.lineTo(x,y);c.stroke();
    } else if(p.lower && dt<p.duration+.19) {
      const d=dt-p.duration;
      c.globalAlpha=.74*(1-d/.19);
      for(const dir of [-1,1]) c.fillRect(p.lower.x+dir*66*d,p.lower.y-144*d+760*d*d,2,2);
    }
  }
}
function makeFlights(mesh, snow, slope, heavy, depth=0, mixed=false) {
  const paths = [];
  function add(i,x,y,z,kind) {
    const scale = .52+z/1450;
    const flake=snow && (!mixed || i%2===0);
    const speed = (flake?70:1110)*(.78+.44*rand(i,2))*scale;
    const fall = (y+30)/speed, rest = flake ? 2 : .215;
    paths.push({i,x,y,z,kind,scale,speed,flake,fall,period:fall+rest,phase:rand(i,5)});
  }
  let i=0;
  for (const patch of mesh) {
    const length = Math.max(...patch.face.map(p=>p[0]))-Math.min(...patch.face.map(p=>p[0]));
    const count = Math.round(length*(patch.kind==='ledge'?.048:patch.kind==='roof'?.16:.12)*(heavy?1.75:1));
    for (let j=0;j<count;j++,i++) {
      const [x,y,z]=samplePatch(patch,rand(i,7),rand(i,8));
      const hit = firstHit(mesh,x-slope*y,slope,z-depth*y,depth);
      if (hit) add(i,hit.x,hit.y,hit.z,hit.kind);
    }
  }
  // The near field is in front of the facade. The far field is clipped
  // against the roofline so distant precipitation disappears behind the house.
  const skyline = new Path2D();
  skyline.moveTo(0,0); skyline.lineTo(W,0);
  for (let x=W;x>=0;x-=2) {
    let top=H;
    for (const patch of mesh) for (let j=0;j<4;j++) {
      const a=patch.face[j], b=patch.face[(j+1)%4];
      if ((a[0]<=x && b[0]>x)||(a[0]>x && b[0]<=x))
        top=Math.min(top,a[1]+(x-a[0])*(b[1]-a[1])/(b[0]-a[0]));
    }
    skyline.lineTo(x,top);
  }
  skyline.closePath();
  const rear=[];
  for (let j=0;j<(heavy?550:310);j++,i++) {
    const far = j%3!==0;
    add(i,rand(i,10)*(W+520)-260,H+45,far?80:1600,'air');
    if (far) rear.push(paths.pop());
  }
  return {paths,rear,skyline,drops:snow && !mixed?[]:runoff(mesh,slope,depth)};
}

function surfaceTexture(mesh, snow, slope, depth) {
  const canvas=document.createElement('canvas');
  canvas.width=W; canvas.height=H;
  const c=canvas.getContext('2d');
  for (const patch of mesh) {
    const {face,kind}=patch, roof=kind==='roof'||kind==='ledge';
    const ys=face.map(p=>p[1]), top=Math.min(...ys), bottom=Math.max(...ys);
    const tint=c.createLinearGradient(0,top,0,bottom);
    if (snow) {
      tint.addColorStop(0,roof?'#e7f2ffed':'#cbdef8ac');
      tint.addColorStop(.8,roof?'#a3bad5d9':'#b5cde7ac');
      tint.addColorStop(1,roof?'#eef5ffff':'#7390ad8f');
    } else {
      tint.addColorStop(0,roof?'#81acce39':'#29394f47');
      tint.addColorStop(1,roof?'#53739e21':'#11233e52');
    }
    c.save(); c.beginPath();
    for (const [x,y] of face) c.lineTo(x,y);
    c.closePath(); c.clip(); c.fillStyle=tint; c.fillRect(0,top,W,bottom-top);
    // The cached fine grain keeps the material legible over the underlying image.
    for (let j=0;j<(roof?750:4200);j++) {
      const [x,y]=samplePatch(patch,rand(j,11),rand(j,12));
      c.fillStyle=j%3?'#e8f5ff':'#0e2336';
      c.globalAlpha=rand(j,13)*(snow?.24:.09);
      c.fillRect(x,y,1+rand(j,14)*(roof?4:9),.6+rand(j,15)*1.2);
    }
    if(snow) {
      // Sample exposure only when the wind changes. Sheltered cells behind
      // a higher roof receive less cover, and exposed lips catch small drifts.
      // Project the exposure samples into a small, interpolated mask.
      // A hard per-cell cut would put visible stair steps on the lawn.
      const mask=document.createElement('canvas');
      mask.width=40; mask.height=12;
      const shade=mask.getContext('2d');
      const xs=face.map(v=>v[0]), left=Math.min(...xs), width=Math.max(...xs)-left;
      for(let j=0;j<mask.height;j++) for(let i=0;i<mask.width;i++){
        const u=(i+.5)/mask.width,v=(j+.5)/mask.height;
        const [px,py,pz]=samplePatch(patch,u,v);
        const hit=firstHit(mesh,px-slope*py,slope,pz-depth*py,depth);
        const windward=Math.max(0,Math.min(1,.5+(u-.5)*slope+v*depth*.45));
        shade.globalAlpha=hit && hit.y<py-.4 ? .46 : .05+.12*windward+.08*rand(i,j);
        shade.fillRect(i,j,1,1);
      }
      c.globalCompositeOperation='destination-out';c.globalAlpha=1;
      c.imageSmoothingEnabled=true;
      c.drawImage(mask,left,top,width,bottom-top);
    }
    c.restore();
    if (roof && snow) {
      c.lineWidth=2.3; c.strokeStyle='#f0f7ffda'; c.lineCap='round';
      c.beginPath(); c.moveTo(...face[0].slice(0,2)); c.lineTo(...face[1].slice(0,2)); c.stroke();
      for (let j=0;j<120;j++){
        const [x,y]=samplePatch(patch,rand(j,16),0);
        c.fillStyle='#e1edffb3'; c.beginPath(); c.ellipse(x,y,2+rand(j,17)*4,rand(j,18)*2.5,0,0,Math.PI*2); c.fill();
      }
    }
  }
  return canvas;
}
function drawFlight(c,p,t,snow,slope) {
  const {i,x,y,scale,speed,fall,period,phase,kind}=p;
  const dt=fraction(t/period+phase)*period-fall;
  if (dt<0) {
    const py=y+dt*speed;
    if (py< -10||py>H+42) return;
    let px=x+slope*dt*speed;
    if (snow) {
      // Dampen the flutter at contact so the flake actually meets the patch.
      px+=Math.sin(t*1.7+i)*17*scale*Math.min(1,-dt);
      c.globalAlpha=Math.min(.94,.32+.35*scale);
      c.beginPath(); c.arc(px,py,(1+rand(i,20)*1.55)*scale,0,Math.PI*2);c.fill();
    } else {
      const len=speed*.021;
      c.globalAlpha=.1+.145*scale;
      c.lineWidth=.65+.62*scale;
      c.beginPath(); c.moveTo(px-len*slope,py-len); c.lineTo(px,py); c.stroke();
    }
  } else if (kind!=='air') {
    const roof=kind==='roof'||kind==='ledge';
    if (snow) {
      c.globalAlpha=.85*(1-dt/2);
      c.beginPath(); c.ellipse(x,y-1,2.8*scale,1.7*scale,0,0,Math.PI*2);c.fill();
    } else {
      c.globalAlpha=Math.max(0,1-dt/.215)*.73;
      if (kind==='paving') {
        c.lineWidth=1; c.beginPath(); c.ellipse(x,y,1+dt*76,.3+dt*15,0,0,Math.PI*2); c.stroke();
      }
      // Short ballistic splashes. No ripples on grass or shingles.
      for (let k=-1;k<=1;k++) {
        const delay=dt*(1+.32*rand(i,22+k));
        const jump=(roof?145:97)*delay-715*delay*delay;
        if (jump>0) c.fillRect(x+delay*(k*62+slope*90),y-jump,1.6,2);
      }
    }
  }
}
class SurfaceWeather {
  constructor(surfaces) { this.mesh=meshFor(surfaces); }
  draw(ctx,w,h,t,mode,motion,slope,heavy=false,depth=0,mixed=false) {
    ctx.clearRect(0,0,w,h);
    if (w<=0||h<=0||mode==='clear') { this.cache=null;this.layer=null;return; }
    const snow=mode==='snow';
    const factor=(snow?1.45:1)/Math.max(.65,1+.28*depth*(snow?1.45:1));
    slope*=factor;depth*=factor;
    if (!motion) t=4;
    ctx.save(); ctx.scale(w/W,h/H);
    if (mode==='mist') {
      this.cache=this.layer=null;
      for(let i=0;i<8;i++){
        ctx.save(); ctx.translate(fraction(rand(i,1)+t*.005)*2600-450,510+rand(i,2)*345);
        ctx.scale(720,105+rand(i,3)*130);
        const g=ctx.createRadialGradient(0,0,0,0,0,1);
        g.addColorStop(0,'#d1e2f544'); g.addColorStop(1,'#d1e2f500');
        ctx.fillStyle=g; ctx.fillRect(-1,-1,2,2);ctx.restore();
      }
      ctx.restore();return;
    }
    const key=[mode,slope,heavy,depth,mixed].join('/');
    if (this.cache?.key!==key) {
      this.cache={key,...makeFlights(this.mesh,snow,slope,heavy,depth,mixed),texture:surfaceTexture(this.mesh,snow,slope,depth)};
      if (this.layer?.mode!==mode) {
        const canvas=document.createElement('canvas');canvas.width=W;canvas.height=H;
        this.layer={mode,canvas,ctx:canvas.getContext('2d'),age:0};
      }
    }
    const {paths,rear,skyline,texture,drops}=this.cache;
    const layer=this.layer;
    const delta=motion && layer.last!=null?Math.max(0,Math.min(.15,t-layer.last)):0;
    layer.last=motion?t:null;
    layer.age+=delta;
    if (snow && delta && layer.age<240) {
      // Leave persistent grains only at actual contacts. Reuse a bounded
      // canvas, independent of frame rate and of the cached flight paths.
      const c=layer.ctx;
      c.fillStyle='#ecf6ff';c.globalAlpha=.46;
      for (const p of paths) {
        if(!p.flake || p.kind==='air') continue;
        const dt=fraction(t/p.period+p.phase)*p.period-p.fall;
        if(dt<0 || dt>=delta) continue;
        c.beginPath();c.ellipse(p.x,p.y,3.8*p.scale,1.7*p.scale,0,0,Math.PI*2);c.fill();
      }
    }
    ctx.strokeStyle='#d3e7fd'; ctx.fillStyle='#eff8ff';ctx.lineCap='round';
    ctx.save(); ctx.clip(skyline);
    for(const p of rear) drawFlight(ctx,p,t,p.flake,slope);
    ctx.restore();
    // Stylized accumulation only. These values never represent measured depth.
    ctx.globalAlpha=snow?(mixed?.25:motion?.36+.62*(1-Math.exp(-layer.age/20)):.74):1;
    ctx.drawImage(texture,0,0);
    ctx.globalAlpha=1;
    if (snow) ctx.drawImage(layer.canvas,0,0);
    if (drops.length) drawRunoff(ctx,drops,t,heavy);
    if (!snow || mixed) for (const patch of this.mesh) {
      if (patch.kind!=='roof') continue;
      for (let i=0;i<27;i++) {
        const v=fraction(t*(.54+.23*rand(i,1))+rand(i,2));
        const u=rand(i,3), a=samplePatch(patch,u,v), b=samplePatch(patch,u,Math.min(1,v+.14));
        ctx.globalAlpha=.19*Math.sin(Math.PI*v);ctx.lineWidth=1.15;
        ctx.beginPath();ctx.moveTo(a[0],a[1]);ctx.lineTo(b[0],b[1]);ctx.stroke();
      }
    }
    for(const p of paths) drawFlight(ctx,p,t,p.flake,slope);
    ctx.restore();
  }
}

// Loading is deliberately restricted to a single picture in the current HA's
// authenticated Media folder. Discard old results when users or hosts change.
class LocalPicture {
  constructor(img, status) {
    this.img = img;
    this.status = status;
    this.version = 0;
  }
  clear() {
    this.version++;
    this.abort?.abort();
    this.img.onload = this.img.onerror = null;
    this.img.removeAttribute('src');
    this.img.hidden = true;
    if (this.url) URL.revokeObjectURL(this.url);
    this.url = this.conn = this.user = this.file = null;
    this.status.textContent = '';
  }
  async sync(hass, file) {
    if (!file || offline(hass)) { if (this.file) this.clear(); return; }
    const owner = hass.user?.id;
    if (this.conn === hass.connection && this.user === owner && this.file === file) return;
    this.clear();
    if (!validPhoto(file)) return;
    this.file = file;
    this.conn = hass.connection;
    this.user = owner;
    const version = this.version;
    this.status.textContent = 'Loading photo…';
    this.abort = new AbortController();
    const failed = () => {
      if (version !== this.version) return;
      this.img.hidden = true;
      this.status.textContent = 'Photo unavailable · check My media';
    };
    try {
      const response = await hass.fetchWithAuth('/media/local/' + file, {
        method: 'GET', redirect: 'error', cache: 'no-store', signal: this.abort.signal
      });
      if (!response.ok || Number(response.headers.get('content-length')) > 12582912) return failed();
      const data = await response.blob();
      if (version !== this.version) return;
      if (!/^image\/(jpeg|png|webp)$/i.test(data.type) || data.size > 12582912) return failed();
      this.url = URL.createObjectURL(data);
      this.img.onerror = failed;
      this.img.onload = () => {
        if (version !== this.version) return;
        this.img.hidden = false;
        this.status.textContent = '';
      };
      this.img.src = this.url;
    } catch { failed(); }
  }
}

const styles = `
  :host{display:block;container-type:inline-size;color:#f4f7fa;--sky:#c4def7}
  *{box-sizing:border-box}
  [hidden]{display:none!important}
  ha-card{display:block;overflow:hidden;border-radius:22px;background:#0f1b28;color:inherit}
  .scene{position:relative;aspect-ratio:16/9;isolation:isolate;background:linear-gradient(#244666,#5a7187 50%,#192a38 88%);overflow:hidden}
  .scenery{position:absolute;inset:0;z-index:-3;background:linear-gradient(167deg,transparent 60%,#2d4355 60.2% 69%,transparent 69.3%),linear-gradient(197deg,transparent 57%,#354e61 57.2% 74%,#1a2d3b 74.2%)}
  img{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;object-position:center;z-index:-2}
  .scene.rain img{filter:saturate(.58) brightness(.78)}
  .scene.snow img{filter:saturate(.48) brightness(1.03)}
  .scene.mist img{filter:saturate(.66)}
  .scene:before{content:'';position:absolute;inset:0;z-index:-1;background:linear-gradient(90deg,#07132499,transparent 52%),linear-gradient(#0b19298c,transparent 42%,transparent 70%,#0f1b28)}
  canvas{width:100%;height:100%;pointer-events:none;position:absolute;left:0;top:0}
  header{display:flex;justify-content:space-between;align-items:center;gap:10px}
  .hero{position:relative}.summary{position:absolute;inset:0;z-index:2}
  .summary{padding:clamp(15px,3.2cqw,46px);text-shadow:0 2px 8px #0d192c;pointer-events:none}
  .title{font-size:clamp(18px,2.4cqw,34px);font-weight:550;letter-spacing:-.035em;line-height:1.2}
  .stamp{font-size:clamp(11px,1.25cqw,19px);color:#e2edf8}
  .temperature{font-size:clamp(44px,7.6cqw,108px);font-weight:250;letter-spacing:-.063em;margin-top:3cqw;line-height:1.08}
  .condition{font-size:clamp(14px,1.85cqw,30px);font-weight:520;line-height:1.45}
  .pin{position:absolute;transform:translate(-50%,-50%);width:clamp(28px,3.5cqw,54px);aspect-ratio:1;border-radius:100%;background:#142434cf;display:grid;place-items:center;color:white;border:1px solid #e7f2fd9c;box-shadow:0 0 0 3px #ecf7ff23;font-size:clamp(12px,1.55cqw,21px)}
  .pin.on{color:#ffe1ad;border-color:#ffe1ad;background:#382e26db;box-shadow:0 0 0 3px #fff1d72e,0 0 23px #ffca7b82}
  .pin.off{color:#d3e4f2}.pin.lost{border-style:dashed}
  .stats:empty{margin:0}
  .photo-status{position:absolute;bottom:8%;left:4%;font-size:13px;text-shadow:0 2px 7px black}
  .stats{display:grid;position:relative;margin:-2.5% 3% 0;grid-template-columns:repeat(auto-fit,minmax(min(168px,46%),1fr));gap:clamp(8px,1.3cqw,18px)}
  .metric{border:1px solid #ebf2ff30;border-radius:clamp(16px,2cqw,27px);padding:clamp(13px,1.85cqw,25px);background:linear-gradient(120deg,#53677d77,#2636489c);backdrop-filter:blur(20px)}
  .key,.note{font-size:clamp(12px,1.35cqw,20px);color:var(--sky);line-height:1.35}
  .value{font-size:clamp(20px,2.9cqw,43px);letter-spacing:-.04em;font-weight:540;margin:.5em 0 .15em;line-height:1.1}
  .metric,.title,.key,.value,.stamp,.note,.pinrow{min-width:0;overflow-wrap:anywhere}
  .stats.equipment{margin-top:-5%;grid-template-columns:1fr 1fr 1.22fr}
  .equipment .metric{background:linear-gradient(125deg,#465d71bd,#172838cf);box-shadow:inset 0 1px #ffffff0a,0 6px 25px #05101d35}
  .climate,.vehicle{display:flex;flex-direction:column;gap:clamp(8px,1cqw,18px)}
  .climate .key,.vehicle .key{font-size:clamp(14px,1.62cqw,25px);letter-spacing:-.025em;font-weight:540;color:#f6f7fc}
  .zone,.ev-body{display:flex;align-items:center;gap:clamp(10px,1.7cqw,29px);flex:1;justify-content:space-between}
  .zone{justify-content:flex-start}
  .ring{isolation:isolate;position:relative;display:grid;place-items:center;flex:none;width:clamp(74px,9cqw,148px);aspect-ratio:1;border-radius:50%;
    background:conic-gradient(from -15deg,#fff1cf,#aa8355,#ffedc9,#84643d,#efc790,#fcf2dd,#b78753,#fff1cf);
    box-shadow:0 6px 16px #06111f80,inset 0 1px 1px #ffffffab}
  .ring:before{content:'';position:absolute;inset:5.2%;border-radius:inherit;z-index:-1;background:linear-gradient(145deg,#82796d,#2c2927 28%,#101416 61%,#574833);
    box-shadow:inset 0 1px 3px #060a0d}
  .value,.target,.reported{font-variant-numeric:tabular-nums}
  .ring .value{color:#fff4de;font-size:clamp(16px,1.94cqw,31px);font-weight:440;margin:0;letter-spacing:-.05em}
  .settings{display:grid;min-width:0;gap:.28em}
  .target-label,.reported{font-size:clamp(11px,1.12cqw,17px);color:#c2d3e4;line-height:1.3}
  .target{font-size:clamp(17px,1.95cqw,29px);font-weight:510;line-height:1.15;letter-spacing:-.035em}
  .charge-readings{flex:1;min-width:0}
  .ev-body .value{margin:0 0 .16em}
  .ev-body .note{font-weight:500}
  .ev-body .charging{color:#a8f3d0}
  .ev-body img{position:static;z-index:auto;width:55%;height:auto;object-fit:contain;filter:drop-shadow(0 6px 4px #06111f88)}
  .vehicle .reported+.reported{margin-top:-.48em}
  .weather-line{display:flex;flex-wrap:wrap;align-items:center;justify-content:space-between;margin:1.5% 4% 0;padding:clamp(12px,1.2cqw,21px) 0;gap:10px 18px;border-bottom:1px solid #fff2}
  .weather-line:empty{display:none}
  .weather-line span{color:var(--sky);font-size:clamp(12px,1.26cqw,20px);line-height:1.4}
  .weather-line strong{font-weight:500;color:#fff;margin-left:.45em}
  @container (max-width:880px){
    .stats.equipment{grid-template-columns:repeat(2,minmax(0,1fr))}
    .equipment .vehicle{grid-column:1/-1;display:grid;grid-template-columns:1fr 1fr;align-items:center}
    .equipment .ev-body{display:contents}
    .equipment .ev-body img{grid-column:2;grid-row:1/6;width:100%;max-height:clamp(92px,17cqw,155px);justify-self:center;align-self:center}
    .equipment .vehicle :is(.key,.reported,.charge-readings){grid-column:1}
    .equipment .ring{width:min(16cqw,118px)}
    .equipment .ring .value{font-size:clamp(16px,3.6cqw,26px)}
    .equipment .zone{gap:4cqw}
    .equipment .target{font-size:clamp(17px,3.2cqw,27px)}
    .equipment .key{font-size:clamp(14px,2.65cqw,23px)}
    .equipment .value{font-size:clamp(22px,4.5cqw,36px)}
    .equipment .note,.weather-line span{font-size:clamp(12px,2.1cqw,18px)}
    .equipment .reported,.equipment .target-label{font-size:clamp(11px,1.8cqw,16px)}
    .weather-line{display:grid;grid-template-columns:1fr 1fr;gap:8px}
  }
  @container (max-width:560px){
    .stats.equipment{margin-top:0}
    .equipment .zone{flex-direction:column;gap:10px}
    .equipment .climate{text-align:center}
    .equipment .ring{width:clamp(78px,21cqw,100px)}
    .equipment .ring .value{font-size:clamp(16px,4.3cqw,21px)}
    .equipment .settings{gap:2px}
    .equipment .target-label{display:none}
    .equipment .target{font-size:14px}
    .equipment .target:before{content:'Set to ';color:var(--sky)}
    .equipment .vehicle{grid-template-columns:1fr .95fr;gap:7px}
    .equipment .vehicle .reported{grid-column:1/-1}
    .equipment .vehicle .ev-body img{grid-row:1/3}
    .weather-line strong{display:block;margin:0}
  }

  .pinlist,.bottom{display:flex;flex-wrap:wrap;gap:10px 18px;align-items:center;padding:14px 4% 0;font-size:clamp(13px,1.4cqw,20px)}
  .pinrow.on{color:#ffe3b9}.pinrow.off,.lost{color:#b6c6d8}.pinlist:empty{display:none}
  .bottom{justify-content:space-between;gap:8px;color:var(--sky);padding-bottom:15px;font-size:clamp(12px,1.2cqw,19px)}
  button{cursor:pointer;background:#324659;color:inherit;border:1px solid #fff3;border-radius:22px;padding:8px 16px;font:inherit}
  button:focus-visible{outline:3px solid #c2defb}
  .actions{display:flex;gap:10px;align-items:center;margin:12px 3% 0}
  .actions:empty{display:none}
  .actions button,.sheet button{min-height:44px;display:inline-flex;gap:9px;align-items:center;justify-content:center;font-size:clamp(14px,1.45cqw,19px);font-weight:520}
  .actions button{flex:1;background:#ffffff08;border-color:#cce3fc38}
  .actions .ask,.sheet .primary{background:#cae3fe;color:#11283c;border-color:transparent}
  .actions svg,.sheet svg{width:21px;height:21px;flex:none}
  .actions button:hover,.sheet button:hover{filter:brightness(1.2)}
  .sheet button:disabled,.sheet textarea:disabled{opacity:.58;cursor:default}
  .stats .mapped{cursor:pointer;text-align:left;position:relative;font:inherit;color:inherit}
  .mapped .key:after{content:'↗';color:#d4e6f7;float:right;font-size:.9em;margin-left:4px}
  .sheet{color:#f7fbff;max-width:min(94vw,920px);width:100%;max-height:94dvh;padding:clamp(14px,2.1vw,28px);border:1px solid #cfe6ff30;border-radius:25px;background:linear-gradient(140deg,#20354a,#101d2b 75%);box-shadow:0 18px 70px #0008;overscroll-behavior:contain}
  .sheet::backdrop{background:#020913b8;backdrop-filter:blur(8px)}
  .sheet header{margin-bottom:16px;gap:12px}
  .sheet h2{margin:0;font-weight:520;font-size:clamp(21px,2.5vw,28px);line-height:1.25;letter-spacing:-.03em}
  .sheet .close{border-radius:50%;width:44px;padding:0;background:#ffffff0a}
  .sheet .hint,.sheet .status{color:#c5d9ef;font-size:14px;line-height:1.45;margin:10px 0 0}
  .levels{display:flex;gap:4px;border-radius:28px;background:#08142188;padding:4px;margin-bottom:15px;flex-wrap:wrap}
  .levels button{flex:1;background:transparent;border:0;color:#c2d3e3;padding:8px 10px;overflow-wrap:anywhere}
  .levels [aria-pressed=true]{background:#415b78;color:#fff}
  .plan-body{display:grid;grid-template-columns:minmax(0,1.75fr) minmax(236px,1fr);align-items:center;gap:18px}
  .plan-image{overflow:hidden;isolation:isolate;position:relative;border-radius:18px;background:radial-gradient(ellipse at 48% 35%,#233f5d,#0b1929);border:1px solid #c9e2ff20}
  .drawing{position:relative;margin:auto}
  .drawing img{display:block;position:static;width:100%;height:auto;opacity:.87;z-index:auto}
  .drawing.blueprint img{filter:grayscale(1) invert(1);mix-blend-mode:screen}
  .drawing .marker{min-width:44px;height:44px;position:absolute;transform:translate(-50%,-50%);padding:2px;background:transparent;border:0;border-radius:50%}
  .marker .ring{width:42px;font-size:13px;color:#ffefd5;box-shadow:0 0 0 5px #fcd3884d,0 0 20px #ffc0656b,0 5px 14px #060d17}
  .plan-error{padding:18px;font-size:15px}
  .plan-error:empty{display:none}
  .detail .metric{gap:12px}
  .detail .key{font-size:19px}
  .detail .target{font-size:20px}
  .detail .ring{width:88px}
  .detail .value{font-size:22px}
  .detail .note{font-size:15px}
  .detail .zone{gap:15px}
  .detail .flash{outline:2px solid #f5d199}
  .sheet.chat{max-width:min(94vw,580px)}
  .route{display:flex;align-items:center;gap:8px;color:#bcdfff;font-size:14px}
  .route:before{content:'';width:7px;height:7px;border-radius:50%;background:#a4cfff}
  .chat .log{max-height:32dvh;overflow:auto;overscroll-behavior:contain}
  .log p{width:fit-content;max-width:92%;padding:12px 15px;background:#172a3d;border-radius:17px 17px 17px 3px;white-space:pre-wrap;overflow-wrap:anywhere;margin:13px 0 0;line-height:1.5;font-size:16px}
  .log .mine{margin-left:auto;background:#3a566f;border-radius:17px 17px 3px 17px}
  .chat textarea{display:block;resize:vertical;border-radius:17px;margin-top:15px;font:inherit;font-size:17px;width:100%;color:#f7faff;background:#0a1623;border:1px solid #b8d7f845;padding:15px;line-height:1.4}
  .chat textarea:focus{outline:2px solid #abccee}
  .chat textarea::placeholder{color:#afc2d7}
  .tools{display:flex;gap:8px;flex-wrap:wrap;align-items:center;margin-top:12px}
  .tools button{font-size:15px;background:#ffffff0c;padding:8px 14px}
  .tools .primary{margin-left:auto}
  .tools .recording{color:#ffd8d4;border-color:#ffaea5}
  @media(max-width:700px){
    .plan-body{grid-template-columns:minmax(0,1fr);gap:12px}
    .sheet{max-width:min(96vw,510px);padding:14px;max-height:96dvh}
    .detail .climate{flex-direction:row;align-items:center;justify-content:space-between;padding:12px}
    .detail .key{font-size:16px;max-width:37%}
    .detail .ring{width:64px}
    .detail .value,.detail .target{font-size:16px}
    .detail .zone{flex:auto;gap:9px;justify-content:flex-end}
    .tools button{padding:8px 11px;font-size:14px}
  }

  .devices{display:grid;gap:7px;margin-top:15px}
  .devices details{background:#ffffff06;border-radius:16px;padding:0 12px}
  .devices summary{color:#c1dbf7;padding:14px 0;cursor:pointer;font-weight:550}
  .devices button{display:flex;justify-content:space-between;gap:12px;text-align:left;min-height:46px;border:0;border-top:1px solid #ffffff18;border-radius:0;background:none;width:100%;padding:10px 5px;font-size:16px;overflow-wrap:anywhere}
  .devices button:hover{background:#ffffff0c}
  .devices button:after{content:'↗';color:#c1dbf7}
  .detail button,.device header+.hint+button{margin-top:14px}
  .drawing img[hidden]~.marker{display:none}
  .agenda:empty{display:none}
  section.agenda{margin:0 3% 3%;padding:clamp(12px,2cqw,26px);border:1px solid #cbddfc22;border-radius:22px;background:linear-gradient(145deg,#1f3448,#132334)}
  .agenda header{margin-bottom:16px}
  .agenda h2{font-size:clamp(19px,3cqw,34px);margin:3px 0 0;line-height:1.15;font-weight:510;letter-spacing:-.04em}
  .eyebrow{font-size:clamp(10px,1.22cqw,13px);color:#abd4ff;letter-spacing:.12em;text-transform:uppercase;font-weight:610}
  .synced{text-align:right;color:#cbe1f4;font-size:clamp(12px,1.5cqw,16px);line-height:1.45}
  .synced small{display:block;color:#afc5dd;font-size:.88em}
  .synced.stale small{color:#efcd9c}
  .fortnight{display:grid;grid-template-columns:repeat(7,minmax(0,1fr));gap:clamp(3px,.65cqw,10px)}
  .date-cell{display:flex;flex-flow:column;gap:6px;border-radius:12px;justify-content:flex-start;background:#acc7e20a;border:1px solid #bcd8ec16;text-align:left;min-width:0;padding:clamp(4px,.8cqw,12px);min-height:clamp(110px,14cqw,190px)}
  .date-cell.today{background:#509fe322;border-color:#97ceff8c}
  .date-cell:hover,.tier:hover{background-color:#acd5ff18}
  .date-heading{display:flex;gap:3px;justify-content:space-between;align-items:center;color:#bacce1;width:100%;font-size:clamp(12px,1.45cqw,17px)}
  .date-heading b{color:white;min-width:1.7em;height:1.7em;display:grid;place-items:center;border-radius:50%;font-size:1.12em;font-weight:550}
  .today b{color:#092840;background:#a4d7ff}
  .appointment{display:flex;flex-direction:column;gap:3px;min-width:0;width:100%;border-radius:4px 8px 8px 4px;background:#0716255c;border-left:3px solid var(--tint);padding:6px 5px;font-size:clamp(12px,1.23cqw,18px);line-height:1.25;overflow-wrap:anywhere}
  .appointment small,.extra,.awaiting{font-size:.9em;color:var(--tint,#c0cfe1)}
  .fortnight .appointment span{display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:3;overflow:hidden}
  .tone0{--tint:#8adac9}.tone1{--tint:#9bc8ff}.tone2{--tint:#d0afff}.tone3{--tint:#ffaeae}.tone4{--tint:#ffd292}.tone5{--tint:#c2da91}
  .dots,.compact-agenda{display:none}
  .day-detail{display:grid;gap:8px}.day-detail .appointment{font-size:18px;padding:15px}
  .sheet.agenda{max-width:min(94vw,560px)}
  @container(max-width:650px){
    .fortnight .appointment,.extra,.awaiting{display:none}
    .date-cell{align-items:center;min-height:73px;padding:7px 0;gap:4px}
    .date-heading{flex-direction:column;font-size:11px}
    .dots{display:flex;gap:2px;height:5px}.dots i{width:5px;height:5px;background:var(--tint);border-radius:50%}
    .compact-agenda{display:block}.line-day{background:none;display:grid;grid-template-columns:63px minmax(0,1fr);gap:4px;align-items:start;width:100%;padding:10px 0 0;text-align:left;border:0;border-radius:0}
    .line-day strong{font-size:13px;font-weight:500;color:#bfd2e7;margin-top:6px}
    .line-day .appointment{font-size:14px;padding:7px 10px;margin-bottom:4px}
    .synced{max-width:42%}
  }
  .stack,.floors{background:radial-gradient(ellipse at 64% 50%,#183450,#0b1827 88%)}
  .pile,.plan-image.iso{background-image:linear-gradient(30deg,#b0dcff0a 1px,transparent 1px),linear-gradient(-30deg,#b0dcff0a 1px,transparent 1px);background-size:44px 26px}
  .pile{position:relative;display:grid;gap:6px}
  .pile:before{position:absolute;left:18px;top:13%;bottom:13%;width:1px;background:#9bc8ef52;content:''}
  .pile .tier{position:relative;border-radius:17px;width:100%;min-height:130px;display:grid;grid-template-columns:32% 1fr;text-align:left;gap:6px;background-color:#6598c207;border:1px solid #adcfee1c;padding:clamp(4px,1vh,12px)}
  .legend{display:grid;gap:5px;padding-left:30px;position:relative;overflow-wrap:anywhere}
  .legend:before{content:'';width:9px;height:9px;border-radius:50%;background:#a3dafb;box-shadow:0 0 16px #70bcff;position:absolute;top:50%;left:5px}
  .legend strong{font-size:clamp(18px,3.5vw,32px);font-weight:520;letter-spacing:-.035em}
  .legend .floor-status{color:#cedff1;line-height:1.35;font-size:clamp(12px,1.6vw,17px)}
  .tier img{position:static;z-index:auto;display:block;width:100%;height:auto;max-height:22dvh;object-fit:contain;filter:drop-shadow(0 12px 10px #020a1688)}
  .asset-state{color:#adc8df}.asset-state:empty{display:none}
  .plan-image.iso{background-color:#0c1a29;padding:6px}
  .iso .drawing img{opacity:1;filter:drop-shadow(0 14px 16px #0007)}
  .iso .marker{box-shadow:0 0 0 9px #ffda7819,0 7px 24px #02090bc9}
  .floor-nav{display:flex;gap:8px;margin:14px 0 0;flex-wrap:wrap}
  .floor-nav button{background:#ffffff08}
  @media(prefers-reduced-motion:no-preference){
    .tier img{transition:transform .2s ease}
    .tier:is(:hover,:focus-visible) img{transform:translateY(-4px)}
    .iso .drawing{animation:arrive .28s ease-out both}
    @keyframes arrive{from{transform:translateY(12px);opacity:.4}}
  }
  .actions .ask{flex:1.2}
  .actions .type{flex:.7}
  .actions button{gap:6px}
  .quick .hint{font-size:13px}
  .quick textarea,.quick .tools button:not(.halt),.pulse{display:none}
  .quick .pulse{display:grid;place-items:center;margin:34px auto;width:88px;height:88px;position:relative;isolation:isolate;border-radius:50%;background:radial-gradient(circle at 38% 27%,#d5efff,#73aee9 43%,#375592 78%);box-shadow:0 0 42px #599ce743}
  .quick .pulse:before{content:'';position:absolute;inset:-9px;border:1px solid #aadeff87;border-radius:50%;transform:scale(calc(1 + var(--level,0)*.4));box-shadow:0 0 18px #79bdff67}
  .quick .tools{justify-content:center}.quick .halt{min-width:130px}
  .quick .status{text-align:center;font-size:17px}
  .ask-caption{text-align:center;color:#b2c9df;margin-top:6px;font-size:12px}
  .ask-caption:empty{display:none}
  @container(max-width:460px){
    .actions{gap:6px}
    .actions button{font-size:13px;padding:8px 5px}
    .actions svg{width:16px}
    .actions .type svg{display:none}
  }
  .sheet .hint{overflow-wrap:anywhere}
  .actions button{min-width:0;padding:9px 12px;overflow-wrap:anywhere}
  .stats .mapped:focus-visible{outline-offset:2px}
  .sheet .close:focus-visible{outline-offset:2px}
  @container(max-width:530px){
    .summary{padding:14px 18px;background:linear-gradient(120deg,#334e65,#18293d)}
    .summary header{margin-bottom:8px}
    .temperature,.condition{display:inline-block;vertical-align:middle;margin:0 12px 0 0}
    .hero .summary{position:relative;inset:auto}
    .stats{margin:0 4%;gap:9px}
  }
  .readback{margin:12px 3% 0;display:flex;align-items:center;justify-content:space-between;gap:12px;background:#15283c;color:#e3f0fa;border-radius:16px;padding:4px 14px;overflow-wrap:anywhere}
  .readback:empty,.why[hidden]{display:none}
  .readback button,.why{min-height:46px;color:#c1e0fb;background:transparent;border:0;font:inherit;cursor:pointer}
  .why{display:block;margin:0 auto;padding:8px 18px;font-size:clamp(13px,1.25cqw,18px)}
  .reason-list{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(210px,100%),1fr));gap:12px}
  .why-now{grid-column:1/-1;display:grid;gap:6px;padding:12px 0;color:#d1e9ff}
  .why-now div{display:flex;gap:4px 12px;flex-wrap:wrap;align-items:baseline;padding-left:12px;border-left:2px solid #a8d5fa}
  .reason-list section{display:grid;gap:8px;align-content:start;background:#132337;border:1px solid #a9cfef26;border-radius:14px;padding:14px;overflow-wrap:anywhere}
  .reason-list small{color:#accbe7}
  .brief,.system-links{display:grid;grid-auto-flow:column;grid-auto-columns:minmax(0,1fr);gap:8px;margin:12px 3% 0}
  .brief:empty,.system-links:empty,.shortcuts:empty{display:none}
  .insight{background:linear-gradient(119deg,#263e57,#162a40);color:#f2f8ff;border:1px solid #9fcaff30;min-width:0;min-height:56px;padding:10px 14px;border-radius:15px;text-align:left;overflow-wrap:anywhere}
  .insight strong,.insight span,.telemetry strong,.telemetry small{display:block}
  .insight strong{font-size:clamp(14px,1.4cqw,19px);font-weight:560}
  .insight span,.telemetry span,.telemetry small{font-size:clamp(12px,1.2cqw,16px);color:#bbd3ed;line-height:1.4}
  .insight.attention{background:linear-gradient(115deg,#47382f,#292836);border-color:#ffbc7166}
  .attention strong{color:#ffd79e}.attention span{color:#ffead1}
  .system-links .insight{background:#8399bc0d;border:none;border-radius:12px}
  .insight:hover{background-color:#46637d;border-color:#bef}
  .health h3{font-size:17px;margin:24px 0 10px;font-weight:540}
  .telemetry{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(145px,45%),1fr));gap:8px;margin:12px 0}
  .telemetry>div{background:#8ac9ff0d;border-radius:14px;padding:12px;min-width:0;overflow-wrap:anywhere}
  .telemetry strong{font-size:clamp(17px,2vw,24px);font-weight:510;line-height:1.3;margin-top:4px}
  .shortcuts{display:flex;flex-wrap:wrap;gap:8px;margin:15px 0}.shortcuts button{flex:1 1 128px;background:#b6dafa;color:#132637}
  .ev-stage,.climate-focus{border-radius:20px;overflow:hidden;position:relative;background:radial-gradient(ellipse at 55% 88%,#36516e,#14263a 68%,#101d2f)}
  .ev-stage svg{display:block;width:100%;height:auto;max-height:32vh}
  .ev-head{display:flex;justify-content:space-between;align-items:center;padding:16px 22px 0;font-size:19px;text-transform:capitalize;color:#c4e4ff}
  .ev-head strong{font-size:clamp(32px,4vw,48px);font-weight:360;letter-spacing:-.04em;color:white}
  .climate-focus{display:flex;align-items:center;justify-content:center;gap:8%;padding:20px;background:radial-gradient(ellipse at 35% 60%,#665445,#182739 70%)}
  .climate-focus .ring{width:clamp(108px,23vw,188px);flex:none}.climate-focus .value{font-size:clamp(23px,5vw,39px)}
  .climate-focus .target{font-size:clamp(19px,2.5vw,30px)}
  .humidity{display:block;color:#bcd9f6;font-size:clamp(12px,1.18cqw,16px);line-height:1.4}
  .timeline>div{display:grid;grid-template-columns:1fr .8fr 1.2fr 1.25fr;gap:8px;border-top:1px solid #b3daf32a;padding:12px 2px;font-size:clamp(13px,1.5vw,19px);align-items:center}
  .timeline span:last-child{color:#b2dbff;text-align:right}
  .call-tools{display:flex;align-items:center;justify-content:center;gap:8px;margin-top:10px;flex-wrap:wrap}
  .call-tools button[aria-pressed=true]{color:#fff;background:#863c45}.call-tools:empty{display:none}
  @media(prefers-reduced-motion:no-preference){.ev-flow{stroke-dasharray:6 8;animation:ev-flow 1.2s linear infinite}@keyframes ev-flow{to{stroke-dashoffset:-14}}}
  @container(max-width:530px){
    .brief,.system-links{grid-auto-flow:row;gap:5px;margin:10px 4% 0}
    .insight{display:flex;justify-content:space-between;align-items:center;gap:12px;min-height:48px}
    .insight span{text-align:right}.system-links .insight{padding:8px 12px}
  }

`;

function placePin(parent,x,y,index,style) {
  const pin=el('span','pin '+style,index);
  pin.style.left=x+'%'; pin.style.top=y+'%'; parent.append(pin);
}
function metric(key,s,cfg,states,unit,vehicleArt) {
  const a=s?.attributes||{}, ok=available(s);
  const climate=key==='first'||key==='second';
  const name=caption(cfg[key+'_label'])||caption(a.friendly_name)||fields.find(f=>f[0]===key)[1];
  const card=el('div','metric '+(climate?'climate':key));
  card.append(el('div','key',name));
  const value=el('div','value','—'), note=el('div','note','Unavailable');
  if (climate) {
    const degree=['°F','°C'].includes(unit)?unit:'°';
    const temp=v=>decimal(v)+degree;
    if (ok && normal(a.current_temperature)) value.textContent=temp(a.current_temperature);
    const dial=el('div','ring'), detail=el('div','settings');
    dial.append(value);
    const mode=({heat:'Heat mode',cool:'Cool mode',heat_cool:'Heat / cool',auto:'Auto mode',
      dry:'Dry mode',fan_only:'Fan mode',off:'Off'})[s?.state];
    const action=({heating:'Heating',cooling:'Cooling',idle:'Idle',off:'Off',
      preheating:'Preheating',drying:'Drying',fan:'Fan'})[a.hvac_action];
    const off=s?.state==='off';
    note.textContent=ok?(off?'Off':caption(action)||caption(mode)||'Mode unknown'):'Unavailable';
    let target='—';
    if (ok && !off) {
      if (normal(a.target_temp_low) && normal(a.target_temp_high)) {
        target=decimal(a.target_temp_low)+'–'+temp(a.target_temp_high);
      } else if (normal(a.temperature)) target=temp(a.temperature);
    }
    detail.append(el('span','target-label','Set to'),el('strong','target',target),note);
    value.setAttribute('aria-label',value.textContent==='—'?'Current temperature unavailable':'Current temperature '+value.textContent);
    const interior=el('div','zone');
    const humidity=states[cfg[key+'_humidity']];
    const rh=available(humidity)&&humidity.attributes?.unit_of_measurement==='%'?scalar(humidity.state,0,100):null;
    if(rh!=null) detail.append(el('span','humidity',show(rh,'% RH')));
    interior.append(dial,detail);card.append(interior);
    return card;
  }
  const suffix=caption(a.unit_of_measurement);
  if (ok && normal(s.state)) {
    const v=Number(s.state);
    if (key!=='vehicle'||(suffix==='%' && v>=0 && v<=100)) {
      value.textContent=decimal(v)+suffix;
      note.textContent=key==='vehicle'?'Battery':key==='system'?'Server':'GPU';
    }
  }
  if (key==='vehicle') {
    const charge=states[cfg.charging];
    if (cfg.charging) {
      const choices=new Map([
        ['charging','Charging'],['starting','Starting'],['complete','Complete'],
        ['stopped','Stopped'],['disconnected','Unplugged'],['no_power','No power']
      ]);
      note.textContent=choices.get(charge?.state)||'Status unknown';
      if (charge?.state==='charging') note.classList.add('charging');
    }
    const body=el('div','ev-body'), numbers=el('div','charge-readings');
    numbers.append(value,note);body.append(numbers);
    if (cfg.vehicle_photo) body.append(vehicleArt);
    card.append(body);
    const stamp=item=>{
      const ms=Date.parse(item?.last_updated);
      return available(item) && Number.isFinite(ms)?new Date(ms).toLocaleString([],{
        month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}):'';
    };
    const batteryTime=value.textContent==='—'?'':stamp(s);
    const chargeTime=cfg.charging?stamp(charge):'';
    if (batteryTime && batteryTime===chargeTime) {
      card.append(el('div','reported','HA updated · '+batteryTime));
    } else {
      if (batteryTime) card.append(el('div','reported','Battery updated · '+batteryTime));
      if (chargeTime) card.append(el('div','reported','Status updated · '+chargeTime));
    }
    return card;
  }
  card.append(value,note);
  return card;
}

// Dispatch only one speech stage. Never pass a transcript through HA's intent
// matcher. Never resubscribe a recording after a connection loss.
function speechStage(conn,id,stage,input,signal,pcm) {
  return new Promise((resolve,reject)=>{
    let done=false, unsubscribe, sent=false;
    const abort=()=>finish(null);
    const timer=setTimeout(abort,30000);
    function finish(value) {
      if (done) return;
      done=true;clearTimeout(timer);signal.removeEventListener('abort',abort);
      if (unsubscribe) unsubscribe().catch(()=>{});
      if (value) resolve(value);else reject(Error('Speech stage unavailable'));
    }
    if (signal.aborted || !conn.connected) return abort();
    signal.addEventListener('abort',abort,{once:true});
    const receive=event=>{
      if (done) return;
      try {
        if (event.type==='run-start' && pcm && !sent) {
          const tag=event.data.runner_data.stt_binary_handler_id;
          if (!Number.isInteger(tag) || tag<0 || tag>255) return abort();
          sent=true;
          for(let offset=0;offset<pcm.length;offset+=3200) {
            const chunk=pcm.subarray(offset,offset+3200);
            const frame=new Uint8Array(chunk.length+1);
            frame[0]=tag;frame.set(chunk,1);conn.socket.send(frame);
          }
          conn.socket.send(Uint8Array.of(tag));
        }
        if (event.type===stage+'-end') finish(event.data[stage+'_output']);
        if (event.type==='error' || event.type==='run-end') abort();
      } catch {abort();}
    };
    conn.subscribeMessage(receive,{type:'assist_pipeline/run',pipeline:id,start_stage:stage,end_stage:stage,input},
      {resubscribe:false,preCheck:()=>!signal.aborted && !done}).then(unsub=>{
        if(done) unsub().catch(()=>{});else unsubscribe=unsub;
      },abort);
  });
}

async function monoPCM(blob) {
  if (!blob.size || blob.size>4*1024*1024) throw Error('Recording size');
  const decode=new OfflineAudioContext(1,1,16000);
  const source=await decode.decodeAudioData(await blob.arrayBuffer());
  if (source.duration>21 || source.duration<.15 || source.sampleRate!==16000) throw Error('Recording length');
  const samples=source.getChannelData(0);
  const data=new DataView(new ArrayBuffer(samples.length*2+24000));
  for (let i=0;i<samples.length;i++) data.setInt16(2*i,Math.round(32767*Math.max(-1,Math.min(1,samples[i]))),true);
  return new Uint8Array(data.buffer);
}

// Keep common dashboard questions here. No entity values, photos or floor
// plans are ever appended to a model prompt.
function localReading(panel,text) {
  const question=text.trim().toLowerCase().replace(/[?!.,’']/g,'').replace(/\s+/g,' ');
  if (question.length>120 || /\b(set|change|start|stop|lock|unlock|open|close|turn|raise|lower|switch|adjust|schedule|tomorrow|forecast|yesterday)\b/.test(question)) return '';
  const {card,cfg}=panel;
  const read=(node,selector)=>node.querySelector(selector)?.textContent||'';
  const extra=localDetails(card.facts,question);
  if(extra)return extra;
  if (/\b(weather|outside|outdoor)\b/.test(question) && /\b(weather|temp|temperature|degrees|cold|hot|warm|raining|snowing)\b/.test(question)) {
    const w=card.weather;
    if (!w?.available) return 'The latest outdoor report is unavailable.';
    return [w.label,w.temp===null?'':decimal(w.temp)+w.unit].filter(Boolean).join(' · ');
  }
  if (cfg.vehicle && (/\b(car|vehicle)\b/.test(question) || caption(cfg.vehicle_label).toLowerCase().split(" ").some(w=>w.length>3 && question.includes(w)) || /^(battery|charging|charge)( level| status)?$/.test(question)) &&
      /\b(percent|charge|charged|charging|battery|plugged)\b/.test(question)) {
    const car=card.stats.querySelector('.vehicle');
    if (!car || read(car,'.value')==='—') return 'The last vehicle reading is unavailable.';
    return 'Last reported battery · '+read(car,'.value')+' · '+read(car,'.note')+'.';
  }
  if (!/\b(thermostats?|temp|temperature|temperatures|degrees|heating|cooling|warm|cold|hot)\b/.test(question)) return '';
  const all=[...card.stats.querySelectorAll('.climate')];
  const named=all.filter(n=>read(n,'.key').toLowerCase().split(' ').some(w=>w.length>3 && question.includes(w)));
  if (!named.length && !/\b(thermostats?|inside|indoor|indoors|house|rooms?|home|zones?)\b/.test(question) &&
      !/^(temperature|temperatures|temp|how (warm|cold|hot) is it|whats the temperature)$/.test(question)) return '';
  const zones=named.length?named:all;
  return zones.map(node=>{
    const now=read(node,'.value'),target=read(node,'.target');
    if (now==='—') return read(node,'.key')+' · unavailable.';
    return read(node,'.key')+' · '+now+(target==='—'?'':', set to '+target)+'. '+read(node,'.note')+'.';
  }).join('\n');
}

// Read a static calendar poster from authenticated My media. Treat it as XML
// data only. Never insert SVG content, links or markup in the dashboard.
function readAgenda(text) {
  if (text.length>512000 || /<!DOCTYPE|<!ENTITY/i.test(text)) throw Error('Invalid agenda');
  const root=new DOMParser().parseFromString(text,'image/svg+xml').documentElement;
  if (root.localName!=='svg' || root.getAttribute('data-schema')!=='1') throw Error('Invalid agenda');
  const attr=k=>root.getAttribute('data-'+k);
  const generated=Number(attr('generated'))*1000,zone=attr('zone'),sources=Number(attr('sources'));
  if (!(generated>0 && generated<=Date.now()+300000 && zone && sources>=1 && sources<=64)) throw Error('Agenda metadata');
  const date=new Intl.DateTimeFormat('en-US',{timeZone:zone,year:'numeric',month:'2-digit',day:'2-digit'});
  const clock=new Intl.DateTimeFormat('en-US',{timeZone:zone,hour:'numeric',minute:'2-digit'});
  function day(d) {
    const parts=Object.fromEntries(date.formatToParts(d).map(x=>[x.type,x.value]));
    return [parts.year,parts.month,parts.day].join('-');
  }
  const events=[];
  for (const node of root.querySelectorAll('text[data-start]')) {
    const a=node.getAttribute('data-start'),b=node.getAttribute('data-end');
    const all=a.length===10,start=Date.parse(a),end=Date.parse(b);
    if (!Number.isFinite(start) || !(end>=start) || all!==(b.length===10)) throw Error('Invalid event');
    const first=all?a:day(start),last=all?new Date(end-86400000).toISOString().slice(0,10):day(Math.max(start,end-1));
    events.push({title:node.textContent.trim().slice(0,150)||'Busy',first,last,start,end,all,
      slot:Math.abs(Number(node.getAttribute('data-slot'))||0)%6});
  }
  events.sort((a,b)=>Number(b.all)-Number(a.all)||a.start-b.start);
  return {day,clock,generated,sources,events,first:attr('first'),until:attr('until')};
}

class Agenda {
  constructor(panel) {
    this.panel=panel;this.node=el('section','agenda');this.node.setAttribute('aria-label','Next 14 days');
    this.visible=()=>{if (!document.hidden && this.hass) this.refresh();};
  }
  clear() {
    this.controller?.abort();clearTimeout(this.timer);
    document.removeEventListener('visibilitychange',this.visible);
    this.hass=this.data=this.file=this.controller=null;
    this.node.replaceChildren();
    if(this.panel.mode==='agenda') this.panel.close();
  }
  sync(hass,file) {
    if (!file || offline(hass) || !hass.user?.id) return this.clear();
    if (this.hass?.connection===hass.connection && this.hass?.user?.id===hass.user.id && this.file===file) return;
    this.clear();this.hass=hass;this.file=file;
    document.addEventListener('visibilitychange',this.visible);
    this.node.append(el('div','hint','Loading calendar…'));
    this.refresh();
  }
  async refresh() {
    if (!this.hass || this.controller) return;
    clearTimeout(this.timer);
    const ctl=this.controller=new AbortController();
    const timeout=setTimeout(()=>ctl.abort(),15000);
    try {
      const r=await this.hass.fetchWithAuth('/media/local/'+this.file,{method:'GET',signal:ctl.signal,cache:'no-store',redirect:'error'});
      if (!r.ok || Number(r.headers.get('content-length'))>512000) throw Error('Calendar unavailable');
      const data=readAgenda(await r.text());
      if (this.controller!==ctl) return;
      this.data=data;this.render();
    } catch {
      if (this.controller!==ctl) return;
      this.data=null;
      if(this.panel.mode==='agenda') this.panel.close();
      this.node.replaceChildren(el('span','hint','Calendar unavailable · '),action('Retry',()=>this.refresh()));
    } finally {
      clearTimeout(timeout);
      if (this.controller===ctl) {
        this.controller=null;
        this.timer=setTimeout(this.visible,180000);
      }
    }
  }
  item(e,key,full=false) {
    const node=el('span','appointment tone'+e.slot);
    const time=d=>this.data.clock.format(d).replace(':00 ',' ').replace(/ (AM|PM)/,(_,s)=>s.toLowerCase());
    const start=e.first===key?time(e.start):'Continues';
    const when=e.all?'All day':full?start+(e.last===key?' – '+time(e.end):' · overnight'):start;
    node.append(el('small',null,when),el('span',null,e.title));
    return node;
  }
  render() {
    const d=this.data,today=d.day(Date.now());
    const dt=i=>new Date(Date.parse(today)+i*86400000);
    const fmt=(v,opts)=>v.toLocaleDateString('en-US',{timeZone:'UTC',...opts});
    const title=el('div'),head=el('header');
    const short={month:'short',day:'numeric'};
    title.append(el('span','eyebrow','Next 14 days'),el('h2',null,fmt(dt(0),short)+' – '+fmt(dt(13),short)));
    const time=d.clock.format(d.generated);
    const old=Date.now()-d.generated>3600000;
    const stamp=el('div','synced'+(old?' stale':''),d.sources+' calendars');
    stamp.append(el('small',null,(old?'Last update ':'Updated ')+(old?d.day(d.generated)+' ':'')+time));
    head.append(title,stamp);
    const grid=el('div','fortnight'),list=el('div','compact-agenda');
    const days=new Map();
    for(let i=0;i<14;i++){
      const date=dt(i),key=date.toISOString().slice(0,10);
      const within=key>=d.first && key<d.until;
      const events=d.events.filter(e=>key>=e.first && key<=e.last);
      const label=fmt(date,{weekday:'long',day:'numeric',month:'short'});
      const show=()=>{
        this.panel.begin('agenda',label);this.openKey=key;
        this.panel.box.append(el('div','day-detail'));
        this.updateDay(events,key,within);
        this.panel.box.showModal();
      };
      days.set(key,{events,within});
      const cell=action('',show);cell.className='date-cell'+(!i?' today':'');
      cell.setAttribute('aria-label',label+' · '+(within?events.length+' events':'Awaiting sync'));
      if (!i) cell.setAttribute('aria-current','date');
      const top=el('span','date-heading');
      top.append(el('span',null,fmt(date,{weekday:'short'})),el('b',null,date.getUTCDate()));
      cell.append(top);
      const dots=el('span','dots');
      if (!within) cell.append(el('small','awaiting','Awaiting sync'));
      for (const e of events.slice(0,2)) cell.append(this.item(e,key));
      for (const e of events.slice(0,4)) dots.append(el('i','tone'+e.slot));
      cell.append(dots);
      if(events.length>2) cell.append(el('small','extra','+'+(events.length-2)+' more'));
      grid.append(cell);
      if(events.length){
        const row=action('',show);row.className='line-day';
        row.append(el('strong',null,fmt(date,{month:'short',day:'numeric'})));
        const lines=el('span');
        for(const e of events) lines.append(this.item(e,key,true));
        row.append(lines);list.append(row);
      }
    }
    if (this.panel.mode==='agenda'){
      const shown=days.get(this.openKey);
      if(shown) this.updateDay(shown.events,this.openKey,shown.within);else this.panel.close();
    }
    this.node.replaceChildren(head,grid,list);
    if (today>=d.until) this.node.append(el('p','hint','Calendar needs a new sync.'));
  }
  updateDay(events,key,within) {
    const detail=this.panel.box.querySelector('.day-detail');
    if(!detail) return;
    detail.replaceChildren(...events.map(e=>this.item(e,key,true)));
    if(!events.length)detail.append(el('p','hint',within?'No events scheduled.':'Waiting for the next sync.'));
  }
}

// Require several voiced frames before silence can end a turn. The adaptive
// noise floor is deliberately bounded so the start of speech isn't calibrated out.
class PauseDetector {
  constructor(start) {this.start=start;this.noise=.003;this.voiced=0;this.last=null;this.previous=start;}
  measure(rms,now) {
    const dt=Math.max(0,Math.min(100,now-this.previous));this.previous=now;
    const high=rms>Math.max(.011,Math.min(.055,this.noise*2.9));
    if(high) {this.voiced+=dt;this.last=now;}
    else {
      this.noise=this.noise*.92+rms*.08;
      if(this.voiced<160 && this.last!==null && now-this.last>280) {this.last=null;this.voiced=0;}
    }
    if(this.voiced>=160 && now-this.last>=1150) return 'finish';
    if(this.voiced<160 && now-this.start>=8000) return 'silent';
    return 'listen';
  }
}

class Conversation {
  constructor(panel) {
    this.panel=panel;
    this.cfg=panel.cfg.assistant;
    this.signal=new AbortController();
    const box=panel.box;
    const name=caption(this.cfg.name)||'assistant';
    this.cloud='Cloud conversation · '+name;
    this.route=el('div','route',this.cloud);
    this.log=el('div','log');this.log.setAttribute('role','log');
    this.field=el('textarea');this.field.rows=2;this.field.maxLength=800;
    this.field.placeholder='Type or dictate a question…';this.field.setAttribute('aria-label','Question');
    this.field.autocomplete='off';
    this.field.oninput=()=>{
      const local=localReading(this.panel,this.field.value);
      this.route.textContent=local?'On this screen · Home Assistant':this.cloud;
      this.sendButton.textContent=local?'Check':'Send';
    };
    this.field.onkeydown=e=>{
      if(e.key==='Enter' && !e.isComposing && !e.shiftKey){e.preventDefault();this.send();}
    };
    this.sendButton=action('Send',()=>this.send(true));this.sendButton.className='primary';
    this.play=action('Listen',()=>this.listen());this.play.hidden=true;
    this.mic=tool('Speak','mic',()=>this.capture());
    this.file=el('input');this.file.hidden=true;this.file.type='file';this.file.accept='audio/*';
    this.file.setAttribute('capture','user');
    this.file.onchange=()=>{
      const clip=this.file.files[0];this.file.value='';
      if(clip && !this.busy && !this.closed) this.transcribe(clip);
    };
    this.direct=!!(window.isSecureContext && navigator.mediaDevices?.getUserMedia && window.MediaRecorder);
    if (!this.direct) this.mic.lastChild.textContent='Voice clip';
    this.pulse=el('div','pulse');
    this.stop=action('Stop',()=>this.interrupt());this.stop.className='halt';this.stop.hidden=true;
    this.state=el('p','status');this.state.setAttribute('role','status');
    this.state.textContent=this.direct?'Speak for up to 20 seconds. Check the draft before sending.':
      'Use keyboard dictation or choose a voice clip up to 20 seconds. Direct recording needs a secure connection.';
    const tools=el('div','tools');tools.append(this.mic,this.file,this.stop,this.play,this.sendButton);
    box.append(this.route,el('p','hint','Check reads dashboard values here. Send shares your text with the cloud model. Voice clips use Home Assistant. Replies play here only. Use device panels for controls. Closing clears this screen.'),
      this.log,this.pulse,this.field,tools,this.state);
    this.originalHint=this.panel.box.querySelector('.hint').textContent;
    this.callButton=action('Start conversation',()=>this.startCall());
    this.callNote=el('span','hint');this.setCall(false);
    if(this.direct){
      const group=el('div','call-tools');group.append(this.callButton,this.callNote);box.append(group);
    }
  }
  get hass(){return this.panel.hass;}
  setCall(on) {
    clearTimeout(this.nextTurn);clearTimeout(this.callTimeout);
    this.calling=on;
    this.callButton.textContent=on?'End conversation':'Start conversation';
    this.callButton.setAttribute('aria-pressed',String(on));
    this.callNote.textContent=on?'Mic reopens after each reply. Silence ends the conversation.':'Hands-free follow-ups · 2 min max';
    if(on){
      this.turns=0;
      this.callTimeout=setTimeout(()=>this.endCall('Conversation timed out.'),120000);
    }
  }
  startCall(){
    if(this.calling){this.endCall('Conversation ended.');return;}
    if(this.busy&&!this.auto||!this.direct||!this.panel.ready()||this.closed||document.hidden)return;
    if(this.field.value.trim()){this.state.textContent='Send or clear your draft first.';return;}
    this.setCall(true);
    if(!this.busy)this.startVoice();
  }
  endCall(message) {
    this.setCall(false);this.signal.abort();this.signal=new AbortController();
    this.stopCapture();this.release();this.endContext();clearTimeout(this.deadline);
    this.session=undefined;this.setBusy('',message);
  }
  afterReply(signal){
    if(!this.active(signal))return;
    this.player=null;this.release();
    if(!this.calling||document.hidden||++this.turns>=8||this.context?.state!=='running') {
      this.setBusy('','Playback finished.');return;
    }
    this.setBusy('next','Listening again in a moment…');
    this.nextTurn=setTimeout(()=>{
      if(!this.active(signal)||document.hidden||!this.calling)return;
      this.busy='';this.gate=null;this.capture();
    },480);
  }

  active(signal) {return !this.closed && !signal.aborted && this.panel.ready();}
  setBusy(kind,message) {
    if(!kind&&this.calling)this.setCall(false);
    this.callButton.disabled=!!kind&&!this.auto&&!this.calling;
    this.busy=kind;this.state.textContent=message;
    this.field.disabled=this.sendButton.disabled=this.play.disabled=!!kind;
    this.mic.hidden=!!kind;this.stop.hidden=!kind;
    this.stop.textContent=kind==='recording' && !this.auto?'Finish':'Stop';
    if(!kind && this.auto) {
      this.auto=false;this.endContext();this.panel.box.classList.remove('quick');
      this.panel.box.querySelector('.hint').textContent=this.originalHint;
    }
    this.stop.classList.toggle('recording',kind==='recording');
  }
  startVoice() {
    if (this.closed || this.busy) return;
    this.route.textContent='Listening on this device';
    this.endContext();this.gate=null;
    this.auto=true;
    this.panel.box.classList.add('quick');
    this.panel.box.querySelector('.hint').textContent='Pause or tap Stop for a local answer. Cloud questions wait for Send.';
    if (!this.direct) {
      this.state.textContent='Direct microphone access needs a secure connection. Choose a short voice clip here, or use Text for dictation.';
      this.auto=false;
      this.panel.box.classList.remove('quick');
      this.file.click();return;
    }
    // Resume during the user gesture, before awaiting permission or speech.
    try {
      const AudioEngine=window.AudioContext||window.webkitAudioContext;
      this.context=new AudioEngine();
      this.context.resume().catch(()=>{});
    } catch {this.context=null;}
    this.capture();
  }
  monitor(stream) {
    const ctx=this.context;
    if(!ctx) return;
    const analyser=ctx.createAnalyser();
    analyser.fftSize=2048;
    this.source=ctx.createMediaStreamSource(stream);
    this.source.connect(analyser);
    const pcm=new Float32Array(analyser.fftSize), gate=new PauseDetector(performance.now());
    this.gate=gate;
    this.meter=setInterval(()=>{
      if(!this.recorder) return;
      if(ctx.state!=='running'){if(this.calling)this.endCall('Audio paused. Conversation ended.');return;}
      analyser.getFloatTimeDomainData(pcm);
      let energy=0;
      for(const v of pcm) energy+=v*v;
      const rms=Math.sqrt(energy/pcm.length);
      this.pulse.style.setProperty('--level',String(Math.min(1,rms*11)));
      const action=gate.measure(rms,performance.now());
      if(action==='silent') this.cancelSilent();
      if(action==='finish') this.stopCapture();
    },50);
  }
  cancelSilent() {
    this.signal.abort();this.signal=new AbortController();this.stopCapture();this.release();
    this.endContext();this.setBusy('','No speech detected. Tap Speak to try again.');
    this.panel.box.classList.remove('quick');this.auto=false;
  }
  endContext() {
    if(this.player){this.player.onended=null;this.player.stop();this.player=null;}
    if(this.context) this.context.close().catch(()=>{});
    this.context=null;
  }
  async replyAudio(sound,signal) {
    const ctx=this.context;
    if (!ctx || ctx.state!=='running') return false;
    const buffer=await ctx.decodeAudioData(await sound.arrayBuffer());
    if(!this.active(signal) || this.context!==ctx) return true;
    const player=this.player=ctx.createBufferSource();
    player.buffer=buffer;player.connect(ctx.destination);
    player.onended=()=>{
      if(!this.active(signal)) return;
      this.afterReply(signal);
    };
    player.start();this.state.textContent='Speaking on this device.';return true;
  }
  stopCapture() {
    clearInterval(this.meter);this.source?.disconnect();this.source=null;
    this.pulse.style.removeProperty('--level');
    clearTimeout(this.limit);
    if (this.recorder?.state==='recording') this.recorder.stop();
    this.stream?.getTracks().forEach(track=>track.stop());
    this.stream=this.recorder=null;
  }
  release() {
    if (this.audio) {
      this.audio.onended=this.audio.onerror=null;
      this.audio.pause();this.audio.removeAttribute('src');this.audio.load();this.audio=null;
    }
    if (this.url) URL.revokeObjectURL(this.url);
    this.url=null;
  }
  interrupt() {
    if (this.busy==='recording') {
      if(this.auto && this.gate && this.gate.voiced<100) this.cancelSilent();
      else this.stopCapture();
      return;
    }
    const sent=this.busy==='sending';
    this.signal.abort();this.signal=new AbortController();
    this.stopCapture();this.release();clearTimeout(this.deadline);
    if(sent) this.session=undefined;
    this.setBusy('',sent?'Stopped waiting. The question was already sent.':'Stopped.');
  }
  dispose() {
    this.panel.box.classList.remove('quick');this.setCall(false);this.closed=true;this.signal.abort();this.endContext();this.stopCapture();this.release();clearTimeout(this.deadline);
    this.session=this.answer=undefined;this.log.replaceChildren();this.field.value='';this.gate=null;
  }
  async check(signal) {
    const a=this.cfg;
    const list=await this.hass.callWS({type:'assist_pipeline/pipeline/list'});
    const p=list.pipelines.find(row=>row.id===a.pipeline);
    if(!this.active(signal) || !p || p.conversation_engine!==a.agent || p.stt_engine!==a.stt || p.tts_engine!==a.tts)
      throw Error('Pipeline changed');
    return p;
  }
  async capture() {
    if (this.busy || this.closed) return;
    if (!this.direct) {this.file.click();return;}
    const {signal}=this.signal;
    this.setBusy('permission','Waiting for microphone permission…');
    try {
      const stream=await navigator.mediaDevices.getUserMedia({audio:{channelCount:1},video:false});
      if (!this.active(signal)) {stream.getTracks().forEach(t=>t.stop());return;}
      this.stream=stream;
      const rec=this.recorder=new MediaRecorder(stream), chunks=[];
      rec.ondataavailable=e=>chunks.push(e.data);
      rec.onstop=()=>{
        if(!this.active(signal)) return;
        this.stopCapture();this.transcribe(new Blob(chunks,{type:rec.mimeType}));
      };
      rec.onerror=()=>{if(this.active(signal))this.interruptRecording();};
      rec.start();this.setBusy('recording',this.auto?'Listening…':'Listening… Tap Finish to review.');
      if(this.auto) this.monitor(stream);
      if(this.calling&&!this.gate){this.endCall('Audio monitoring unavailable.');return;}
      this.limit=setTimeout(()=>this.auto && this.gate && this.gate.voiced<100?this.cancelSilent():this.stopCapture(),20000);
    } catch {if(this.active(signal)) this.interruptRecording();}
  }
  interruptRecording() {
    this.signal.abort();this.signal=new AbortController();this.stopCapture();
    this.setBusy('','Microphone unavailable. Allow access or use keyboard dictation.');
  }
  async transcribe(clip) {
    const {signal}=this.signal;
    this.release();
    this.setBusy('speech','Transcribing in Home Assistant…');
    try {
      const pcm=await monoPCM(clip);
      if (!this.active(signal)) return;
      const p=await this.check(signal);
      const result=await speechStage(this.hass.connection,p.id,'stt',{sample_rate:16000},signal,pcm);
      if (!this.active(signal)) return;
      const words=result.text?.trim();
      if (!words) throw Error('No words');
      if(this.calling&&/^(?:stop|end (?:the )?(?:call|conversation)|hang up|goodbye|bye)[.!?]*$/i.test(words)){
        this.endCall('Conversation ended.');return;
      }
      const draft=[this.field.value.trim(),words].filter(Boolean).join(' ');
      if (draft.length>this.field.maxLength) throw Error('Draft full');
      this.field.value=draft;this.field.oninput();
      if(this.auto) {
        this.busy='';await this.send();
      } else {this.setBusy('','Review the draft, then tap Send.');this.field.focus();}
    } catch {
      if(this.active(signal)) this.setBusy('','Could not transcribe. Try a shorter recording or use dictation.');
    }
  }
  async send(confirmed=false) {
    const text=this.field.value.trim();
    if (!text || this.busy || this.closed) return;
    const {signal}=this.signal;
    this.release();this.play.hidden=true;
    this.setBusy('sending','Waiting for a reply…');
    this.deadline=setTimeout(()=>{if (this.active(signal)) this.interrupt();},45000);
    try {
      let reply=localReading(this.panel,text);
      const local=Boolean(reply);
      if(!local && this.sendButton.textContent==='Check') {
        this.setBusy('','This value is no longer available.');return;
      }
      if (!reply && !confirmed) {
        this.setBusy('','Draft only. Tap Send to share this question with the cloud model, or edit it.');
        this.field.focus();return;
      }
      if (!reply) {
        const pipeline=await this.check(signal);
        const request={type:'conversation/process',agent_id:this.cfg.agent,text,language:pipeline.conversation_language && pipeline.conversation_language!=='*'?pipeline.conversation_language:pipeline.language};
        if (this.session) request.conversation_id=this.session;
        const result=await this.hass.callWS(request);
        if (!this.active(signal)) return;
        reply=result.response?.speech?.plain?.speech;
        if(result.response?.response_type==='error' || typeof reply!=='string' || !reply.trim()) throw Error('No reply');
        this.session=result.conversation_id;
      }
      this.field.value='';this.field.oninput();this.answer=reply.trim();
      this.log.append(el('p','mine',text),el('p','answer',(local?'Dashboard · ':'')+this.answer));
      while (this.log.childElementCount>12) this.log.firstChild.remove();
      this.log.scrollTop=this.log.scrollHeight;
      this.play.hidden=false;
      if (this.auto) {
        clearTimeout(this.deadline);
        this.busy='';await this.listen();return;
      }
      this.setBusy('',this.answer.length>1200?'Listen reads the first 1,200 characters.':'Tap Listen to hear this reply on this device.');
    } catch {
      if (this.active(signal)) { this.session=undefined;this.setBusy('','No reply. Your draft is here. Check the assistant before retrying.'); }
    } finally { if(!signal.aborted) clearTimeout(this.deadline); }
  }
  async listen() {
    if(this.busy || !this.answer || this.closed) return;
    const {signal}=this.signal;
    this.setBusy('listening','Preparing audio…');
    try {
      if (!this.audio) {
        const p=await this.check(signal);
        const result=await speechStage(this.hass.connection,p.id,'tts',{text:this.answer.slice(0,1200)},signal);
        if (!this.active(signal)) return;
        if (!/^\/api\/tts_proxy\/[a-zA-Z0-9_-]+\.[a-z0-9]+$/i.test(result.url)) throw Error('Audio path');
        const response=await this.hass.fetchWithAuth(result.url,{signal,cache:'no-store',redirect:'error'});
        if(!response.ok || !response.headers.get('content-type')?.startsWith('audio/')) throw Error('Audio');
        const sound=await response.blob();
        if(!this.active(signal)) return;
        if(this.auto && await this.replyAudio(sound,signal)) return;
        if(!this.active(signal)) return;
        this.url=URL.createObjectURL(sound);
        this.audio=new Audio(this.url);
      }
      this.audio.onended=()=>this.afterReply(signal);
      this.audio.onerror=()=>{this.release();this.setBusy('','Audio unavailable.');};
      await this.audio.play();
      if (this.active(signal)) this.state.textContent='Playing on this device.';
    } catch (error) {
      if (!this.active(signal)) return;
      if (error.name==='NotAllowedError' && this.audio) this.setBusy('','Tap Listen again to start playback.');
      else {this.release();this.setBusy('','Voice unavailable. The reply is still here.');}
    }
  }
}

function tool(label,icon,onClick) {
  const b=action(label,onClick);
  const symbol=document.createElementNS('http://www.w3.org/2000/svg','svg');
  const path=document.createElementNS(symbol.namespaceURI,'path');
  path.setAttribute('d',({
    text:'M4 4h16v13H9l-5 4zM8 9h8M8 13h5',
    plans:'M2 7l10-5 10 5-10 5zM2 12l10 5 10-5M2 17l10 5 10-5',
    wave:'M3 10v4M7.5 6v12M12 2v20M16.5 7v10M21 10v4',
    close:'M6 6l12 12M6 18L18 6', mic:'M9 5a3 3 0 016 0v7a3 3 0 01-6 0zM5 11a7 7 0 0014 0M12 18v4',
    more:'M4 7h8m5 0h3M4 17h3m5 0h8M12 5h5v4h-5zM7 15h5v4H7z'
  })[icon]);
  for (const [k,v] of Object.entries({viewBox:'0 0 24 24',fill:'none',stroke:'currentColor','stroke-width':'1.75','stroke-linejoin':'round','stroke-linecap':'round','aria-hidden':'true'}))
    symbol.setAttribute(k,v);
  symbol.append(path);b.prepend(symbol);return b;
}

// Navigation only. HA decides whether the viewer can operate the selected entity.
function related(hass,cfg,key) {
  if (cfg.controls!==true || offline(hass) || !hass.user?.id || !['first','second','vehicle'].includes(key)) return [];
  const id=cfg[key], device=hass.entities?.[id]?.device_id;
  if (!hass.states?.[id]) return [];
  if (!device) return [id];
  if (key==='vehicle' && cfg.charging && hass.entities[cfg.charging]?.device_id!==device) return [];
  return Object.keys(hass.entities).filter(e=>hass.entities[e].device_id===device && hass.states[e] &&
    !hass.entities[e].disabled_by && /^[a-z_]+\.[a-z0-9_]+$/.test(e));
}

// Only show the setting the control represents. Other state changes, such as
// a temperature sample, must not appear to acknowledge a service request.
function reportedSetting(hass,cfg,key,id) {
  const state=hass?.states?.[id],a=state?.attributes||{};
  const device=key==='vehicle'?'Vehicle':caption(cfg[key+'_label'])||'Thermostat';
  const unit=hass?.config?.unit_system?.temperature;
  if(!available(state))return null;
  if(id===cfg.ev_switch && key==='vehicle' && ['on','off'].includes(state.state))
    return {name:'Charging switch',value:state.state==='on'?'On':'Off'};
  if(id===cfg.ev_port && key==='vehicle' && ['closed','open','opening','closing'].includes(state.state))
    return {name:'Charge port',value:state.state};
  if(id===cfg.charge_limit && key==='vehicle' && a.unit_of_measurement==='%' && scalar(state.state,0,100)!=null)
    return {name:'Charge limit',value:show(+state.state,'%')};
  if((id===cfg[key] && key!=='vehicle') || (id===cfg.ev_climate && key==='vehicle')) {
    const mode=new Map([['heat','Heat'],['cool','Cool'],['heat_cool','Heat / cool'],['auto','Auto'],
      ['dry','Dry'],['fan_only','Fan'],['off','Off']]).get(state.state);
    if(!mode)return null;
    const target=mode==='Off'?'':normal(a.target_temp_low)&&normal(a.target_temp_high)?
      decimal(a.target_temp_low)+'–'+decimal(a.target_temp_high):normal(a.temperature)?decimal(a.temperature):'';
    return {name:key==='vehicle'?'Cabin climate':device,
      value:mode+(target?' · '+target+(['°F','°C'].includes(unit)?unit:'°'):'')};
  }
  return null;
}

function readingAge(ms) {
  if(!Number.isFinite(ms)||ms>Date.now()+30000)return 'Time unavailable';
  const mins=Math.floor((Date.now()-ms)/60000);
  return mins<1?'Within the last minute':mins<60?mins+' min ago':mins<1440?Math.floor(mins/60)+' h ago':Math.floor(mins/1440)+' d ago';
}

function explainReadings(card) {
  const f=card.facts,cfg=card.cfg,states=card.data?.states||{},s=f.server,c=f.car;
  const rows=[];
  const add=(label,detail,time)=>rows.push({label,detail,time:readingAge(time)});
  if(s){
    const name=caption(cfg.server_label)||'Server';
    if(!s.online)add(name,'No recent sample. Check the collector and health sync.',instant(states[cfg.health]));
    else {
      const failures=[s.backupOk===false?'Critical':'',s.fullOk===false?'Full':''].filter(Boolean);
      const health=[failures.length?failures.join(' and ')+' backup reported an error.':'',
        s.backupHours>=36?'Critical backup is at least 36 hours old.':'',
        s.plex===false?'Plex did not respond to the last check.':'',
        s.freePct==null?'Free storage unavailable.':show(s.freePct,'% free.')+(s.freePct<=15?' Storage warning at 15% or less.':'')];
      add(name,health.filter(Boolean).join(' '),s.asOf);
    }
  }
  for(const z of f.zones){
    const st=states[cfg[z.key]],threshold=f.unit==='°C'?1.5:3;
    const parts=[];
    if(z.temp==null)parts.push('Room temperature unavailable.');
    else {
      parts.push('Room '+show(z.temp,f.unit||'°')+'.');
      if(st?.state==='off')parts.push('Thermostat off.');
      else if(z.target!=null) {
        const a=st?.attributes||{},range=normal(a.target_temp_low)&&normal(a.target_temp_high);
        parts.push(range?'Target range '+decimal(a.target_temp_low)+'–'+decimal(a.target_temp_high)+(f.unit||'°')+'.':
          'Target '+show(z.target,f.unit||'°')+'.');
        if(Math.abs(z.temp-z.target)>=threshold)parts.push('Gap of at least '+threshold+'°.');
      }else parts.push('Target unavailable.');
    }
    add(z.label,parts.join(' '),instant(st));
    if(cfg[z.key+'_humidity']||z.humidity!=null){
      const rh=states[cfg[z.key+'_humidity']];
      add(z.label+' humidity',z.humidity==null?'Humidity unavailable.':
        show(z.humidity,'%')+(z.humidity<=30||z.humidity>=60?'. Highlighted at 30% or below and 60% or above.':''),
        instant(available(rh)&&rh.attributes?.unit_of_measurement==='%'&&scalar(rh.state,0,100)!=null?rh:st));
    }
  }
  if(c){
    const status=!c.charging?'Charging status unavailable.':!recent(c.updated,7200)?'Older charging report. Current status unknown.':
      c.charging==='no_power'?'Charger reports no power.':
      c.charging==='stopped'?'Charging stopped. The car has not supplied a reason here.':
      'Last report · '+c.charging.replaceAll('_',' ')+'.';
    add(caption(cfg.vehicle_label)||'Vehicle',status,c.updated);
    add('Battery',c.battery==null?'Battery unavailable.':show(c.battery,'%')+(c.battery<=20?' · Low at 20% or less':''),instant(states[cfg.vehicle]));
    if(cfg.charge_limit)add('Charge limit',c.limit==null?'Charge limit unavailable.':show(c.limit,'%'),instant(states[cfg.charge_limit]));
    if(cfg.cable)add('Charge cable',c.cable==null?'Cable status unavailable.':c.cable?'Last reported connected.':'Last reported unplugged.',c.cableAt);
  }
  if(cfg.weather) {
    const wx=card.weather;
    add('Outdoor report',wx?.available&&wx.temp!=null?show(wx.temp,wx.unit)+' · '+wx.label:'Latest temperature unavailable.',
      instant(states[cfg.weather]));
    if(cfg.rain_rate)add('Local gauge',wx?.rate!=null?show(wx.rate,' mm/h'):'No current rate used.',instant(states[cfg.rain_rate]));
  }
  for(const m of f.motion)add(m.label+' · exterior',m.state+'. Outdoor movement cannot confirm whether anyone is inside.',m.time);
  return rows;
}

class Panels {
  constructor(card) {
    this.card=card;
    this.nav=el('div','actions');this.caption=el('div','ask-caption');
    this.box=el('dialog','sheet');
    this.box.setAttribute('aria-labelledby','sheet-title');
    this.box.oncancel=e=>{e.preventDefault();this.close();};
    this.box.onclick=e=>{
      const b=this.box.getBoundingClientRect();
      if (e.target===this.box && (e.clientX<b.left || e.clientX>b.right || e.clientY<b.top || e.clientY>b.bottom)) this.close();
    };
    this.box.onclose=()=>{if (!this.box.open && this.mode) this.close();};
    this.readback=el('div','readback');
    this.readback.setAttribute('role','status');
    this.why=action('Why these highlights?',()=>this.explain());
    this.why.className='why';
    this.why.setAttribute('aria-expanded','false');
    this.why.setAttribute('aria-controls','house-details');
    this.why.setAttribute('aria-haspopup','dialog');
    this.box.id='house-details';
    this.hide=()=>{if (document.hidden) {this.resetReadback();this.close();}};
  }
  get cfg() { return this.card.cfg; }
  get hass() { return this.card.disconnected?null:this.card.data; }
  close() {
    const back=this.mode==='explain' && this.why.isConnected && !document.hidden && !offline(this.hass) && this.hass?.user?.id===this.user;
    this.why.setAttribute('aria-expanded','false');
    this.reasons=null;
    const stop=this.endForecast;this.endForecast=null;
    if(stop)Promise.resolve().then(stop).catch(()=>{});
    this.overview=null;
    clearTimeout(this.idle);
    this.mode=null;
    this.chat?.dispose();this.chat=null;
    this.plan?.clear();this.plan=null;
    for (const image of this.images||[]) image.clear();
    this.images=[];
    if(this.box.open) this.box.close();
    this.box.replaceChildren();
    if(back)this.why.focus({preventScroll:true});
  }
  begin(mode,title) {
    this.close();
    this.mode=mode;
    this.box.className='sheet '+mode;
    const head=el('header'), h=el('h2',null,title);
    h.id='sheet-title';
    const close=tool('','close',()=>this.close());
    close.className='close';close.setAttribute('aria-label','Close');
    head.append(h,close);this.box.append(head);
    this.box.oninput=this.box.onpointerdown=this.box.onkeydown=()=>{
      clearTimeout(this.idle);
      this.idle=setTimeout(()=>this.close(),180000);
    };
    this.box.oninput();
  }
  update() {
    const h=this.hass;
    const down=offline(h) || !h.user?.id;
    if (down || this.conn!==h.connection || this.user!==h.user.id) this.close();
    this.conn=h?.connection;this.user=h?.user?.id;
    this.showReadback();
    this.brief();
    this.why.hidden=down||!this.cfg.insights;
    if(this.mode==='explain')this.refreshReasons();
    if(this.mode==='systems')this.updateSystems();
    const {floors,assistant}=this.cfg;
    const items=[];
    this.caption.textContent='';
    if (floors?.length) items.push(tool('Floors','plans',()=>floors.every(f=>f.cutaway)?this.stack():this.floor(Math.max(0,floors.findIndex(f=>f.zone==='first')))));
    if (assistant && !this.cfg.sample) {
      const open=voice=>{
        if (!this.ready()) return;
        this.begin('chat','Ask '+(caption(assistant.name)||'assistant'));
        this.chat=new Conversation(this);
        this.box.showModal();
        if (voice) this.chat.startVoice();else this.chat.field.focus();
      };
      const ask=tool('Ask '+(caption(assistant.name)||'assistant'),'wave',()=>open(true));
      const type=tool('Text','text',()=>open(false));
      ask.className='ask';type.className='type';
      ask.disabled=type.disabled=down || !this.ready();items.push(ask,type);
      this.caption.textContent=window.isSecureContext && navigator.mediaDevices?.getUserMedia && window.MediaRecorder?
        'Local answers play here · Cloud questions wait for Send':
        'Voice clip or Text · Live mic needs a secure connection';
    }
    for (const b of items) if (down) b.disabled=true;
    this.nav.replaceChildren(...items);
    if (this.chat && !this.ready()) this.close();
    if (this.mode==='floors') this.updateZone();
    if (this.mode==='stack') this.stackReadings();
    if (this.mode==='device' && (!related(h,this.cfg,this.deviceKey).length ||
        this.deviceId!==h.entities?.[this.cfg[this.deviceKey]]?.device_id)) this.close();
    if(this.mode==='device')this.deviceVisual();
  }
  ready() {
    const h=this.hass,s=h?.states?.[this.cfg.assistant?.agent];
    return !offline(h) && !!h.user?.id && !!s && s.state!=='unavailable' && s.attributes?.supported_features===0;
  }
  metric(key,node) {
    const index=this.cfg.floors?.findIndex(f=>f.zone===key)??-1;
    const can=related(this.hass,this.cfg,key).length>0;
    if (index<0 && !can) return node;
    const b=action('',()=>index>=0?this.floor(index):this.device(key));
    b.className=node.className+' mapped';
    b.setAttribute('aria-haspopup','dialog');
    b.disabled=offline(this.hass)||!this.hass?.user?.id;
    b.append(...node.childNodes);
    return b;
  }
  stack() {
    if (offline(this.hass)) return;
    this.begin('stack','House cutaway');
    this.images=[];
    const pile=el('div','pile');
    for(let i=this.cfg.floors.length-1;i>=0;i--){
      const f=this.cfg.floors[i];
      const tier=action('',()=>this.floor(i));tier.className='tier';
      const img=el('img'),status=el('small','asset-state');
      img.alt='';img.hidden=true;
      const picture=new LocalPicture(img,status);this.images.push(picture);
      const legend=el('span','legend');
      legend.append(el('small','eyebrow','Level '+String(i).padStart(2,'0')),el('strong',null,caption(f.label)));
      const stat=el('span','floor-status',caption(f.feature));
      if (f.zone) stat.dataset.zone=f.zone;
      legend.append(stat);
      tier.append(legend,img,status);pile.append(tier);
      picture.sync(this.hass,f.cutaway.stack);
    }
    this.box.append(pile);this.stackReadings();this.box.showModal();
  }
  stackReadings() {
    for(const stat of this.box.querySelectorAll('[data-zone]')){
      const key=stat.dataset.zone;
      const s=this.hass.states[this.cfg[key]],v=s?.attributes?.current_temperature;
      const unit=this.hass.config?.unit_system?.temperature;
      const rh=this.card.facts?.zones.find(z=>z.key===key)?.humidity;
      stat.textContent=caption(this.cfg[key+'_label'])+' · '+(available(s)&&normal(v)?decimal(v)+(['°F','°C'].includes(unit)?unit:'°'):'—')+(rh==null?'':' · '+show(rh,'% RH'));
    }
  }
  floor(index,plan=false) {
    if(offline(this.hass)) return;
    const levels=this.cfg.floors;
    this.begin('floors','Floors');
    const tabs=el('div','levels');
    this.detail=el('div','detail');
    const frame=el('div','plan-image'), figure=el('div','drawing'), pic=el('img'), status=el('div','plan-error');
    pic.hidden=true;this.plan=new LocalPicture(pic,status);
    const content=el('div','plan-body');
    const nav=el('div','floor-nav');
    let current=index;
    const choose=i=>{
      current=i;nav.replaceChildren();
      const f=this.level=levels[i];
      [...tabs.children].forEach((b,j)=>b.setAttribute('aria-pressed',String(i===j)));
      const cut=f.cutaway && !plan?f.cutaway:null;
      const zoom=cut?1:f.zoom||1;
      frame.classList.toggle('iso',!!cut);
      if(levels.every(x=>x.cutaway)) nav.append(tool('All levels','plans',()=>this.stack()));
      if(f.cutaway) nav.append(action(cut?'Plan':'Cutaway',()=>{plan=!plan;choose(current);}));
      figure.style.width=100*zoom+'%';figure.style.marginLeft=50*(1-zoom)+'%';
      figure.classList.toggle('blueprint',!cut && !!f.blueprint);
      pic.alt=caption(f.label)+(cut?' cutaway':' floor plan');
      this.plan.sync(this.hass,cut?cut.photo:f.photo);
      this.dot=null;
      figure.replaceChildren(pic);
      this.detail.replaceChildren();
      if (f.zone) {
        const dot=action('',()=>{
          if (related(this.hass,this.cfg,f.zone).length) return this.device(f.zone);
          this.detail.scrollIntoView({block:'nearest'});this.detail.firstChild?.classList.toggle('flash');
        });
        this.dot=el('span','ring');dot.append(this.dot);
        dot.className='marker'; dot.style.left=(cut||f).x+'%';dot.style.top=(cut||f).y+'%';figure.append(dot);
      }
      this.updateZone();
    };
    levels.forEach((f,i)=>tabs.append(action(caption(f.label),()=>choose(i))));
    frame.append(figure,status);content.append(frame,this.detail);this.box.append(tabs,content,nav);
    choose(index);this.box.showModal();tabs.children[index].focus();
  }
  updateZone() {
    const h=this.hass, f=this.level, key=f.zone;
    const note=el('p','hint',caption(f.note));
    if (!key) {this.detail.replaceChildren(note);return;}
    const tile=metric(key,h.states[this.cfg[key]],this.cfg,h.states,h.config?.unit_system?.temperature);
    const value=tile.querySelector('.value').textContent;
    this.dot.textContent=value.replace(/(°)[FC]/,'$1');
    this.dot.parentNode.setAttribute('aria-label',tile.querySelector('.key').textContent+' · '+value+' · Thermostat');
    if (this.detail.firstChild) this.detail.firstChild.replaceWith(tile);
    else {
      this.detail.append(tile,note);
      if (related(h,this.cfg,key).length) {
        const button=tool('Device controls','more',()=>this.device(key));
        button.className='primary';this.detail.append(button);
      }
    }
  }
  brief() {
    const f=this.card.facts, strip=this.card.highlights, links=this.card.links;
    const off=offline(this.hass)||!this.hass.user?.id;
    if (off || !this.cfg.insights){strip.replaceChildren();links.replaceChildren();return;}
    const update=(parent,buttons)=>{
      const old=parent.querySelector(':focus')?.dataset.open;
      parent.replaceChildren(...buttons);
      if(old) [...parent.children].find(b=>b.dataset.open===old)?.focus({preventScroll:true});
    };
    const go=key=>{
      if(key==='system'||key==='activity') this.systems();
      else if(key==='weather')this.forecast();
      else if(related(this.hass,this.cfg,key).length)this.device(key);
      else this.systems();
    };
    const button=(key,title,detail,priority)=>{
      const b=action('',()=>go(key));b.dataset.open=key;
      b.className='insight'+(priority>=2?' attention':'');
      b.append(el('strong',null,title),el('span',null,detail));return b;
    };
    const next=insights(f);
    update(strip,next.map(i=>button(i.key,i.title,i.detail,i.priority)));
    const options=[];
    if(this.cfg.weather)options.push(button('weather','Forecast','Next 12 hours'));
    if(f.motion.length) options.push(button('activity','Exterior',f.motion.some(m=>m.active)?'Motion detected':f.motion.filter(m=>m.state!=='Unavailable').length+' sensors reporting'));
    if(f.server)options.push(button('system',caption(this.cfg.server_label)||'Server',f.server.online?
      'CPU '+show(f.server.processor,'%')+' · '+show(f.server.freePct,'% free'):'Data unavailable'));
    update(links,options);
  }
  systems() {
    this.begin('systems','Around the house');
    this.systemBody=el('div','health');
    this.box.append(this.systemBody);this.updateSystems();this.box.showModal();
  }
  updateSystems(){
    const {server:s,motion,zones}=this.card.facts;
    const content=this.systemBody;content.replaceChildren();
    const rows=(title,entries)=>{
      const grid=el('div','telemetry');
      for(const [key,val,note] of entries){
        const row=el('div');row.append(el('span',null,key),el('strong',null,val));
        if(note)row.append(el('small',null,note));
        grid.append(row);
      }
      content.append(el('h3',null,title),grid);
    };
    if(s){
      const name=caption(this.cfg.server_label)||'Server';
      const backup=(ok,hours)=>[ok==null?'Unknown':ok?'Succeeded':'Error',hours==null?'':hours<1?'Within the last hour':Math.floor(hours)+' h ago'];
      if(s.online)rows(name+' · '+localTime(s.asOf),[
        ['CPU',show(s.processor,'%')],['Memory in use',show(s.memory,'%')],
        ['Free storage',show(s.freeGb,' GB'),show(s.freePct,'% free')],
        ['Critical backup',...backup(s.backupOk,s.backupHours)],['Full backup',...backup(s.fullOk,s.fullHours)],
        ['Plex',s.plex==null?'Unknown':s.plex?'Responding':'Check failed']]);
      else content.append(el('h3',null,name),el('p','hint','No recent health sample. Check the collector and the health sync job.'));
      if(caption(this.cfg.future_host))content.append(el('p','hint',caption(this.cfg.future_host)+' · Awaiting installation'));
    }
    if(motion.length){
      rows('Exterior',motion.map(m=>[m.label,m.state,m.state==='Unavailable'?'':'Last change · '+localTime(m.time)]));
      content.append(el('p','hint','Outdoor motion does not establish who is home.'));
    }
    if(zones.length)rows('Indoor climate',zones.map(z=>[z.label,show(z.temp,this.card.facts.unit||'°'),z.humidity==null?'Humidity unavailable':show(z.humidity,'% humidity')]));
  }
  async forecast(){
    if(!this.cfg.weather||offline(this.hass))return;
    this.begin('forecast','Next 12 hours');
    const node=el('div','timeline'),status=el('p','hint','Checking hourly forecast…');
    this.box.append(node,status);this.box.showModal();
    const id=this.cfg.weather,conn=this.hass.connection;
    const valid=()=>this.mode==='forecast'&&node.isConnected&&this.cfg.weather===id&&this.hass?.connection===conn;
    const render=data=>{
      if(!valid())return;
      const now=Date.now();
      const rows=(Array.isArray(data?.forecast)?data.forecast:[]).filter(x=>recentForecast(x?.datetime,now)).slice(0,12);
      node.replaceChildren();
      status.textContent=rows.length?'Forecast from Home Assistant · Local time':'No upcoming hourly forecast.';
      for(const item of rows){
        const time=new Date(item.datetime).toLocaleTimeString([],{hour:'numeric',minute:'2-digit'});
        const w=sceneWeather({state:item.condition,attributes:{temperature:item.temperature,temperature_unit:this.card.weather?.unit}});
        const wet=scalar(item.precipitation_probability,0,100);
        const row=el('div');row.append(el('span',null,time),el('strong',null,show(w.temp,w.unit)),
          el('span',null,w.label),el('span',null,wet==null?'—':show(wet,'% chance')));
        node.append(row);
      }
    };
    try{
      const end=await conn.subscribeMessage(render,{type:'weather/subscribe_forecast',entity_id:id,forecast_type:'hourly'});
      if(valid())this.endForecast=end;else await end();
    }catch {if(valid())status.textContent='Hourly forecast unavailable.';}
  }
  resetReadback(){
    clearTimeout(this.readbackTimer);
    this.watch=null;
    this.readback.replaceChildren();
  }
  observe(key,id){
    this.resetReadback();
    const h=this.hass,device=h.entities?.[id]?.device_id;
    const value=reportedSetting(h,this.cfg,key,id);
    if(!value || !device || !this.cfg.insights)return;
    this.watch={key,id,device,initial:value.value,at:instant(h.states[id]),user:h.user.id,conn:h.connection};
    this.readbackTimer=setTimeout(()=>this.resetReadback(),120000);
    this.showReadback();
  }
  showReadback(){
    const w=this.watch,h=this.hass;
    if(!w)return;
    if(offline(h)||document.hidden||h.user?.id!==w.user||h.connection!==w.conn||
       h.entities?.[w.id]?.device_id!==w.device||!related(h,this.cfg,w.key).includes(w.id)) {
      this.resetReadback();return;
    }
    const now=reportedSetting(h,this.cfg,w.key,w.id),time=instant(h.states[w.id]);
    const newer=now && now.value!==w.initial && Number.isFinite(w.at) && time>w.at && time<=Date.now()+30000;
    const line=now?now.name+' · '+(newer?w.initial+' → ':'')+now.value+' · Reported '+localTime(time):
      'Current setting unavailable';
    if(this.readback.firstChild?.textContent===line)return;
    if(!this.readback.firstChild){
      const dismiss=action('Dismiss',()=>this.resetReadback());
      this.readback.append(el('span'),dismiss);
    }
    this.readback.firstChild.textContent=line;
  }
  explain(){
    if(!this.cfg.insights||offline(this.hass)||!this.hass.user?.id)return;
    this.begin('explain','Why these highlights?');
    this.why.setAttribute('aria-expanded','true');
    this.reasons=el('div','reason-list');
    this.box.append(el('p','hint','Based on the latest Home Assistant reports. Times show when each reading was reported, or when motion changed. Only the top three highlights appear.'),this.reasons);
    this.refreshReasons();
    this.box.showModal();
  }
  refreshReasons(){
    const rows=explainReadings(this.card);
    const leads=insights(this.card.facts);
    const top=el('div','why-now');
    for(const item of leads){
      const line=el('div');
      line.append(el('strong',null,item.title),el('span',null,item.detail));
      top.append(line);
    }
    if(!leads.length)top.append(el('span',null,'No current highlights from these readings.'));
    const sections=rows.map(({label,detail,time})=>{
      const node=el('section');
      node.append(el('strong',null,label),el('span',null,detail),el('small',null,time));
      return node;
    });
    this.reasons.replaceChildren(top,...sections);
  }
  openNative(key,id){
    if (!related(this.hass,this.cfg,key).includes(id))return;
    this.observe(key,id);
    this.close();
    this.card.dispatchEvent(new CustomEvent('hass-more-info',{bubbles:true,composed:true,detail:{entityId:id}}));
  }
  deviceVisual(){
    const k=this.deviceKey,h=this.hass,cfg=this.cfg,root=this.overview;
    if(!root)return;
    const {car,zones,unit}=this.card.facts,prev=root.querySelector(':focus')?.dataset.control;
    const metrics=el('div','telemetry'),controls=el('div','shortcuts');
    const add=(label,value)=>{const v=el('div');v.append(el('span',null,label),el('strong',null,value));metrics.append(v);};
    const control=(field,label)=>{
      const id=cfg[field];
      if(!related(h,cfg,k).includes(id))return;
      const b=action(label,()=>this.openNative(k,id));b.dataset.control=field;b.disabled=!available(h.states[id]);controls.append(b);
    };
    root.replaceChildren();
    if(k==='vehicle'){
      if(!car)return;
      const art=el('div','ev-stage');
      // Only numeric and boolean inputs enter the drawing. No entity strings.
      const drawing=evSvg({plugged:car.cable===true,charging:car.charging==='charging'&&recent(car.updated,7200),
        limit:car.limit,soc:car.battery});
      const svg=new DOMParser().parseFromString(drawing,'image/svg+xml').documentElement;
      if(svg.localName==='svg')art.append(document.importNode(svg,true));
      const headline=el('div','ev-head');headline.append(el('strong',null,show(car.battery,'%')),
        el('span',null,(recent(car.updated,7200)?'':'Last report · ')+(car.charging||'Unknown').replaceAll('_',' ')));
      art.prepend(headline);root.append(art);
      add('Cable',car.cable==null?'Unknown':car.cable?'Connected':'Unplugged');
      add('Limit',show(car.limit,'%'));add('Power',show(car.kw,' kW'));
      add('Charge rate',show(car.rate,' '+car.rateUnit));
      add('Estimated finish',recent(car.updated,7200)&&car.charging==='charging'&&car.eta>Date.now()?localTime(car.eta):'—');
      const cabin=h.states[cfg.ev_climate];
      if(related(h,cfg,k).includes(cfg.ev_climate))add('Cabin',available(cabin)?show(scalar(cabin.attributes?.current_temperature),unit||'°'):'—');
      root.append(el('p','hint','Last reported · Charging '+localTime(car.updated)+' · Cable '+localTime(car.cableAt)));
      control('ev_switch','Charging');control('charge_limit','Charge limit');control('ev_port','Charge port');control('ev_climate','Cabin climate');
    }else{
      const zone=zones.find(z=>z.key===k);
      if(!zone)return;
      const tile=metric(k,h.states[cfg[k]],cfg,h.states,unit);
      const dial=tile.querySelector('.ring');
      const focus=el('div','climate-focus');
      focus.append(dial,tile.querySelector('.settings'));root.append(focus);
      add('Humidity',show(zone.humidity,'%'));
      add('Last update',localTime(instant(h.states[cfg[k]])));
      control(k,'Temperature & mode');
    }
    root.append(metrics,controls);
    if(prev)[...controls.children].find(b=>b.dataset.control===prev)?.focus({preventScroll:true});
  }

  device(key) {
    const h=this.hass, cfg=this.cfg, ids=related(h,cfg,key);
    if (!ids.length) return;
    const label=caption(cfg[key+'_label'])||(key==='vehicle'?'Vehicle':'Thermostat');
    this.begin('device',label);
    this.deviceKey=key;this.deviceId=h.entities?.[cfg[key]]?.device_id;
    this.overview=el('div','overview');this.box.append(this.overview);this.deviceVisual();
    const list=el('div','devices');
    const groups=new Map();
    for (const id of ids) {
      const domain=id.split('.')[0];
      const group=({sensor:'Readings',binary_sensor:'Readings',device_tracker:'Location',button:'Buttons',
        number:'Adjustments',select:'Options',switch:'Switches',lock:'Locks',cover:'Openings',climate:'Climate',
        media_player:'Media',update:'Updates'})[domain]||'Other';
      if(!groups.has(group)) groups.set(group,[]);
      groups.get(group).push(id);
    }
    this.box.append(el('div','hint','Choose an item to open its Home Assistant panel. Commands there can operate the device.'));
    const index=cfg.floors?.findIndex(f=>f.zone===key)??-1;
    if(index>=0) this.box.append(tool('View floor','plans',()=>this.floor(index)));
    for(const group of ['Climate','Adjustments','Options','Switches','Openings','Locks','Buttons','Media','Updates','Other','Readings','Location']) {
      if (!groups.has(group)) continue;
      const section=el('details');
      section.open=!['Readings','Location','Buttons','Updates'].includes(group);
      section.append(el('summary',null,group+' · '+groups.get(group).length));
      for (const id of groups.get(group)) {
        const title=caption(h.states[id].attributes?.friendly_name)||id.split('.')[1].replaceAll('_',' ');
        const row=action(title,()=>{
          this.openNative(key,id);
        });
        section.append(row);
      }
      list.append(section);
    }
    this.box.append(list);this.box.showModal();
  }
}

class HouseView extends HTMLElement {
  static getConfigElement() { return el(TYPE+'-editor'); }
  static getStubConfig() { return {title:'My home'}; }
  getCardSize() { return 8; }
  getGridOptions() { return {columns:12,rows:'auto'}; }
  constructor() {
    super();
    const root=this.attachShadow({mode:'open'}), card=el('ha-card'), hero=el('div','hero');
    this.scene=el('div','scene');
    this.canvas=el('canvas'); this.canvas.setAttribute('aria-hidden','true');
    const img=el('img'), status=el('div','photo-status');
    img.hidden=true; img.alt='';
    this.photo=new LocalPicture(img,status);
    this.vehicleArt=el('img');
    this.vehicleArt.alt='';this.vehicleArt.hidden=true;
    this.vehiclePicture=new LocalPicture(this.vehicleArt,el('span'));
    this.weatherLine=el('div','weather-line');
    this.pins=el('div'); this.pins.setAttribute('aria-hidden','true');
    this.scene.append(el('div','scenery'),img,this.canvas,this.pins,status);
    const summary=el('div','summary'), header=el('header');
    this.heading=el('div','title');this.stamp=el('div','stamp');
    this.temp=el('div','temperature');this.condition=el('div','condition');
    header.append(this.heading,this.stamp); summary.append(header,this.temp,this.condition);
    hero.append(summary,this.scene);
    this.stats=el('div','stats'); this.legend=el('div','pinlist');
    const bottom=el('div','bottom');
    this.info=el('span'); this.motion=el('button');this.motion.type='button';
    bottom.append(this.info,this.motion);
    this.examples=el('div','row');
    this.examples.style.cssText='display:flex;gap:6px;flex-wrap:wrap';
    this.tryRain=action('Try rain',()=>this.tryEffect('rain'));
    this.trySnow=action('Try snow',()=>this.tryEffect('snow'));
    this.cancel=action('Back to live',()=>this.tryEffect(null));
    this.examples.append(this.tryRain,this.trySnow,this.cancel);
    bottom.insertBefore(this.examples,this.motion);
    this.panels=new Panels(this);this.agenda=new Agenda(this.panels);
    this.highlights=el('div','brief');this.highlights.setAttribute('aria-live','polite');
    this.links=el('div','system-links');
    card.append(hero,this.stats,this.panels.readback,this.highlights,this.panels.nav,this.panels.caption,this.links,this.panels.why,this.weatherLine,this.legend,bottom,this.agenda.node);
    root.append(el('style',null,styles),card,this.panels.box);
    this.pref=matchMedia('(prefers-reduced-motion: reduce)');
    this.motion.onclick=()=>{ this.animate=!this.animate;this.refresh(); };
    this.onMotion=()=>{ this.animate=!this.pref.matches;this.refresh(); };
    this.animate=!this.pref.matches;
    this.refresh=()=>{
      cancelAnimationFrame(this.raf);
      if(!this.isConnected || !this.engine || !this.weather) return;
      this.motion.textContent=this.animate?'Pause effects':'Play effects';
      const w=this.scene.clientWidth,h=this.scene.clientHeight,dpr=Math.min(devicePixelRatio||1,2,2048/Math.max(1,w));
      this.canvas.width=Math.round(w*dpr); this.canvas.height=Math.round(h*dpr);
      const ctx=this.canvas.getContext('2d');ctx.setTransform(dpr,0,0,dpr,0,0);
      let last=-Infinity;
      const tick=t=>{
        if (t-last>=32) {
          this.engine.draw(ctx,w,h,t/1000,this.weather.effect,this.animate,this.weather.drift,this.heavy,this.weather.depthWind,this.weather.mixed);
          last=t;
        }
        if (this.animate && !document.hidden && this.visible && this.weather.effect!=='clear')
          this.raf=requestAnimationFrame(tick);
      };
      tick(performance.now());
    };
    this.size=new ResizeObserver(this.refresh);
    this.eye=new IntersectionObserver(([entry])=>{this.visible=entry.isIntersecting;this.refresh();});
    this.lost=()=>{this.disconnected=true;this.render();};
    this.ready=()=>{this.disconnected=false;this.render();};
  }
  tryEffect(effect) {
    clearTimeout(this.returnLive);
    this.preview=effect;
    if (effect) this.returnLive=setTimeout(()=>this.tryEffect(null),30000);
    this.render();
  }
  connectedCallback() {
    document.addEventListener('visibilitychange',this.panels.hide);
    this.size.observe(this.scene); this.eye.observe(this.scene);
    document.addEventListener('visibilitychange',this.refresh);
    this.pref.addEventListener('change',this.onMotion);
    this.bind();this.render();
  }
  disconnectedCallback() {
    document.removeEventListener('visibilitychange',this.panels.hide);this.panels.close();this.panels.resetReadback();this.agenda.clear();
    clearTimeout(this.checkAge);
    clearTimeout(this.expiry);clearTimeout(this.returnLive);this.preview=null;
    this.unbind(); this.photo.clear(); this.vehiclePicture.clear(); cancelAnimationFrame(this.raf);
    this.size.disconnect(); this.eye.disconnect();
    document.removeEventListener('visibilitychange',this.refresh);
    this.pref.removeEventListener('change',this.onMotion);
  }
  unbind() {
    this.conn?.removeEventListener?.('disconnected',this.lost);
    this.conn?.removeEventListener?.('ready',this.ready);
    this.conn=null;
  }
  bind() {
    if (!this.isConnected || this.conn===this.data?.connection) return;
    this.unbind(); this.conn=this.data?.connection;
    this.disconnected=false;
    this.conn?.addEventListener?.('disconnected',this.lost);
    this.conn?.addEventListener?.('ready',this.ready);
  }
  setConfig(cfg) {
    validate(cfg); this.panels.close();this.panels.resetReadback();this.cfg=cfg;
    this.engine=new SurfaceWeather(cfg.surfaces||[]);
    this.previous=null;
    this.ids=[cfg.assistant?.agent,cfg.charging,cfg.day_photo?'sun.sun':null,...fields.map(([k])=>cfg[k]),...extraFields.map(([k])=>cfg[k]),...(cfg.motion||[]).map(m=>m.entity),...(cfg.points||[]).map(p=>p.entity)].filter(Boolean);
    this.render();
  }
  set hass(hass) {
    this.data=hass;
    this.bind();
    const state=[hass?.connection,hass?.user?.id,hass?.config?.unit_system?.temperature,offline(hass),
      this.cfg?.controls?hass?.entities:null,hass?.states?.[this.panels.watch?.id],...(this.ids||[]).map(id=>hass?.states?.[id])];
    if (this.previous?.length===state.length && state.every((s,i)=>this.previous[i]===s)) return;
    this.previous=state;this.render();
  }
  render() {
    if (!this.isConnected || !this.cfg) return;
    const cfg=this.cfg, hass=this.disconnected?null:this.data, down=offline(hass), states=down?{}:hass.states||{};
    const sun=states['sun.sun'];
    const day=sun?.state==='above_horizon';
    this.photo.sync(hass,day && cfg.day_photo?cfg.day_photo:cfg.photo);
    this.heading.textContent=caption(cfg.title)||'My home';
    this.stamp.textContent=down?'Disconnected':cfg.sample?'Sample data':'Home Assistant';
    const state=states[cfg.weather];
    const report=Date.parse(state?.last_reported || state?.last_updated);
    clearTimeout(this.expiry);
    const age=Date.now()-report;
    const stale=Number.isFinite(age) && age>=7200000;
    if (Number.isFinite(age) && !stale)
      this.expiry=setTimeout(()=>this.render(),Math.min(86400000,7200010-age));
    const wx=sceneWeather(stale?null:state,cfg.facing);
    if (stale) wx.label='Weather report expired';
    // Hourly providers can lag sunrise and sunset. The sun entity supplies
    // the day/night distinction while the weather condition remains clear.
    if (!stale && cfg.day_photo && ((day && state?.state==='clear-night') ||
        (sun?.state==='below_horizon' && state?.state==='sunny'))) wx.label='Clear';
    const rain=states[cfg.rain_rate];
    if(available(rain)&&recent(instant(rain),600)&&['mm/h','in/h'].includes(rain.attributes?.unit_of_measurement)&&scalar(rain.state,0,1000)!=null){
      const rate=Number(rain.state)*(rain.attributes.unit_of_measurement==='in/h'?25.4:1);
      wx.rate=rate;
      if(rate>0&&wx.effect!=='snow'){
        wx.available=true;wx.effect='rain';wx.label='Local rain · '+decimal(rate)+' mm/h';
      }else if(!rate&&wx.effect==='rain'){
        wx.effect='clear';wx.label='No local rain measured';
      }
    }
    this.facts=houseFacts(cfg,down?null:hass,wx);
    clearTimeout(this.checkAge);
    if(!down&&(cfg.insights||cfg.rain_rate))this.checkAge=setTimeout(()=>this.render(),60000);
    this.examples.hidden=!cfg.preview_weather || !wx.available;
    if (this.examples.hidden) this.preview=null;
    this.cancel.hidden=!this.preview;
    this.tryRain.hidden=this.preview==='rain';
    this.trySnow.hidden=this.preview==='snow';
    if (this.preview) {
      wx.effect=this.preview;wx.mixed=false;
      this.stamp.textContent=(this.preview==='rain'?'Rain':'Snow')+' preview · 30 s';
    }
    if(this.preview!==this.lastPreview || wx.effect!==this.weather?.effect) {
      this.engine.layer=this.engine.cache=null;this.lastPreview=this.preview;
    }
    this.scene.className='scene '+wx.effect;
    this.weather=wx;this.heavy=wx.rate!=null?wx.rate>=7.5:['pouring','lightning-rainy'].includes(state?.state);
    this.temp.textContent=wx.temp===null?'—':decimal(wx.temp)+wx.unit;
    this.condition.textContent=cfg.weather?(this.preview?'Actual · ':'')+wx.label:'Select weather in the card editor';
    this.vehiclePicture.sync(hass,cfg.vehicle?cfg.vehicle_photo:null);
    const unit=hass?.config?.unit_system?.temperature;
    const configured=fields.slice(1).filter(([key])=>cfg[key]);
    this.stats.classList.toggle('equipment',Boolean(cfg.first && cfg.second && cfg.vehicle && !cfg.system && !cfg.gpu));
    this.stats.replaceChildren(...configured.map(([key])=>this.panels.metric(key,metric(key,states[cfg[key]],cfg,states,unit,this.vehicleArt))));
    this.panels.update();this.agenda.sync(hass,cfg.sample?null:cfg.agenda);
    this.weatherLine.replaceChildren();
    if (cfg.weather && wx.available) {
      const attr=state.attributes||{};
      const tile=(key,val,detail)=>{
        if (configured.length) {
          const piece=el('span',null,key);
          const direction=key==='Wind' && detail.startsWith('From ')?' '+detail.slice(5):'';
          piece.append(el('strong',null,val+direction));
          this.weatherLine.append(piece);
          return;
        }
        const node=el('div','metric');
        node.append(el('div','key',key),el('div','value',val),el('div','note',detail));
        this.stats.append(node);
      };
      if (normal(attr.wind_speed)) {
        const brg=Number(attr.wind_bearing);
        const dir=normal(attr.wind_bearing)?['N','NE','E','SE','S','SW','W','NW'][((Math.round(brg/45)%8)+8)%8]:'';
        tile('Wind',decimal(attr.wind_speed)+' '+caption(attr.wind_speed_unit),dir?'From '+dir:'Speed');
      }
      if (normal(attr.humidity)) tile('Humidity',decimal(attr.humidity)+'%','Outdoors');
      if (normal(attr.cloud_coverage)) tile('Cloud cover',decimal(attr.cloud_coverage)+'%','Sky');
      const event=Date.parse(sun?.attributes?.[day?'next_setting':'next_rising']);
      if (cfg.day_photo && available(sun) && Number.isFinite(event))
        tile(day?'Sunset':'Sunrise',new Date(event).toLocaleTimeString([],{hour:'numeric',minute:'2-digit'}),'Device time');
    }
    this.pins.replaceChildren();this.legend.replaceChildren();
    (cfg.points||[]).forEach(({x,y,entity},i)=>{
      const s=states[entity], style=['on','off'].includes(s?.state)?s.state:'lost';
      const label=caption(s?.attributes?.friendly_name)||'Light '+(i+1);
      placePin(this.pins,x,y,i+1,style);
      this.legend.append(el('span','pinrow '+style,(i+1)+'  '+label+' · '+({on:'On',off:'Off',lost:'Unavailable'})[style]));
    });
    this.info.textContent=(cfg.controls?'HA controls':cfg.assistant?'Conversation':'Read only')+(Number.isFinite(report)?' · Weather reported '+new Date(report).toLocaleString([], {month:'short',day:'numeric',hour:'numeric',minute:'2-digit'}):'');
    this.motion.hidden=wx.effect==='clear';
    this.refresh();
  }
}

const editorStyles=styles+`
  :host{color:var(--primary-text-color,#e7efff)}
  .grid{display:grid;gap:12px;grid-template-columns:repeat(auto-fit,minmax(min(210px,100%),1fr))}
  label{display:grid;min-width:0;gap:6px;font-size:14px}
  input,select,button{background:var(--card-background-color,#26394e);color:inherit;border:1px solid #879aae;border-radius:10px;padding:10px;font:inherit;min-width:0;max-width:100%;min-height:44px}
  select{width:100%}
  .scene{display:block;width:100%;padding:0;border:0;margin:12px 0}
  .scene:before{display:none}
  .photo-status{color:white}
  .row{display:flex;align-items:center;gap:8px;flex-wrap:wrap;margin:8px 0}
  .row span{margin-right:auto;overflow-wrap:anywhere}
  .row label{flex:1}
  .pin{pointer-events:none}
  p{font-size:14px;line-height:1.45}
  button:disabled{opacity:.48;cursor:default}
  .error{color:var(--error-color,#f6b789)}
`;
function picker(options,value='') {
  const select=el('select');
  for (const [id,name] of options) {
    const opt=el('option',null,name);opt.value=id;select.append(opt);
  }
  select.value=value;return select;
}
function field(parent,label,control) {
  const node=el('label',null,label);
  node.append(control);parent.append(node);
}
function action(label,click) {
  const b=el('button',null,label);b.type='button';b.onclick=click;return b;
}
class HouseViewEditor extends HTMLElement {
  constructor() { super();this.attachShadow({mode:'open'}); this.draft=[]; }
  setConfig(cfg) {
    validate(cfg);
    if (JSON.stringify(cfg)===JSON.stringify(this.cfg)) return;
    this.cfg=cfg;this.draft=[];this.render();
  }
  set hass(hass) {
    const ids=Object.keys(hass?.states||{}).filter(id=>/^(light|climate|weather|sensor)\./.test(id)).sort();
    const key=ids.join('|');
    const change=this.key!==key || this.data?.connection!==hass?.connection || this.data?.user?.id!==hass?.user?.id;
    this.data=hass;this.ids=ids;this.key=key;
    if (change) this.render();
    else this.photo?.sync(hass,this.cfg?.photo);
  }
  connectedCallback() { this.render(); }
  disconnectedCallback() { this.photo?.clear(); }
  patch(changes,redraw=false) {
    const next={...this.cfg,...changes};
    for (const k of Object.keys(changes)) if (changes[k]==null||changes[k]==='') delete next[k];
    validate(next);
    this.cfg=next;
    this.dispatchEvent(new CustomEvent('config-changed',{bubbles:true,composed:true,detail:{config:next}}));
    if (redraw) this.render();
  }
  choices(domain,key) {
    const result=[['',domain==='light'?'Select a light':'None']];
    for (const id of this.ids.filter(id=>validId(id,domain))) {
      const attrs=this.data.states[id].attributes||{};
      if (key==='vehicle' && attrs.unit_of_measurement!=='%') continue;
      const name=caption(attrs.friendly_name);
      result.push([id,name?name+' · '+id:id]);
    }
    const chosen=this.cfg[key];
    if (chosen && !result.some(([id])=>id===chosen)) result.push([chosen,'Unavailable · '+chosen]);
    return result;
  }
  render() {
    if (!this.isConnected || !this.cfg || !this.data) return;
    this.photo?.clear();
    const root=this.shadowRoot, cfg=this.cfg, grid=el('div','grid');
    root.replaceChildren(el('style',null,editorStyles),grid);
    const name=el('input'); name.value=caption(cfg.title);name.maxLength=70;
    name.onchange=()=>this.patch({title:name.value.trim()});
    field(grid,'House name',name);
    const controls=el('input');controls.type='checkbox';controls.checked=cfg.controls===true;
    controls.onchange=()=>this.patch({controls:controls.checked});
    field(grid,'Open native HA device controls',controls);
    const intelligent=el('input');intelligent.type='checkbox';intelligent.checked=cfg.insights===true;
    intelligent.onchange=()=>this.patch({insights:intelligent.checked},true);
    field(grid,'Show highlights and live details',intelligent);
    if(cfg.insights){
      for(const [key,label,domain] of extraFields){
        const sel=picker(this.choices(domain,key),cfg[key]);
        sel.onchange=()=>this.patch({[key]:sel.value});field(grid,label,sel);
      }
    }
    const file=el('input');file.placeholder='front.jpg';file.value=cfg.photo||'';
    file.onchange=()=>{
      const value=file.value.trim();
      file.setCustomValidity(value&&!validPhoto(value)?'Use a simple filename such as front.jpg':'');
      if (file.reportValidity()) {
        this.patch({photo:value}); this.photo.sync(this.data,value);
      }
    };
    field(grid,'My media filename',file);
    const dayFile=el('input');dayFile.value=cfg.day_photo||'';dayFile.placeholder='Optional · daylight.jpg';
    dayFile.onchange=()=>{
      const value=dayFile.value.trim();
      dayFile.setCustomValidity(value&&!validPhoto(value)?'Use a simple filename such as daylight.jpg':'');
      if (dayFile.reportValidity()) this.patch({day_photo:value});
    };
    field(grid,'Daylight version in My media',dayFile);
    const facing=el('input'); facing.type='number';facing.min='0';facing.max='359';facing.value=cfg.facing??'';
    facing.placeholder='Optional · 180';
    facing.onchange=()=>{if(facing.reportValidity())this.patch({facing:facing.value===''?null:Number(facing.value)});};
    field(grid,'Front door bearing (0° north)',facing);
    for (const [key,label,domain] of fields) {
      const sel=picker(this.choices(domain,key),cfg[key]);
      sel.onchange=()=>this.patch({[key]:sel.value}); field(grid,label,sel);
    }
    const chargePicker=picker(this.choices('sensor','charging'),cfg.charging);
    chargePicker.onchange=()=>this.patch({charging:chargePicker.value});
    field(grid,'Vehicle charging status',chargePicker);
    for (const [key,label] of [['first_label','First zone name'],['second_label','Second zone name'],
      ['vehicle_label','Vehicle name'],['vehicle_photo','Vehicle image in My media']]) {
      const input=el('input');input.value=cfg[key]||'';input.placeholder='Optional';
      input.onchange=()=>{
        const value=input.value.trim();
        input.setCustomValidity(key==='vehicle_photo'&&value&&!validPhoto(value)?'Use a filename such as car.png':'');
        if (input.reportValidity()) this.patch({[key]:value});
      };
      field(grid,label,input);
    }
    root.append(el('p',null,'Use a 16:9 photo in My media. Photos stay on this Home Assistant. Verify the alignment if you change the image.'));
    const mode=picker([['light','Light'],['roof','Roof'],['ledge','Ledge'],['paving','Paving'],['ground','Ground']],this.tool||'light');
    const light=picker(this.choices('light'),this.light);
    const row=el('div','row');field(row,'Mark on photo',mode);
    if (mode.value==='light') field(row,'Window light',light);
    mode.onchange=()=>{this.tool=mode.value;this.draft=[];this.render();};
    light.onchange=()=>{this.light=light.value;};
    root.append(row);
    const hint=el('p');hint.setAttribute('aria-live','polite');
    const scene=action(''), img=el('img'), status=el('span','photo-status'), canvas=el('canvas');
    scene.className='scene';scene.setAttribute('aria-label','Place marker on image');
    img.alt='';img.hidden=true;
    this.photo=new LocalPicture(img,status);
    this.photo.sync(this.data,cfg.photo);
    const points=cfg.points||[], patches=cfg.surfaces||[];
    scene.append(el('div','scenery'),img,canvas,status);
    root.append(hint,scene);
    points.forEach(({x,y},i)=>placePin(scene,x,y,i+1,'on'));
    canvas.width=W;canvas.height=H;
    const ctx=canvas.getContext('2d');
    for (const {points} of patches) {
      ctx.fillStyle='#7cdcff55';ctx.lineWidth=4;ctx.strokeStyle='#d0edff';
      ctx.beginPath(); for(const [x,y] of points) ctx.lineTo(x*W/100,y*H/100);
      ctx.closePath();ctx.fill();ctx.stroke();
    }
    const guide=()=>{
      hint.textContent=mode.value==='light'?'Select a light and tap its window to add or move it.':
        'Tap the '+['back left','back right','front right','front left'][this.draft.length]+' corner of the exposed surface ('+(this.draft.length+1)+'/4).';
    };
    guide();
    for (const [x,y] of this.draft) placePin(scene,x,y,'+','off');
    scene.onclick=e=>{
      const r=scene.getBoundingClientRect();
      const at=(v,size)=>Math.max(0,Math.min(100,Math.round(v/size*10000)/100));
      const x=e.detail?at(e.clientX-r.left,r.width):50,y=e.detail?at(e.clientY-r.top,r.height):50;
      if (mode.value==='light') {
        const entity=light.value;
        if (!entity) {hint.textContent='Select a light first.';return;}
        const next=points.slice(), i=next.findIndex(p=>p.entity===entity);
        if (i<0 && next.length>=LIMIT) {hint.textContent='Remove a marker first.';return;}
        next[i<0?next.length:i]={entity,x,y};
        this.patch({points:next},true);
      } else {
        if (patches.length>=32) {hint.textContent='Remove a surface first.';return;}
        this.draft.push([x,y]);
        if (this.draft.length===4) {
          const quad=this.draft; this.draft=[];
          this.patch({surfaces:[...patches,{kind:mode.value,points:quad}]},true);
        } else this.render();
      }
    };
    if (this.draft.length) root.append(action('Cancel outline',()=>{this.draft=[];this.render();}));
    for (const [key,list] of [['points',points],['surfaces',patches]]) list.forEach((item,i)=>{
      const row=el('div','row');
      row.append(el('span',null,(i+1)+' · '+(item.entity||item.kind)),action('Remove',()=>this.patch({[key]:list.filter((_,j)=>j!==i)},true)));
      root.append(row);
    });
  }
}

if (!customElements.get(TYPE)) {
  customElements.define(TYPE+'-editor',HouseViewEditor);
  customElements.define(TYPE,HouseView);
  window.customCards=window.customCards||[];
  window.customCards.push({type:TYPE,name:'House View',description:'House weather, optional floor plans, device panels and conversation.'});
}
