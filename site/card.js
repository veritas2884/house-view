// Only these fields can appear in a generated read-only card. Never take raw YAML.
const photoName = /^[a-zA-Z0-9][a-zA-Z0-9_-]{0,79}\.(?:jpe?g|webp|png)$/i;
const file = s => photoName.test(s) || 'Enter a JPEG, PNG or WebP filename without a path or spaces.';
const entity = domain => s => new RegExp('^'+domain+'\\.[a-z0-9]+(?:_[a-z0-9]+)*$').test(s) || 'Use an entity ID such as '+domain+'.example.';
const fields = [
  ['title', s => (s.length <= 70 && !/[\p{Cc}\p{Cs}\p{Bidi_Control}\u2028\u2029\uFEFF]/u.test(s)) || 'Use a single line of up to 70 characters.', true],
  ['photo', file, true], ['day_photo', file],
  ['facing', s => (/^(0|[1-9]\d{0,2})$/.test(s) && Number(s)<360) || 'Enter a whole number from 0 to 359.'],
  ['weather', entity('weather'), true], ['first',entity('climate')], ['second',entity('climate')],
  ['vehicle',entity('sensor')], ['charging',entity('sensor')], ['vehicle_photo',file],
  ['system',entity('sensor')], ['gpu',entity('sensor')]
];
function makeCard(data) {
  const errors = {}, clean = {};
  const lines = ['type: custom:house-view','controls: false'];
  for (const [key,check,required] of fields) {
    const raw=Object.hasOwn(data,key)?data[key]:'';
    if(typeof raw !== 'string'){errors[key]='Use plain text.';continue;}
    const value=raw.trim();
    if(!value){if(required) errors[key]='Required to create the card.';continue;}
    const valid=check(value);
    if(valid!==true){errors[key]=valid;continue;}
    clean[key]=value;
    lines.push(key+': '+(key==='facing'?value:JSON.stringify(value)));
  }
  if(clean.second && clean.first===clean.second) errors.second='Choose a different thermostat or leave this empty.';
  if(clean.charging && clean.vehicle===clean.charging) errors.charging='Use the status sensor, separate from the battery percentage.';
  if(!clean.vehicle && !errors.vehicle && (clean.charging||clean.vehicle_photo)) errors.vehicle='Add the battery sensor for this vehicle.';
  return {errors,yaml:Object.keys(errors).length?null:lines.join('\n')+'\n'};
}
if(typeof module !== 'undefined') module.exports={makeCard};
