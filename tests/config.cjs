const assert=require('node:assert/strict');
const {makeCard}=require('../site/card.js');
const valid={title:'Example: "Front" #1',photo:'example.png',weather:'weather.sky',facing:'0'};
const card=makeCard({...valid,controls:true,unknown:'token',first:'climate.main',vehicle:'sensor.ev'});
assert.equal(card.yaml,'type: custom:house-view\ncontrols: false\ntitle: "Example: \\"Front\\" #1"\nphoto: "example.png"\nfacing: 0\nweather: "weather.sky"\nfirst: "climate.main"\nvehicle: "sensor.ev"\n');
for(const [key,v] of Object.entries({
 photo:'../front.png',day_photo:'http://bad',title:'one\ncontrols: true',weather:'climate.down',
 facing:'360',first:'sensor.one',second:12,system:'sensor.a: 123',vehicle:'sensor.',gpu:'sensor.a$b',vehicle_photo:'front.svg'
})){
 const r=makeCard({...valid,[key]:v});assert.equal(r.yaml,null);assert.ok(r.errors[key],key);
}
assert.ok(makeCard({...valid,first:'climate.down',second:'climate.down'}).errors.second);
assert.ok(makeCard({...valid,charging:'sensor.x'}).errors.vehicle);
assert.ok(makeCard({...valid,photo:'FRONT_LEFT.JPG',facing:'359'}).yaml);
assert.ok(makeCard({}).errors.title);
assert.ok(makeCard({...valid,title:'x'.repeat(70)}).yaml);
assert.ok(makeCard({...valid,title:'x'.repeat(71)}).errors.title);
assert.ok(makeCard({...valid,title:'x'+String.fromCodePoint(0x202e)}).errors.title);
assert.ok(makeCard({...valid,vehicle:'sensor.car',charging:'sensor.car'}).errors.charging);
console.log('PASS wizard field rules, escaping and allowlist');
