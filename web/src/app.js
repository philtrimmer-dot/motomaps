import L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import 'mapbox-gl/dist/mapbox-gl.css';
import mapboxgl from 'mapbox-gl';
import './styles.css';
import { hav, havA, spurLen, backFrom } from './core/geo.js';
import { decode, packLine } from './core/polyline.js';
import { trackStats } from './core/track.js';
import { fmtDist, fmtTime, esc, fmtLL } from './core/format.js';
import { HWY } from './core/highways.js';
import { dayRanges, daySplit } from './core/days.js';
import { initCloud } from './cloud.js';

// a clean copy of this page as it loaded, for 'make a copy to share'
const PAGE_HTML='<!DOCTYPE html>\n'+document.documentElement.outerHTML;
const OSRM='https://router.project-osrm.org/route/v1/driving/';
const VAL='https://valhalla1.openstreetmap.de/';
const NOM='https://nominatim.openstreetmap.org/';
const $=id=>document.getElementById(id);
const store={get(k,d){try{return JSON.parse(localStorage.getItem(k))??d}catch{return d}},set(k,v){try{localStorage.setItem(k,JSON.stringify(v))}catch{}}};

let wps=[]; // {lat,lng,name}
let routeCoords=[]; let routeLegs=null; let routeInfo=null; let reqId=0;
let mode=store.get('mm.mode','fast');if(mode==='twisty')mode='nohwy'; document.querySelector(`input[name=mode][value=${mode}]`).checked=true;

// ---------- map ----------
const map=L.map('map',{zoomControl:true}).setView([-41.2,174.0],5);
map.attributionControl.setPrefix(false); // the map makers' credits stay; the Leaflet credit is optional
// Base maps come from Mapbox only. Until a Mapbox token is added, a plain street map stands in (it is not in the menu).
const layers={};
const fallbackBase=L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}',{maxZoom:19,attribution:'Tiles © Esri, HERE, Garmin, © OpenStreetMap contributors'});
let current=fallbackBase;current.addTo(map);
const overlays={};
// NZTA live road information (the data behind the NZTA Journey Planner), from its public ArcGIS service
const NZTA='https://services.arcgis.com/CXBb7LAjgIIdcsPt/ArcGIS/rest/services/NZTA_Highway_Information/FeatureServer/';
const impactColour=i=>/closed/i.test(i)?'#d7191c':/delay/i.test(i)?'#f28c18':/restrict/i.test(i)?'#8e44ad':'#e6c200';
const nzDate=v=>{if(!v)return'';const d=typeof v==='number'?new Date(v):null;return d&&!isNaN(d)?d.toLocaleString('en-NZ',{dateStyle:'medium',timeStyle:'short'}):String(v)};
function nzPopup(p){
  const row=(k,v)=>v?`<p><small>${k}</small><br>${esc(v)}</p>`:'';
  return `<div class="nz"><b style="color:${impactColour(p.impact)}">${esc(p.impact||'')}: ${esc(p.eventType||'')}</b>`+
    row('Where',p.locationArea||p.directLineDistance1)+row('What',p.eventDescription)+row('Restrictions',p.restrictions)+
    row('Detour',p.alternativeRoute)+row('Expected to clear',p.expectedResolution||nzDate(p.endDate))+row('Comments',p.eventComments)+'</div>';
}
const nztaLayer=L.layerGroup();let nztaEvents=[],nztaLoaded=0;
async function loadNzta(){
  if(Date.now()-nztaLoaded<5*60e3)return; // refresh at most every 5 minutes
  try{
    const get=id=>fetch(`${NZTA}${id}/query?where=status%3D%27Active%27&outFields=*&outSR=4326&f=geojson`).then(r=>r.json());
    const [pts,areas]=await Promise.all([get(0),get(1)]);
    nztaLayer.clearLayers();nztaEvents=[];
    L.geoJSON(areas,{style:f=>({color:impactColour(f.properties.impact),weight:6,opacity:.85,dashArray:'8 6'}),
      onEachFeature:(f,l)=>l.bindPopup(nzPopup(f.properties))}).addTo(nztaLayer);
    L.geoJSON(pts,{pointToLayer:(f,ll)=>L.circleMarker(ll,{radius:8,color:'#fff',weight:2,fillColor:impactColour(f.properties.impact),fillOpacity:1}),
      onEachFeature:(f,l)=>l.bindPopup(nzPopup(f.properties))}).addTo(nztaLayer);
    const collect=fc=>fc.features.forEach(f=>{const g=f.geometry;if(!g)return;
      const cs=g.type==='Point'?[g.coordinates]:g.type==='LineString'?g.coordinates:g.type==='MultiLineString'?g.coordinates.flat():[];
      nztaEvents.push({p:f.properties,pts:cs.map(c=>({lat:c[1],lng:c[0]}))})});
    collect(pts);collect(areas);
    nztaLoaded=Date.now();checkNzta();
  }catch{msg('NZTA road information could not be loaded right now.')}
}
// warn about NZTA events within about 300 m of the planned route
function checkNzta(){
  const box=$('nztaHits');if(!box)return;
  if(!map.hasLayer(nztaLayer)||!routeCoords.length){box.innerHTML='';return}
  const step=Math.max(1,Math.floor(routeCoords.length/1500)),rc=routeCoords.filter((c,i)=>i%step===0).map(c=>({lat:c[0],lng:c[1]}));
  const hits=nztaEvents.filter(e=>e.pts.some(q=>rc.some(c=>Math.abs(c.lat-q.lat)<0.01&&Math.abs(c.lng-q.lng)<0.013&&hav(c,q)<300)));
  box.innerHTML=hits.length?`<b>${hits.length} NZTA ${hits.length>1?'notices':'notice'} on your route</b>`+hits.map(h=>`<div style="border-left:4px solid ${impactColour(h.p.impact)};padding-left:8px;margin-top:6px">${esc(h.p.impact||'')}: ${esc(h.p.locationArea||h.p.directLineDistance1||'')}<br><small>${esc(h.p.eventDescription||'')}</small></div>`).join(''):'No NZTA notices on your route right now.';
}
overlays['NZTA road information']=nztaLayer;
const layerCtl=L.control.layers(layers,overlays,{position:'topright'}).addTo(map);
map.on('overlayadd',e=>{if(e.layer===nztaLayer){$('nzta').checked=true;store.set('mm.nzta',true);loadNzta();checkNzta()}});
map.on('overlayremove',e=>{if(e.layer===nztaLayer){$('nzta').checked=false;store.set('mm.nzta',false);checkNzta()}});
{const g=$('gravel');const v=store.get('mm.gravel',null);if(v!==null)g.checked=v;
  g.addEventListener('change',()=>{store.set('mm.gravel',g.checked);route()})}
$('nzta').addEventListener('change',e=>{e.target.checked?nztaLayer.addTo(map):map.removeLayer(nztaLayer)});
if(store.get('mm.nzta',false))setTimeout(()=>nztaLayer.addTo(map),0);

// ---------- fuel stations (OpenStreetMap via Overpass, free, no key) ----------
const fuelLayer=L.layerGroup(),fuelSeen=new Set(),fuelDone=new Set();let fuelTimer;
const FUELS={'fuel:octane_91':'91','fuel:octane_95':'95','fuel:octane_98':'98','fuel:octane_100':'100','fuel:diesel':'Diesel','fuel:lpg':'LPG','fuel:e10':'E10'};
const fuelIcon=L.divIcon({className:'fuelpin',html:'⛽',iconSize:[22,22],iconAnchor:[11,11]});
window.mmAddFuel=(lat,lng,name)=>{map.closePopup();addPoint(lat,lng,name);msg(`Added ${name} as a via point.`)};
// Clicking a fuel station: details plus "Make this a fuel stop", which adds it to the trip as a fuel stop
// (or marks the stop that's already there).
function fuelMenu(e){
  const t=e.tags||{},lat=e.lat??e.center?.lat,lng=e.lon??e.center?.lon;
  const name=t.name||t.brand||'Fuel station';
  const fuels=Object.entries(FUELS).filter(([k])=>t[k]==='yes').map(([,v])=>v).join(', ');
  const sub=[t.brand&&t.brand!==name?t.brand:'',fuels?'Fuel: '+fuels:'',t.opening_hours?'Hours: '+t.opening_hours:''].filter(Boolean).join(' · ');
  const k=wps.findIndex(w=>hav(w,{lat,lng})<60);
  return popMenu(name,sub,[
    k>0&&k<wps.length-1?{icon:'⛽',label:wps[k].fuel?'Not a fuel stop':'Make this a fuel stop',run:()=>toggleFuel(k)}
      :{icon:'⛽',label:'Make this a fuel stop',run:()=>{addPoint(lat,lng,name,{fuel:true});msg(`Added ${name} as a fuel stop.`)}}]);
}
// public Overpass servers get busy, so try a second one before giving up
// free OpenStreetMap data servers (Overpass). The one that answered last time is tried first.
const OVP=['https://maps.mail.ru/osm/tools/overpass/api/interpreter','https://overpass-api.de/api/interpreter','https://overpass.private.coffee/api/interpreter','https://overpass.kumi.systems/api/interpreter'];
async function overpass(q){
  const best=store.get('mm.ovp',null),list=best&&OVP.includes(best)?[best,...OVP.filter(u=>u!==best)]:OVP;
  for(const u of list){
    const ctl=new AbortController(),tm=setTimeout(()=>ctl.abort(),30000);
    try{const r=await fetch(u,{method:'POST',body:new URLSearchParams({data:q}),signal:ctl.signal});clearTimeout(tm);
      if(r.ok&&/json/.test(r.headers.get('content-type')||'')){const j=await r.json();store.set('mm.ovp',u);return j}}catch{}
    clearTimeout(tm);
  }
  throw new Error('busy');
}
// Fuel stations are kept on this computer in 0.25° squares, so areas you've seen before show instantly.
const FUEL_DAYS=30; // refresh a stored square after this many days
function drawFuel(list){
  list.forEach(e=>{const id=e.type+e.id;if(fuelSeen.has(id))return;fuelSeen.add(id);
    const lat=e.lat??e.center?.lat,lng=e.lon??e.center?.lon;if(lat==null)return;
    L.marker([lat,lng],{icon:fuelIcon,title:e.tags?.name||e.tags?.brand||'Fuel'}).bindPopup(()=>fuelMenu(e),{className:'mm-pop',closeButton:false,minWidth:200}).addTo(fuelLayer)});
}
let fuelFileP=null;
function fuelFile(){
  if(!fuelFileP){const base=location.pathname.includes('/test/')?'../':'./';
    fuelFileP=fetch(base+'data/fuel-nz.json').then(r=>r.ok?r.json():null).then(j=>j?.stations?.length?j.stations:null).catch(()=>null)}
  return fuelFileP;
}
async function loadFuel(){
  if(!map.hasLayer(fuelLayer))return;
  const fh=$('fuelHint');
  if(map.getZoom()<9){fh.textContent='Zoom in closer to see fuel stations.';return}
  // First choice: the all-NZ fuel file that GitHub refreshes every week (instant, no busy servers).
  const all=await fuelFile();
  if(all){const pb=map.getBounds().pad(0.3);drawFuel(all.filter(e=>pb.contains([e.lat,e.lon])));fh.textContent='';return}
  const b=map.getBounds(),g=0.25,r=v=>Math.floor(v/g)*g,fresh=Date.now()-FUEL_DAYS*864e5;
  const cells=[];for(let la=r(b.getSouth());la<b.getNorth();la+=g)for(let lo=r(b.getWest());lo<b.getEast();lo+=g)cells.push(`${la.toFixed(2)},${lo.toFixed(2)}`);
  const todo=[];
  for(const c of cells){if(fuelDone.has(c))continue;const v=await idb.get('fuel:'+c);
    if(v&&v.t>fresh){fuelDone.add(c);drawFuel(v.e)}else todo.push(c)}
  if(!todo.length){fh.textContent='';return}
  fh.textContent='Loading fuel stations…';todo.forEach(c=>fuelDone.add(c));
  const ll=todo.map(c=>c.split(',').map(Number)),S=Math.min(...ll.map(x=>x[0])),W=Math.min(...ll.map(x=>x[1])),N=Math.max(...ll.map(x=>x[0]))+g,E=Math.max(...ll.map(x=>x[1]))+g;
  const q=`[out:json][timeout:25];nwr["amenity"="fuel"](${S},${W},${N},${E});out center 800;`;
  try{
    const j=await overpass(q);
    const els=(j.elements||[]).map(e=>({type:e.type,id:e.id,lat:e.lat??e.center?.lat,lon:e.lon??e.center?.lon,tags:e.tags||{}})).filter(e=>e.lat!=null);
    drawFuel(els);
    const t=Date.now(),buckets=new Map(todo.map(c=>[c,[]]));
    els.forEach(e=>{const k=`${r(e.lat).toFixed(2)},${r(e.lon).toFixed(2)}`;if(buckets.has(k))buckets.get(k).push(e)});
    for(const [k,e] of buckets)await idb.set('fuel:'+k,{t,e});
    fh.textContent='';
  }catch{todo.forEach(c=>fuelDone.delete(c));fh.textContent='The fuel station servers are busy right now. Move the map a little to try again.'}
}
// ---------- gravel roads (OpenStreetMap surface tags) ----------
const gravLayer=L.layerGroup(),gravSeen=new Set(),gravDone=new Set();let gravTimer;
const GSURF='gravel|unpaved|compacted|fine_gravel|dirt|ground|pebblestone|earth|mud|sand|rock';
// small IndexedDB store: map data that rarely changes is kept on this computer
const idb=(()=>{let dbp;
  const open=()=>dbp||(dbp=new Promise((res,rej)=>{const r=indexedDB.open('motomaps',1);
    r.onupgradeneeded=()=>r.result.createObjectStore('cache');r.onsuccess=()=>res(r.result);r.onerror=()=>rej(r.error)}));
  return {
    async get(k){try{const db=await open();return await new Promise(res=>{const q=db.transaction('cache').objectStore('cache').get(k);q.onsuccess=()=>res(q.result);q.onerror=()=>res(undefined)})}catch{return undefined}},
    async set(k,v){try{const db=await open();db.transaction('cache','readwrite').objectStore('cache').put(v,k)}catch{}}
  }})();
const GRAV_DAYS=60; // refresh a cached area after this many days
function drawGravel(list){
  list.forEach(w=>{if(gravSeen.has(w.id))return;gravSeen.add(w.id);
    const track=w.h==='track';
    L.polyline(w.g,track?{color:'#a0522d',weight:3,opacity:.75,dashArray:'4 6'}:{color:'#d2691e',weight:4,opacity:.8})
      .bindTooltip(`${esc(w.n||(track?'Track':'Unnamed road'))}: ${esc(w.s)}${track&&w.tt?' ('+esc(w.tt)+')':''}`,{sticky:true}).addTo(gravLayer)});
}
async function loadGravel(){
  if(!map.hasLayer(gravLayer))return;
  const gh=$('gravHint');
  if(map.getZoom()<10){gh.textContent='Zoom in closer to see gravel roads.';return}
  const b=map.getBounds(),g=0.2,r=v=>Math.floor(v/g)*g;
  let cells=[];for(let la=r(b.getSouth());la<b.getNorth();la+=g)for(let lo=r(b.getWest());lo<b.getEast();lo+=g){const k=la.toFixed(1)+','+lo.toFixed(1);if(!gravDone.has(k))cells.push([la,lo,k])}
  if(!cells.length){gh.textContent='';return}
  // areas already saved on this computer draw straight away
  const fresh=Date.now()-GRAV_DAYS*864e5,missing=[];
  for(const c of cells){const v=await idb.get('grav:'+c[2]);
    if(v&&v.t>fresh){gravDone.add(c[2]);drawGravel(v.w)}else missing.push(c)}
  if(!missing.length){if(!gravBg.run)gh.textContent='';return}
  if(gravBg.run){showBg();return} // the background download fetches this view next
  if(missing.length>12){gh.textContent='Zoom in a little more to load gravel roads here.';return}
  gh.textContent='Loading gravel roads… (only the first time for this area)';
  const S=Math.min(...missing.map(c=>c[0])),W=Math.min(...missing.map(c=>c[1])),N=Math.max(...missing.map(c=>c[0]))+g,E=Math.max(...missing.map(c=>c[1]))+g;
  missing.forEach(c=>gravDone.add(c[2]));
  const q=`[out:json][timeout:25];way["highway"~"^(trunk|primary|secondary|tertiary|unclassified|residential|track|road)$"]["surface"~"^(${GSURF})$"]["name"](${S},${W},${N},${E});out geom;`;
  try{
    const j=await overpass(q);
    const ways=(j.elements||[]).filter(e=>e.geometry).map(e=>{const t=e.tags||{};
      return {id:e.id,n:t.name,s:t.surface,h:t.highway,tt:t.tracktype,g:e.geometry.map(p=>[+p.lat.toFixed(5),+p.lon.toFixed(5)])}});
    drawGravel(ways);
    // save each area with the roads that pass through it
    const buckets=new Map(missing.map(c=>[c[2],[]]));
    ways.forEach(w=>{const ks=new Set(w.g.map(([la,lo])=>r(la).toFixed(1)+','+r(lo).toFixed(1)));ks.forEach(k=>buckets.has(k)&&buckets.get(k).push(w))});
    const t=Date.now();buckets.forEach((w,k)=>idb.set('grav:'+k,{t,w}));
    gh.textContent='';
  }catch{missing.forEach(c=>gravDone.delete(c[2]));gh.textContent='The map data servers are busy right now. Move the map a little to try again.'}
}
// ---------- background download of every NZ gravel road, one 1° block at a time, nearest the map first ----------
const gravBg={run:false,done:0,total:0};
function showBg(){if(map.hasLayer(gravLayer)&&gravBg.run)$('gravHint').textContent=`Downloading NZ gravel roads in the background: ${gravBg.done} of ${gravBg.total} areas saved. You can keep planning.`}
async function gravBackground(){
  if(gravBg.run)return;gravBg.run=true;
  const g=0.2,r=v=>Math.floor(v/g+1e-9)*g,fresh=Date.now()-GRAV_DAYS*864e5,todo=[];
  for(let la=-48;la<-34;la++)for(let lo=166;lo<179;lo++)todo.push([la,lo]);
  gravBg.total=todo.length;gravBg.done=0;
  const left=[];for(const b of todo){const v=await idb.get('gblk:'+b);if(v&&v.t>fresh)gravBg.done++;else left.push(b)}
  let fails=0;
  while(left.length&&map.hasLayer(gravLayer)){
    const c=map.getCenter();left.sort((a,b)=>Math.hypot(a[0]+.5-c.lat,a[1]+.5-c.lng)-Math.hypot(b[0]+.5-c.lat,b[1]+.5-c.lng));
    const [la,lo]=left[0];showBg();
    const q=`[out:json][timeout:90];way["highway"~"^(trunk|primary|secondary|tertiary|unclassified|residential|track|road)$"]["surface"~"^(${GSURF})$"]["name"](${la},${lo},${la+1},${lo+1});out geom;`;
    try{
      const j=await overpass(q);fails=0;
      const ways=(j.elements||[]).filter(e=>e.geometry).map(e=>{const t=e.tags||{};
        return {id:e.id,n:t.name,s:t.surface,h:t.highway,tt:t.tracktype,g:e.geometry.map(p=>[+p.lat.toFixed(5),+p.lon.toFixed(5)])}});
      const buckets=new Map();
      for(let i=0;i<5;i++)for(let k=0;k<5;k++)buckets.set((la+i*g).toFixed(1)+','+(lo+k*g).toFixed(1),[]);
      ways.forEach(w=>{const ks=new Set(w.g.map(([a,b])=>r(a).toFixed(1)+','+r(b).toFixed(1)));ks.forEach(k=>buckets.has(k)&&buckets.get(k).push(w))});
      const t=Date.now();for(const [k,w] of buckets)await idb.set('grav:'+k,{t,w});
      await idb.set('gblk:'+[la,lo],{t});left.shift();gravBg.done++;
      loadGravel();
      await new Promise(z=>setTimeout(z,1500)); // be gentle with the free servers
    }catch{
      if(++fails>=3){$('gravHint').textContent='The map data servers are busy. MotoMaps will carry on downloading gravel roads the next time you open it.';break}
      await new Promise(z=>setTimeout(z,30000));
    }
  }
  gravBg.run=false;
  if(!left.length&&map.hasLayer(gravLayer)){$('gravHint').textContent='All NZ gravel roads are saved on this computer.';setTimeout(()=>{if(!gravBg.run)$('gravHint').textContent=''},8000)}
  loadGravel();
}
overlays['Gravel roads (OpenStreetMap)']=gravLayer;layerCtl.addOverlay(gravLayer,'Gravel roads (OpenStreetMap)');
map.on('moveend',()=>{clearTimeout(gravTimer);gravTimer=setTimeout(loadGravel,700)});
map.on('overlayadd',e=>{if(e.layer===gravLayer){$('grav').checked=true;store.set('mm.grav',true);loadGravel();setTimeout(gravBackground,1500)}});
map.on('overlayremove',e=>{if(e.layer===gravLayer){$('grav').checked=false;store.set('mm.grav',false);$('gravHint').textContent=''}});
$('grav').addEventListener('change',e=>{e.target.checked?gravLayer.addTo(map):map.removeLayer(gravLayer)});
if(store.get('mm.grav',false))setTimeout(()=>gravLayer.addTo(map),0);

overlays['Fuel stations']=fuelLayer;layerCtl.addOverlay(fuelLayer,'Fuel stations');
map.on('moveend',()=>{clearTimeout(fuelTimer);fuelTimer=setTimeout(loadFuel,600)});
map.on('overlayadd',e=>{if(e.layer===fuelLayer){$('fuel').checked=true;store.set('mm.fuel',true);loadFuel()}});
map.on('overlayremove',e=>{if(e.layer===fuelLayer){$('fuel').checked=false;store.set('mm.fuel',false);$('fuelHint').textContent=''}});
$('fuel').addEventListener('change',e=>{e.target.checked?fuelLayer.addTo(map):map.removeLayer(fuelLayer)});
if(store.get('mm.fuel',false))setTimeout(()=>fuelLayer.addTo(map),0);

L.control.scale({imperial:false,metric:true}).addTo(map);

// ---------- Mapbox (needs the person's own public token) ----------
let mbLayers=null;
const MBATTR='© <a href="https://www.mapbox.com/about/maps/">Mapbox</a> © <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> <a href="https://www.mapbox.com/map-feedback/">Improve this map</a>';
function mbTiles(stylePath,tok){
  return L.tileLayer(`https://api.mapbox.com/styles/v1/${stylePath}/tiles/512/{z}/{x}/{y}@2x?access_token=${encodeURIComponent(tok)}`,
    {tileSize:512,zoomOffset:-1,maxZoom:20,attribution:MBATTR,
     // send the page address with each tile request, so a token restricted to the MotoMaps web address is accepted
     referrerPolicy:'no-referrer-when-downgrade'});
}
// Mapbox maps are drawn twice from the same style: the map itself under your route, and just its
// labels (town names, road names and numbers) in a layer above the route, so the red line never hides them.
// Suburb names (Nawton, Claudelands…) a little smaller and darker
function smallSuburbs(g){
  if(!g.getLayer('settlement-subdivision-label'))return;
  const sz=g.getLayoutProperty('settlement-subdivision-label','text-size');
  // zoom-based sizes must keep "interpolate" on the outside, so shrink each stop's value instead
  const k=v=>typeof v==='number'?+(v*0.85).toFixed(2):['*',0.85,v];
  const shrink=e=>!Array.isArray(e)?k(e):e[0]==='interpolate'?[...e.slice(0,3),...e.slice(3).map((v,i)=>i%2?k(v):v)]
    :e[0]==='step'?[e[0],e[1],k(e[2]),...e.slice(3).map((v,i)=>i%2?k(v):v)]:k(e);
  if(sz!==undefined)g.setLayoutProperty('settlement-subdivision-label','text-size',shrink(sz));
  g.setPaintProperty('settlement-subdivision-label','text-color','hsl(220, 30%, 0%)'); // black, like town names
  // a soft green land colour so the white roads stand out
  const green='hsl(95, 32%, 85%)';
  if(g.getLayer('land'))g.setPaintProperty('land','background-color',green);
  if(g.getLayer('land-structure-polygon'))g.setPaintProperty('land-structure-polygon','fill-color',green);
}
// One Mapbox map, with the route drawn inside it just under the names (like Google Maps).
// The Leaflet route lines stay for dragging and as the fallback, but go see-through while Mapbox draws the route.
let glMap=null;
const ROUTE_SRC='mm-route';
function routeGeo(c=routeCoords){return{type:'Feature',properties:{},geometry:{type:'LineString',coordinates:c.map(p=>[p[1],p[0]])}}}
function glRouteShow(on){casing.setStyle({opacity:on?0:.9});line.setStyle({opacity:on?0:1})}
function glRouteSync(c){if(glMap&&glMap.getSource(ROUTE_SRC))glMap.getSource(ROUTE_SRC).setData(routeGeo(c))}
// A Mapbox map kept in step with the Leaflet map. It sits behind Leaflet's panes, so markers, the drag line
// and overlays still work as before. Zooms are eased alongside Leaflet's own animation.
const GLMap=L.Layer.extend({
  initialize(o){this.o=o;L.setOptions(this,{attribution:o.attribution})},
  onAdd(m){
    this._c=L.DomUtil.create('div','mm-gl');m.getContainer().prepend(this._c);
    const c=m.getCenter();
    this._g=new mapboxgl.Map({container:this._c,style:this.o.style,accessToken:this.o.accessToken,interactive:false,attributionControl:false,
      projection:'mercator',center:[c.lng,c.lat],zoom:m.getZoom()-1,fadeDuration:150,
      // Browsers kept old "refused" answers for some tiles, so tile addresses get a small marker to make them fresh.
      transformRequest:(url,type)=>!url.startsWith('https://api.mapbox.com/')?{url}:
        // Send the full page address so the token's web-address rule always recognises MotoMaps
        {url:type==='Tile'?url+(url.includes('?')?'&':'?')+'mm=3':url,referrerPolicy:'no-referrer-when-downgrade'}});
    window.__mmgl=this._g; // handy for checking the map from the browser console
  },
  onRemove(){this._g.remove();this._c.remove()},
  getMapboxMap(){return this._g},
  getEvents(){return{move:this._sync,zoomend:this._sync,viewreset:this._sync,zoomanim:this._anim,resize:this._resize}},
  _sync(){const c=this._map.getCenter();this._g.jumpTo({center:[c.lng,c.lat],zoom:this._map.getZoom()-1})},
  _anim(e){this._g.easeTo({center:[e.center.lng,e.center.lat],zoom:e.zoom-1,duration:250,easing:t=>1-Math.pow(1-t,3)})},
  _resize(){this._g.resize();this._sync()}
});
function mbPart(style,tok){
  const l=new GLMap({accessToken:tok,style,attribution:MBATTR});
  l.on('add',()=>{
    const g=l.getMapboxMap();
    const setup=()=>{g.setFog(null);
      if(/streets|outdoors/.test(style))try{smallSuburbs(g)}catch(e){console.warn('suburb label tweak skipped',e)}
      const ls=(g.getStyle().layers||[]).filter(x=>!x.id.startsWith('mm-'));let k=ls.length;while(k>0&&ls[k-1].type==='symbol')k--;const firstLabel=ls[k]?.id; // above every road, below the names
      if(!g.getSource(ROUTE_SRC))g.addSource(ROUTE_SRC,{type:'geojson',data:routeGeo()});
      if(!g.getLayer('mm-route-case'))g.addLayer({id:'mm-route-case',type:'line',source:ROUTE_SRC,layout:{'line-join':'round','line-cap':'round'},paint:{'line-color':'#fff','line-width':9,'line-opacity':.9}},firstLabel);
      if(!g.getLayer('mm-route'))g.addLayer({id:'mm-route',type:'line',source:ROUTE_SRC,layout:{'line-join':'round','line-cap':'round'},paint:{'line-color':'#ff4d3d','line-width':5}},firstLabel);
      glMap=g;glRouteSync();glRouteShow(true)};
    if(g.isStyleLoaded())setup();else g.once('style.load',setup);
    // If the newer maps can't be drawn (token refused, or this browser can't draw them), fall back to the
    // standard picture maps so there is always a map, and say why.
    let drawn=false,why='';
    const fallback=(reason,force)=>{if(mbRaster||(drawn&&!force))return;mbRaster=true;useMapbox(mbArgs[0],mbArgs[1]);if(IS_TEST){$('mbBox').hidden=false;$('mbShow').hidden=true;}
      $('mbmsg').textContent=`Using the standard Mapbox maps (town names may sit under your route), because ${reason}.`};
    g.once('render',()=>{drawn=true;$('mbmsg').textContent='Using Mapbox. Switch styles with the layer button on the map.'});
    g.on('error',e=>{const st=e?.error?.status;why=(st?`Mapbox answered ${st}`:'')+(e?.error?.message?' '+e.error.message:'');
      if((st===401||st===403)&&!drawn&&!e.tile&&!e.sourceId)fallback('Mapbox refused this token for the newer maps. Paste your default public token (starts with pk.) to fix it',true)});
    setTimeout(()=>fallback('the newer maps didn\'t finish loading'+(why?` (${why.trim()})`:'')),15000);
  });
  l.on('remove',()=>{if(glMap===l.getMapboxMap?.())glMap=null;glRouteShow(false)});
  return l;
}
// The single Mapbox map (names above the route) is on everywhere; it falls back to picture tiles if a browser can't draw it.
const USE_GL=true;
let mbRaster=!USE_GL,mbArgs=[];
const mbGL=(style,tok)=>mbRaster?mbTiles(style.replace('mapbox://styles/',''),tok):mbPart(style,tok);
function useMapbox(tok,custom){
  mbArgs=[tok,custom];
  if(mbLayers){Object.values(mbLayers).forEach(l=>{layerCtl.removeLayer(l);map.removeLayer(l)})}
  mbLayers={'Mapbox streets':mbGL('mapbox://styles/mapbox/streets-v12',tok)}; // the default map
  const m=/^mapbox:\/\/styles\/([^/]+\/[^/?#]+)/.exec((custom||'').trim())||/styles\/v1\/([^/]+\/[^/?#]+)/.exec((custom||'').trim());
  if(m)mbLayers['My Mapbox style']=mbGL('mapbox://styles/'+m[1],tok);
  Object.assign(mbLayers,{
    'Mapbox outdoors':mbGL('mapbox://styles/mapbox/outdoors-v12',tok),
    'Mapbox light':mbGL('mapbox://styles/mapbox/light-v11',tok),
    'Mapbox dark':mbGL('mapbox://styles/mapbox/dark-v11',tok),
    'Mapbox satellite':mbGL('mapbox://styles/mapbox/satellite-streets-v12',tok)});
  Object.entries(mbLayers).forEach(([n,l])=>layerCtl.addBaseLayer(l,n));
  map.removeLayer(current);current=Object.values(mbLayers)[0];
  try{current.addTo(map)}catch(e){if(!mbRaster){mbRaster=true;useMapbox(tok,custom);$('mbmsg').textContent='Using the standard Mapbox maps, because this browser can\'t draw the newer ones ('+e.message+').';return}}
  if(!mbRaster)$('mbmsg').textContent='Loading Mapbox…';
  else{let ok=0,bad=0;current.on('tileload',()=>ok++);current.on('tileerror',()=>{if(++bad===3&&!ok){if(IS_TEST){$('mbBox').hidden=false;$('mbShow').hidden=true;}
    $('mbmsg').textContent='Mapbox refused this token. Check it is your default public token (starts with pk.).'}})}
}
// Mapbox settings are for Phil's test copy only and never appear on the live site.
const IS_TEST=/\/test\//.test(location.pathname)||location.protocol==='file:'||location.hostname==='localhost';
function showMbState(){if(!IS_TEST){['mbBox','mbShow','bMbShare','bMbOff'].forEach(id=>{const e=$(id);if(e)e.hidden=true});return}
  const t=store.get('mm.mbkey',''),has=t||window.MM_SHARED_MB?.token;$('bMbShare').hidden=!t;$('mbBox').hidden=!!has;$('mbShow').hidden=!has;$('bMbOff').hidden=!t;$('mbkey').placeholder=t?'Mapbox token saved':'Paste your Mapbox public token (pk.…)';$('mbstyle').value=store.get('mm.mbstyle','')}
$('bMb').onclick=()=>{const t=$('mbkey').value.trim()||store.get('mm.mbkey','');
  if(!/^pk\./.test(t)){$('mbmsg').textContent='That doesn\'t look like a public token. It should start with pk.';return}
  store.set('mm.mbkey',t);store.set('mm.mbstyle',$('mbstyle').value.trim());$('mbkey').value='';showMbState();mbRaster=!USE_GL;useMapbox(t,store.get('mm.mbstyle',''))};
$('bMbOff').onclick=()=>{localStorage.removeItem('mm.mbkey');localStorage.removeItem('mm.mbstyle');showMbState();
  $('mbmsg').textContent='Token removed. Reopen MotoMaps to go back to the free maps.'};
$('bMbShare').onclick=async()=>{
  const mine=store.get('mm.mbkey','');if(!mine)return;
  const r=await ask({title:'Make a copy to share',text:'Paste the Mapbox token the shared copy should use, such as one restricted to your web address. Leave your own token here to use that instead. MotoMaps on this computer keeps using your own token.',
    input:mine,buttons:[{label:'Cancel',v:null},{label:'Save copy',v:'ok',pri:1}]});
  if(!r)return;const t=r.input.trim();
  if(!/^pk\./.test(t)){msg('That doesn\'t look like a public token. It should start with pk.');return}
  const st=store.get('mm.mbstyle','');
  const inject=`<script>window.MM_SHARED_MB=${JSON.stringify({token:t,style:st})};<\/script>\n`;
  const html=PAGE_HTML.replace(/<script>\s*window\.MM_SHARED_MB=[^<]*<\/script>\n?/,'').replace('<head>','<head>\n'+inject);
  const a=document.createElement('a');a.href=URL.createObjectURL(new Blob([html],{type:'text/html'}));a.download='MotoMaps-share.html';
  document.body.appendChild(a);a.click();a.remove();
  msg('Saved MotoMaps-share.html to your downloads. Anyone who opens it gets your Mapbox maps. Map views they load count towards your Mapbox account.');
};
$('mbShow').onclick=e=>{e.preventDefault();$('mbBox').hidden=false;$('mbShow').hidden=true;$('mbBox').scrollIntoView({behavior:'smooth'})};
showMbState();
if(store.get('mm.mbkey',''))setTimeout(()=>useMapbox(store.get('mm.mbkey',''),store.get('mm.mbstyle','')),0);
else if(window.MM_SHARED_MB&&window.MM_SHARED_MB.token){
  $('mbBox').hidden=true;$('mbShow').hidden=!IS_TEST;
  setTimeout(()=>useMapbox(window.MM_SHARED_MB.token,window.MM_SHARED_MB.style||''),0);
}

map.on('baselayerchange',e=>{current=e.layer});

const casing=L.polyline([],{color:'#fff',weight:9,opacity:.9,interactive:false}).addTo(map);
const line=L.polyline([],{color:'#ff4d3d',weight:5,opacity:1}).addTo(map);
// wide invisible line on top makes the route easy to grab
const grab=L.polyline([],{color:'#000',weight:22,opacity:0,className:'grab'}).addTo(map);
let markers=[];

const status=t=>{const s=$('status');s.textContent=t||'';s.style.display=t?'block':'none'};
const msg=t=>{$('msg').textContent=t||''};

const isNight=i=>i>0&&i<wps.length-1&&!!wps[i].night;
const isFuel=i=>i>0&&i<wps.length-1&&!!wps[i].fuel; // planned fuel stop: the running km restarts here
// A trip can grow from just a start (or just an end): until the other end is set, that end of the list is open
// and the points there are via points.
let [openS,openE]=store.get('mm.open',[false,false]);
function role(i){const n=wps.length;
  if(n===1)return openS?'end':'start';
  if(i===0&&!openS)return 'start';
  if(i===n-1&&!openE)return 'end';
  return isNight(i)?'night':'via';}
const ROLE_NAME={start:'Start',end:'End',night:'Overnight stop',via:'Via point'};
// start green, end red, overnight and fuel stops yellow, other stops blue
function colorOf(i){const r=role(i);return r==='via'&&isFuel(i)?'var(--stop)':{start:'var(--go)',end:'var(--end)',night:'var(--stop)',via:'var(--via)'}[r]}
function labelOf(i){const r=role(i);return r==='start'?'S':r==='end'?'E':String(i+(openS?1:0))}
function iconFor(i){
  const r=role(i),c=r==='via'&&isFuel(i)?'#ffb020':{start:'#3ddc97',end:'#e5484d',night:'#ffb020',via:'#5ab8ff'}[r];
  return L.divIcon({className:'',iconSize:[30,30],iconAnchor:[15,36],popupAnchor:[0,-30],
    html:`<div class="pin" style="background:${c}"><i>${isNight(i)?'☾':labelOf(i)}</i></div>`});
}

// ---------- pop-up menus ----------
// a small themed menu: title, optional subtitle, then one row per action; {danger:true} rows are red
function popMenu(title,sub,items){
  const d=document.createElement('div');d.className='mm-menu';
  d.innerHTML=`<div class="mm-title">${esc(title)}</div>`+(sub?`<div class="mm-sub">${esc(sub)}</div>`:'');
  items.filter(Boolean).forEach(it=>{
    if(it==='-'){d.insertAdjacentHTML('beforeend','<hr>');return}
    const b=document.createElement('button');b.type='button';b.className='mm-item'+(it.danger?' danger':'');
    b.innerHTML=`<span class="mm-ic">${it.icon||''}</span>${esc(it.label)}`;b.onclick=()=>{map.closePopup();it.run()};d.append(b);
  });
  return d;
}
// ---------- snap clicked points onto a road you can ride ----------
async function snapLL(lat,lng){
  try{
    const j=await vpost('locate',{locations:[{lat:+lat.toFixed(6),lon:+lng.toFixed(6),search_filter:{min_road_class:'residential',exclude_ferry:true}}],costing:'auto',verbose:false});
    const e=j?.[0]?.edges?.[0];
    if(e&&isFinite(e.correlated_lat))return [e.correlated_lat,e.correlated_lon];
    if(Array.isArray(j)&&j[0]&&!j[0].edges?.length)return null; // the router answered: no road anywhere near (open sea)
  }catch{}
  return [lat,lng]; // router unreachable: keep the point where it was put
}
// Ferries are fine for getting between islands (the route uses them), but a stop has to be somewhere you can ride to.
const BOAT_LINES=['You can\'t ride there. You\'ll need a boat! 🚤','That\'s the sea, mate. Even an adventure bike draws the line somewhere. 🌊',
  'No roads out there, just fish. 🐟 Pick a spot on land.','Nice try, but your bike isn\'t a jet ski. 🏍️💦'];
function noRoadHere(){const t=BOAT_LINES[Math.floor(Math.random()*BOAT_LINES.length)];msg(t);setTimeout(()=>{status(t);setTimeout(()=>{if($('status').textContent===t)status('')},4000)},0)}
async function snapped(lat,lng){status('Finding the nearest road…');const p=await snapLL(lat,lng);status('');if(!p)noRoadHere();return p}

// ---------- rendering ----------
function renderMarkers(){
  markers.forEach(m=>m.remove()); markers=[];
  wps.forEach((w,i)=>{
    const m=L.marker([w.lat,w.lng],{icon:iconFor(i),draggable:true,autoPan:true}).addTo(map);
    m.on('dragend',async()=>{const p=m.getLatLng();const sp=await snapped(p.lat,p.lng);if(!sp){renderMarkers();return}const [a,b]=sp;const old=wps[i];wps[i]={lat:a,lng:b,name:'',...(old?.night?{night:true}:{}),...(old?.fuel?{fuel:true}:{})};nameIt(wps[i]);changed()});
    m.bindPopup(()=>popMenu(w.name||'Point '+labelOf(i),ROLE_NAME[role(i)],[
      i>0&&i<wps.length-1&&{icon:'☾',label:w.night?'Not an overnight stop':'Overnight stop here',run:()=>toggleNight(i)},
      i>0&&i<wps.length-1&&{icon:'⛽',label:w.fuel?'Not a fuel stop':'Make this a fuel stop',run:()=>toggleFuel(i)},
      {icon:'✕',label:'Remove',danger:true,run:()=>removeAt(i)},
      '-',
      role(i)!=='start'&&{icon:'▲',label:'Make start',run:()=>{openS=false;i?move(i,0):changed()}},
      role(i)!=='end'&&{icon:'▼',label:'Make end',run:()=>{openE=false;i!==wps.length-1?move(i,wps.length-1):changed()}}]),{className:'mm-pop',closeButton:false,minWidth:180});
    m.on('contextmenu',ev=>L.DomEvent.stop(ev)); // right-click does nothing on a stop; left-click opens its options
    markers.push(m);
  });
}
let dragFrom=null;
function renderList(){
  const ul=$('wps');
  if(!wps.length){ul.innerHTML='<li style="cursor:default;color:var(--mute)">No points yet. Right-click the map to set a start.</li>';return}
  const old={};ul.querySelectorAll('li[data-k]').forEach(li=>old[li.dataset.k]=li.getBoundingClientRect().top);
  const days=dayRanges(wps),multi=days.length>1,dayOf=i=>wps.slice(1,i).filter((w,k)=>isNight(k+1)).length+1;
  ul.innerHTML=wps.map((w,i)=>(multi&&(i===0||isNight(i-1))?`<li class="dayhdr">Day ${dayOf(i)}</li>`:'')+`<li draggable="true" tabindex="0" data-i="${i}" data-k="${keyOf(w)}"${isNight(i)?' class="night"':''} title="Drag to reorder (or Alt + ↑/↓)">
    <span class="grip" aria-hidden="true">⠿</span>
    <span class="dot" style="background:${colorOf(i)}">${isNight(i)?'☾':labelOf(i)}</span>
    <span class="wname"><span class="wtitle" title="Click to type a different address">${esc(w.name||'Locating…')}</span><small class="wsub"><span>${ROLE_NAME[role(i)]}</span>
      ${i>0&&i<wps.length-1?`<button class="ib nightbtn${isNight(i)?' on':''}" data-a="night" aria-pressed="${isNight(i)}" aria-label="${isNight(i)?'Not an overnight stop':'Make this an overnight stop'}" title="${isNight(i)?'Not an overnight stop':'Overnight stop (end of day)'}">☾</button>`:''}
      ${i>0&&i<wps.length-1?`<button class="ib fuelbtn${isFuel(i)?' on':''}" data-a="fuel" aria-pressed="${isFuel(i)}" aria-label="${isFuel(i)?'Not a fuel stop':'Make this a fuel stop'}" title="${isFuel(i)?'Not a fuel stop':'Fuel stop: restart the km count here'}">⛽</button>`:''}
      <span class="wkm" data-i="${i}" title="Distance from the start of the trip"></span></small></span>
    <button class="ib" data-a="del" aria-label="Remove">✕</button></li>`+(multi&&(isNight(i)||i===wps.length-1)?`<li class="daytot" data-day="${dayOf(i+1)-(i===wps.length-1?0:1)}"></li>`:'')).join('');
  fillDayTotals();fillKms();
  // slide cards to their new places, like rearranging cards
  ul.querySelectorAll('li[data-k]').forEach(li=>{
    const o=old[li.dataset.k];const isMoved=movedW&&li.dataset.k==String(keyOf(movedW));
    if(o!=null){const d=o-li.getBoundingClientRect().top;
      if(Math.abs(d)>1){li.animate([{transform:`translateY(${d}px)`},{transform:'none'}],{duration:260,easing:'cubic-bezier(.2,.8,.2,1)'})}}
    if(isMoved){li.classList.add('moved');setTimeout(()=>li.classList.remove('moved'),450);
      if(movedA)li.focus()}
  });
  movedW=null;movedA=null;
}
// Type a new address straight into a stop card. Its overnight and fuel settings stay.
function editAt(li,i){
  const t=li.querySelector('.wtitle');if(!t||li.querySelector('.wedit'))return;
  li.draggable=false;
  t.outerHTML=`<input class="wedit wtitle" type="search" autocomplete="off" aria-label="Type an address for this stop" placeholder="Type an address or place">`;
  const q=li.querySelector('input.wedit');q.value=wps[i].name||'';
  const ul=document.createElement('ul');ul.className='weditres';ul.hidden=true;li.append(ul);
  q.focus();q.select();
  let tm=null,seq=0,done=false;
  const close=()=>{if(done)return;done=true;renderList()};
  const choose=k=>{const p=ul._data?.[k];if(!p)return;done=true;
    const w=Object.assign(wps[i],{lat:+p.lat,lng:+p.lon,name:p.display_name.split(',').slice(0,2).join(',')});
    movedW=w;changed();map.setView([w.lat,w.lng],Math.max(map.getZoom(),11));msg('Stop moved to '+w.name+'.')};
  q.addEventListener('input',()=>{clearTimeout(tm);tm=setTimeout(async()=>{
    const v=q.value.trim();if(v.length<3){ul.hidden=true;return}
    const my=++seq;
    try{const j=await placeSearch(v,[wps[i-1],wps[i+1]].filter(Boolean));if(my!==seq||done)return;
      ul.innerHTML=j.length?j.map((p,k)=>`<li tabindex="0" data-k="${k}">${esc(p.display_name)}</li>`).join(''):'<li>No matches</li>';ul._data=j;ul.hidden=false}
    catch{ul.innerHTML='<li>Search is unavailable right now</li>';ul.hidden=false}
  },350)});
  q.addEventListener('keydown',e=>{e.stopPropagation();
    if(e.key==='Escape'){e.preventDefault();close()}
    if(e.key==='Enter'){e.preventDefault();if(ul._data?.length)choose(0)}
    if(e.key==='ArrowDown'){e.preventDefault();ul.querySelector('li[data-k]')?.focus()}});
  ul.addEventListener('mousedown',e=>e.preventDefault()); // keep the box open while picking
  ul.addEventListener('click',e=>{e.stopPropagation();const r=e.target.closest('li[data-k]');if(r)choose(+r.dataset.k)});
  ul.addEventListener('keydown',e=>{e.stopPropagation();const r=e.target.closest('li[data-k]');if(!r)return;
    if(e.key==='Enter')choose(+r.dataset.k);
    if(e.key==='ArrowDown'){e.preventDefault();r.nextElementSibling?.focus()}
    if(e.key==='ArrowUp'){e.preventDefault();(r.previousElementSibling||q).focus()}
    if(e.key==='Escape')close()});
  q.addEventListener('blur',()=>setTimeout(()=>{if(!li.contains(document.activeElement))close()},150));
}
const wKeys=new WeakMap();let wKn=0,movedW=null,movedA=null;
function keyOf(w){if(!wKeys.has(w))wKeys.set(w,++wKn);return wKeys.get(w)}
$('wps').addEventListener('click',e=>{
  const b=e.target.closest('button');const li=e.target.closest('li[data-i]');if(!li)return;
  const i=+li.dataset.i;
  if(e.target.closest('.wedit'))return;
  if(!b&&e.target.closest('.wtitle'))return editAt(li,i);
  if(!b){map.panTo([wps[i].lat,wps[i].lng]);markers[i]?.openPopup();return}
  if(b.dataset.a==='night')toggleNight(i);else if(b.dataset.a==='fuel')toggleFuel(i);else removeAt(i);
});
// Alt + up/down arrow moves the focused stop, for people who'd rather not drag
$('wps').addEventListener('keydown',e=>{const li=e.target.closest('li[data-i]');if(!li||!e.altKey||!/^Arrow(Up|Down)$/.test(e.key))return;
  e.preventDefault();const i=+li.dataset.i;movedA='key';move(i,i+(e.key==='ArrowUp'?-1:1))});
$('wps').addEventListener('dragstart',e=>{const li=e.target.closest('li[data-i]');if(!li)return;dragFrom=+li.dataset.i;li.classList.add('drag');e.dataTransfer.effectAllowed='move';e.dataTransfer.setData('text/plain',li.dataset.i)});
$('wps').addEventListener('dragover',e=>{const li=e.target.closest('li[data-i]');if(!li||dragFrom==null)return;e.preventDefault();document.querySelectorAll('#wps li.over').forEach(x=>x.classList.remove('over'));li.classList.add('over')});
$('wps').addEventListener('drop',e=>{const li=e.target.closest('li[data-i]');if(!li||dragFrom==null)return;e.preventDefault();const to=+li.dataset.i;const f=dragFrom;dragFrom=null;move(f,to)});
$('wps').addEventListener('dragend',()=>{dragFrom=null;renderList()});

function renderStats(){
  if(!routeInfo){$('sDist').textContent=$('sTime').textContent='–';renderDays();return}
  $('sDist').textContent=fmtDist(routeInfo.distance);
  $('sTime').textContent=fmtTime(routeInfo.duration);
  renderDays();
}
function toggleNight(i){wps[i].night=!wps[i].night;changed()}
function toggleFuel(i){wps[i].fuel=!wps[i].fuel;if(!wps[i].fuel)delete wps[i].fuel;changed()}
function stopName(w){return (w?.name||'').split(',')[0].trim()||'point'}
// small day totals under each day's last stop in the waypoint list; the big boxes stay whole-trip
let dayTotals=[];
function renderDays(){
  dayTotals=routeInfo?daySplit(wps,routeCoords,routeInfo.duration,routeInfo.distance):[];
  const multi=dayRanges(wps).length>1;
  $('statsNote').textContent=multi?`${dayRanges(wps).length} days`:'';
  fillDayTotals();
}
// Running distance at each stop, counted from the start of the trip, to help plan fuel stops
let legDist=null;
// Backup for the running km when a route server doesn't report each leg: walk along the
// route line and measure between the points closest to each stop, in order.
function legsFromLine(c,w){
  if(!c||c.length<2||w.length<2)return null;
  const cum=[0];for(let i=1;i<c.length;i++)cum.push(cum[i-1]+havA(c[i-1],c[i]));
  let from=0;const at=[0];
  for(let k=1;k<w.length;k++){let best=from,bd=Infinity;const p=[w[k].lat,w[k].lng];
    for(let i=from;i<c.length;i++){const d=havA(p,c[i]);if(d<bd){bd=d;best=i}}
    at.push(k===w.length-1?c.length-1:best);from=best}
  return at.slice(1).map((v,k)=>Math.max(0,cum[v]-cum[at[k]]));
}
function fillKms(){
  let run=0;
  document.querySelectorAll('#wps .wkm').forEach(el=>{const i=+el.dataset.i;
    if(i===0){run=0;el.textContent=wps.length>1?(wps.some((w,k)=>isFuel(k))?'Kms since fuel':'Kms from start'):'';el.classList.add('wkmhead');return}
    if(!legDist||legDist.length!==wps.length-1){el.textContent='';return}
    run+=legDist[i-1];el.textContent=Math.round(run/1000)+' km';if(isFuel(i))run=0});
}
function fillDayTotals(){
  document.querySelectorAll('#wps li.daytot').forEach(li=>{const d=dayTotals.find(x=>x.day===+li.dataset.day);
    li.textContent=d?`Day ${d.day} total: ${fmtDist(d.dist)} · about ${fmtTime(d.time)}`:''});
}

// ---------- waypoint ops ----------
function changed(){if(!wps.length)openS=openE=false;store.set('mm.open',[openS,openE]);renderMarkers();renderList();saveHash();route();if(wps.length||curId)markDirty()}
function move(f,t){if(t<0||t>=wps.length||f===t)return;const [w]=wps.splice(f,1);wps.splice(t,0,w);movedW=w;changed()}
function removeAt(i){wps.splice(i,1);changed()}
function addPoint(lat,lng,name,extra){
  const w={lat,lng,name:name||'',...(extra||{})};
  if(wps.length<2||openE)wps.push(w);
  else{ // insert where it adds the least straight-line detour
    let best=1,bc=Infinity;
    for(let i=1;i<wps.length;i++){const c=hav(wps[i-1],w)+hav(w,wps[i])-hav(wps[i-1],wps[i]);if(c<bc){bc=c;best=i}}
    wps.splice(best,0,w);
  }
  if(!name)nameIt(w);
  changed();
}

// reverse geocode, queued 1/sec (Nominatim policy)
const nq=[];let nBusy=false;
// A street address where there is one ("48 Pendarves Street, Strandon, New Plymouth"),
// otherwise the road and nearest place, otherwise the district.
function addressOf(a){
  const street=a.road?(a.house_number?a.house_number+' '+a.road:a.road):'';
  const place=a.suburb||a.village||a.hamlet||a.locality||a.neighbourhood;
  const town=(a.town||a.city||'').replace(/ City$/,'');
  const parts=[...new Set([street,place,town].filter(Boolean))];
  if(street)return parts.slice(0,3).join(', ');
  return [...new Set([place||town||a.county,a.state].filter(Boolean))].join(', ');
}
function nameIt(w){w.name='';nq.push(w);pumpNames()}
async function pumpNames(){
  if(nBusy)return;nBusy=true;
  while(nq.length){
    const w=nq.shift();
    if(!wps.includes(w)||w.name)continue;
    try{
      const r=await fetch(`${NOM}reverse?format=jsonv2&zoom=18&lat=${w.lat}&lon=${w.lng}`);
      const j=await r.json();
      w.name=addressOf(j.address||{})||j.name||fmtLL(w);
    }catch{w.name=fmtLL(w)}
    renderList();saveHash();
    await new Promise(r=>setTimeout(r,1100));
  }
  nBusy=false;
}

let justDragged=false;
// points are added from the right-click menu, + Add a stop or search; a plain click on the map does nothing

// index of the leg (gap between waypoint k and k+1) a route position belongs to
function legAt(ll){
  if(wps.length<3)return 0;
  let bi=0,bd=Infinity;routeCoords.forEach((c,i)=>{const d=(c[0]-ll.lat)**2+(c[1]-ll.lng)**2;if(d<bd){bd=d;bi=i}});
  // waypoint positions along the route
  let leg=0;for(let k=1;k<wps.length-1;k++){
    let wi=0,wd=Infinity;routeCoords.forEach((c,i)=>{const d=(c[0]-wps[k].lat)**2+(c[1]-wps[k].lng)**2;if(d<wd){wd=d;wi=i}});
    if(bi>wi)leg=k;
  }
  return leg;
}

// drag the route line to reshape it, like Google Maps:
// hover shows a handle on the line, dragging shows dashed guide lines to the stops either side,
// and letting go adds a via point (snapped to a road) and reroutes.
let ghost=null,ghostLeg=0,guide=null;
const handle=L.circleMarker([0,0],{radius:6,color:'#ff4d3d',weight:3,fillColor:'#fff',fillOpacity:1,interactive:false});
const ghostIcon=L.divIcon({className:'',iconSize:[30,30],iconAnchor:[15,36],html:'<div class="pin" style="background:#5ab8ff"><i>+</i></div>'});
grab.on('mousemove',e=>{if(!ghost)handle.setLatLng(e.latlng).addTo(map)});
grab.on('mouseout',()=>{if(!ghost)handle.remove()});
grab.on('mousedown',e=>{
  if(e.originalEvent.button!==0)return;
  L.DomEvent.stop(e);L.DomEvent.preventDefault(e.originalEvent);map.dragging.disable();handle.remove();
  ghostLeg=legAt(e.latlng);
  const a=wps[ghostLeg],b=wps[ghostLeg+1];
  guide=L.polyline(a&&b?[[a.lat,a.lng],e.latlng,[b.lat,b.lng]]:[],{color:'#ff4d3d',weight:3,opacity:.85,dashArray:'6 8',interactive:false}).addTo(map);
  ghost=L.marker(e.latlng,{icon:ghostIcon,interactive:false}).addTo(map);
  document.addEventListener('mousemove',dragMove);document.addEventListener('mouseup',dragEnd,{once:true});
});
function dragMove(ev){
  if(!ghost)return;
  const ll=map.mouseEventToLatLng(ev);ghost.setLatLng(ll);
  const a=wps[ghostLeg],b=wps[ghostLeg+1];if(a&&b)guide.setLatLngs([[a.lat,a.lng],ll,[b.lat,b.lng]]);
}
function dragEnd(ev){
  document.removeEventListener('mousemove',dragMove);
  if(!ghost)return;
  const ll=map.mouseEventToLatLng(ev);map.dragging.enable();
  justDragged=true;setTimeout(()=>justDragged=false,300);
  dragVia(ll,ghostLeg);
}
// One quick request routes just the two stretches either side of the new point (it also finds the nearest road),
// so the new line shows straight away. The whole trip is then re-checked in the background.
async function dragVia(ll,leg){
  const g=ghost,gl=guide;ghost=null;guide=null;
  const a=wps[leg],b=wps[leg+1],legs=routeLegs,w={lat:ll.lat,lng:ll.lng,name:''};
  status('Rerouting…');
  try{
    const r=await valhalla([a,w,b],mode);
    const l0=decode(r.shapes[0]),l1=decode(r.shapes[1]),p=l0[l0.length-1];
    w.lat=p[0];w.lng=p[1];
    if(legs&&legs.length===wps.length-1&&wps[leg]===a){
      const all=legs.slice(0,leg).concat([l0,l1],legs.slice(leg+1));
      let c=[];all.forEach((x,i)=>{c=c.concat(i?x.slice(1):x)});
      casing.setLatLngs(c);line.setLatLngs(c);grab.setLatLngs(c);glRouteSync(c);
    }
  }catch{const sp=await snapLL(ll.lat,ll.lng);if(!sp){g?.remove();gl?.remove();status('');noRoadHere();changed();return}w.lat=sp[0];w.lng=sp[1]}
  g?.remove();gl?.remove();
  if(wps[leg]!==a||wps[leg+1]!==b)return status(''); // the trip changed while this was working
  wps.splice(leg+1,0,w);nameIt(w);changed();
}
grab.on('click',e=>{L.DomEvent.stop(e)});
grab.bindTooltip('Drag to reshape the route',{sticky:true,className:'mm-tip',direction:'top',offset:[0,-10]});

// right-click menu
map.on('contextmenu',e=>{
  const ll=e.latlng;
  const put=where=>async()=>{const sp=await snapped(ll.lat,ll.lng);if(!sp)return;const [a,b]=sp;
    const w={lat:a,lng:b,name:''};
    if(where==='via'){
      if(wps.length===1&&openS)wps.unshift(w);           // only an end so far: the via point goes before it
      else if(wps.length===1||openE){wps.push(w);openE=true} // building forward from the start
      else return addPoint(a,b);
    }else if(where==='start'){wps.unshift(w);openS=false}
    else{if(!wps.length)openS=true;wps.push(w);openE=false}
    nameIt(w);changed()};
  L.popup({className:'mm-pop',closeButton:false,minWidth:180}).setLatLng(ll).setContent(popMenu('Add a point here','Snaps to the nearest road',[
    wps.length>=1&&{icon:'＋',label:'Via point here',run:put('via')},
    wps.length>=1&&'-',
    {icon:'S',label:'Start here',run:put('start')},
    {icon:'E',label:'End here',run:put('end')}])).openOn(map);
});

// ---------- routing ----------
const PROFILES={
  fast:{},                       // car costing: the quickest legal route
  short:{shortest:true},
  // gentle: a hard 'never use highways' sends trips on huge detours; MotoMaps' own state-highway check does the rest
  nohwy:{use_highways:0.2,use_tolls:0,use_primary:0.5},
  twisty:{use_highways:0.2,use_tolls:0,use_primary:0.2}
};
// The free server limits requests per connection, so: remember answers, send one request at a time with a gap,
// and back off for a few minutes once the server stops answering.
const vCache=new Map();let vChain=Promise.resolve(),vLast=0,vDownUntil=0;
try{const c=JSON.parse(sessionStorage.getItem('mm.vcache')||'[]');c.forEach(([k,v])=>vCache.set(k,v))}catch{}
function vRemember(k,v){vCache.set(k,v);if(vCache.size>300)vCache.delete(vCache.keys().next().value);
  try{sessionStorage.setItem('mm.vcache',JSON.stringify([...vCache].slice(-150)))}catch{}}
async function vpost(ep,body){
  // plain-text POST keeps this a simple request (no CORS preflight) and avoids long URLs
  const key=ep+JSON.stringify(body);
  if(vCache.has(key))return vCache.get(key);
  if(Date.now()<vDownUntil)throw new TypeError('route server busy');
  const run=vChain.then(async()=>{
    const wait=vLast+700-Date.now();if(wait>0)await new Promise(r=>setTimeout(r,wait));
    vLast=Date.now();
    try{const r=await fetch(VAL+ep,{method:'POST',body:JSON.stringify(body)});
      if(r.status===429){vDownUntil=Date.now()+5*60e3;throw new TypeError('route server busy')}
      return r.json()}
    catch(e){if(e instanceof TypeError)vDownUntil=Date.now()+2*60e3;throw e}
  });
  vChain=run.catch(()=>{});
  const j=await run;if(j&&(j.trip||j.edges))vRemember(key,j);return j;
}
const tri=([la,lo],d=0.00008)=>[[lo-d,la-d],[lo+d,la-d],[lo,la+d],[lo-d,la-d]];
async function valhalla(pts,m,avoid=[]){
  const costing=m==='fast'?'auto':'motorcycle';
  const body={locations:pts.map((p,i)=>({lat:+p.lat.toFixed(6),lon:+p.lng.toFixed(6),type:'break',search_filter:{min_road_class:'residential'}})),
    costing,costing_options:{[costing]:costing==='motorcycle'?Object.assign({},PROFILES[m],{use_trails:$('gravel').checked?0.5:0}):PROFILES[m]},directions_type:'none'};
  // the public server allows 50 avoid points and 100 polygon corners, so up to 75 road pieces can be blocked
  if(avoid.length){
    body.exclude_locations=avoid.slice(0,50).map(([lat,lon])=>({lat,lon}));
    if(avoid.length>50)body.exclude_polygons=avoid.slice(50,75).map(p=>tri(p));
  }
  const j=await vpost('route',body);
  if(!j.trip)throw new Error(j.error||'no route found');
  let coords=[];
  j.trip.legs.forEach((l,i)=>{const c=decode(l.shape);coords=coords.concat(i?c.slice(1):c)});
  return {coords,distance:j.trip.summary.length*1000,duration:j.trip.summary.time,shapes:j.trip.legs.map(l=>l.shape),
    legs:j.trip.legs.map(l=>({distance:l.summary.length*1000,duration:l.summary.time}))};
}
// State highways in NZ are often tagged as ordinary roads in OpenStreetMap, so find them by name ("Highway 22", "SH 1")
async function highwayUse(shapes){
  let km=0;const stretches=[];
  for(const shape of shapes){
    const t=await vpost('trace_attributes',{encoded_polyline:shape,costing:'auto',shape_match:'edge_walk',
      filters:{attributes:['edge.names','edge.road_class','edge.length','edge.begin_shape_index','edge.end_shape_index','shape'],action:'include'}});
    if(!t.edges)continue;
    const sh=decode(t.shape);let cur=null;
    t.edges.forEach(e=>{
      const isH=HWY.test((e.names||[]).join(' '))||/motorway|trunk/.test(e.road_class||'');
      if(isH){km+=e.length;if(!cur){cur=[];stretches.push(cur)}cur.push(sh[Math.floor((e.begin_shape_index+e.end_shape_index)/2)])}
      else cur=null;
    });
  }
  return {km,stretches};
}
async function backRoads(pts,m){
  // route, find state-highway stretches, block a few pieces of each, and route again;
  // keep a new route only if it uses less highway. Whatever highway remains has no way around it.
  let best=await valhalla(pts,m),info=await highwayUse(best.shapes),avoid=[];best.avoid=[];const base=best.duration;
  for(let it=0;it<6&&info.km>0.3;it++){
    const add=[];
    const seen=p=>avoid.concat(add).some(q=>Math.abs(q[0]-p[0])<1e-5&&Math.abs(q[1]-p[1])<1e-5);
    info.stretches.forEach(s=>{[0,Math.floor(s.length/2),s.length-1].forEach(i=>{const p=s[i];if(p&&!seen(p))add.push(p)})});
    const next=avoid.concat(add);
    if(next.length>75||!add.length)break;
    avoid=next;
    status(`Finding back roads… (${it+1})`);
    let r;try{r=await valhalla(pts,m,avoid)}catch{continue}
    const i2=await highwayUse(r.shapes);
    if(i2.km<info.km-0.05&&r.duration<=base*1.5+600){best=r;info=i2;best.avoid=avoid.slice()}
  }
  best.hwyKm=info.km;return best;
}
// ---------- smooth via points ----------
// A route can ride out to a via point and come straight back the same way before carrying on.
// Where that happens, block the road it came in on (just for the next stretch) so it carries on forward,
// unless there is no road forward or the way forward is a big detour.
async function smoothVias(res,pts,m){
  if(!res.shapes||res.shapes.length<2||!res.legs)return res;
  const legs=res.shapes.map(sh=>decode(sh)),info=res.legs.slice();let changed=0,kept=0;
  for(let i=0;i<legs.length-1;i++){
    const sp=spurLen(legs[i],legs[i+1]);if(sp<300)continue;
    status(`Smoothing the route through via point ${i+1}…`);
    const block=[backFrom(legs[i],Math.min(400,sp/3)),backFrom(legs[i],sp/2)];
    let r;try{r=await valhalla([pts[i+1],pts[i+2]],m,(res.avoid||[]).concat(block))}catch{kept++;continue}
    if(r.duration>info[i+1].duration*1.5+300){kept++;continue}
    if(m==='nohwy'||m==='twisty'){
      const [a,b]=await Promise.all([highwayUse([res.shapes[i+1]]),highwayUse(r.shapes)]);
      if(b.km>a.km+0.5){kept++;continue}
    }
    legs[i+1]=r.coords;info[i+1]={distance:r.distance,duration:r.duration};res.shapes[i+1]=r.shapes[0];changed++;
  }
  if(!changed)return res;
  let coords=[];legs.forEach((c,i)=>{coords=coords.concat(i?c.slice(1):c)});
  return Object.assign({},res,{coords,legs:info,distance:info.reduce((a,l)=>a+l.distance,0),duration:info.reduce((a,l)=>a+l.duration,0)});
}
async function osrm(pts){
  const c=pts.map(p=>`${p.lng.toFixed(6)},${p.lat.toFixed(6)}`).join(';');
  const j=await (await fetch(`${OSRM}${c}?overview=full&geometries=geojson&steps=false`)).json();
  if(j.code!=='Ok')throw new Error(j.message||j.code);
  const r=j.routes[0];
  return {coords:r.geometry.coordinates.map(c=>[c[1],c[0]]),distance:r.distance,duration:r.duration,
    legs:(r.legs||[]).map(l=>({distance:l.distance,duration:l.duration}))};
}
async function legsRoute(pts,m,size=2){
  // route in pieces, one after another, so long trips stay under the public server's limits
  let coords=[],distance=0,duration=0,fell=false;const legs=[];
  for(let i=0;i<pts.length-1;i+=size-1){
    const part=pts.slice(i,i+size);
    legs.push(await (size>2&&(m==='nohwy'||m==='twisty')?backRoads(part,m):valhalla(part,m)).catch(async e=>{if(size>2&&!(e instanceof TypeError)){const r=await legsRoute(part,m,2);fell=fell||r.fell;return r}fell=true;return osrm(part)}));
  }
  let hwyKm=0;const legInfo=[];legs.forEach((l,i)=>{coords=coords.concat(i?l.coords.slice(1):l.coords);distance+=l.distance;duration+=l.duration;hwyKm+=l.hwyKm||0;
    legInfo.push(...(l.legs&&l.legs.length?l.legs:[{distance:l.distance,duration:l.duration}]))});
  return {coords,distance,duration,fell,hwyKm,legs:legInfo};
}
async function route(){
  const id=++reqId;
  if(wps.length<2){routeCoords=[];routeLegs=null;routeInfo=null;legDist=null;casing.setLatLngs([]);line.setLatLngs([]);grab.setLatLngs([]);glRouteSync();renderStats();status('');return}
  status('Finding your route…');
  let res,note='';
  try{
    try{if(wps.length>20)throw new Error('many');res=(mode==='nohwy'||mode==='twisty')?await backRoads(wps,mode):await valhalla(wps,mode)}
    catch(err){if(id!==reqId)return;
      if(err instanceof TypeError){res=await osrm(wps);note='The motorcycle route server isn\'t answering right now (it may be busy or limiting requests), so this is a plain fastest road route. Click a route style again in a few minutes to retry.'}
      else{res=await legsRoute(wps,mode,20);if(res.fell&&mode!=='fast')note='Part of this trip could not use motorcycle routing (a leg over about 1,500 km, or a pin away from any road), so that part uses the fastest road route.'}}
  }catch(err){
    if(id!==reqId)return;status('');msg('Could not route: '+err.message+'. Try moving a pin onto a road.');return;
  }
  if(id!==reqId)return;
  if(!res.fell&&wps.length>2){try{res=await smoothVias(res,wps,mode)}catch{}if(id!==reqId)return}
  if(res.hwyKm>0.3&&!note)note=`This route still uses ${res.hwyKm.toFixed(1)} km of state highway where MotoMaps couldn't find a road around it. Drag the route off it to try another way.`;
  routeCoords=res.coords;routeLegs=res.shapes&&res.shapes.length===wps.length-1?res.shapes.map(sh=>decode(sh)):null;routeInfo={distance:res.distance,duration:res.duration};legDist=res.legs&&res.legs.length===wps.length-1?res.legs.map(l=>l.distance):legsFromLine(res.coords,wps);fillKms();
  {const t=trips(),nm=$('tname').value.trim(),k=t.findIndex(x=>x.name===nm&&x.wps.length===wps.length&&x.wps.every((w,i)=>Math.abs(w.lat-wps[i].lat)<1e-6&&Math.abs(w.lng-wps[i].lng)<1e-6));
   if(k>=0&&(!t[k].line||!t[k].time)){t[k].line=packLine(routeCoords);t[k].time=routeInfo.duration;t[k].dist=routeInfo.distance;saveTrips(t)}}
  casing.setLatLngs(routeCoords);line.setLatLngs(routeCoords);grab.setLatLngs(routeCoords);glRouteSync();renderStats();status('');msg(note);checkNzta();
}

// ---------- search ----------
let sTimer;
$('q').addEventListener('input',()=>{clearTimeout(sTimer);sTimer=setTimeout(search,450)});
$('sform').addEventListener('submit',e=>{e.preventDefault();clearTimeout(sTimer);search()});
// New Zealand place search. Photon (OpenStreetMap data) matches as you type, limited to NZ and nearest the map first;
// Nominatim, limited to NZ, is the backup.
// Results are sorted closest-first to the stops you already have (or the map view when there are none),
// so "Bedford Road" near a Hamilton trip finds Te Kōwhai before Dunedin. Still one lookup, so no slower.
// Places whose name contains every word you typed come first (so fuzzy look-alikes don't jump ahead),
// then closest first within each group.
const normQ=t=>(' '+t.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g,'').replace(/[^a-z0-9 ]/g,' ')+' ')
  .replace(/ rd /g,' road ').replace(/ st /g,' street ').replace(/ ave? /g,' avenue ').replace(/ hwy /g,' highway ').replace(/ dr /g,' drive ').replace(/ pl /g,' place ');
function nearSort(list,near,q=''){
  const pts=(near&&near.length?near:[map.getCenter()]).map(p=>[p.lat,p.lng]);
  const d=x=>Math.min(...pts.map(p=>havA(p,[+x.lat,+x.lon])));
  const words=normQ(q).trim().split(/\s+/).filter(Boolean);
  const miss=x=>{const n=normQ(x.display_name||'');return words.some(w=>!n.includes(' '+w))?1:0};
  return list.map(x=>[miss(x),d(x),x]).sort((a,b)=>a[0]-b[0]||a[1]-b[1]).map(z=>z[2]);
}
async function placeSearch(q,near=wps){
  const ctr=near&&near.length?near[near.length-1]:map.getCenter();
  const c={lat:ctr.lat,lng:ctr.lng},lab=p=>{const a=[p.name,p.street&&p.housenumber?p.housenumber+' '+p.street:p.street,p.district||p.locality,p.city||p.county,p.state].filter(Boolean);return [...new Set(a)].join(', ')};
  try{
    const j=await (await fetch(`https://photon.komoot.io/api/?limit=12&bbox=166,-48,179,-34&lat=${c.lat.toFixed(3)}&lon=${c.lng.toFixed(3)}&q=${encodeURIComponent(q)}`)).json();
    const f=(j.features||[]).filter(x=>(x.properties.countrycode||'NZ')==='NZ');
    if(f.length){const seen=new Set();return nearSort(f.map(x=>({display_name:lab(x.properties),lat:x.geometry.coordinates[1],lon:x.geometry.coordinates[0]})),near,q)
      .filter(x=>!seen.has(x.display_name)&&seen.add(x.display_name)).slice(0,8)}
  }catch{}
  return nearSort(await (await fetch(`${NOM}search?format=jsonv2&limit=10&countrycodes=nz&q=${encodeURIComponent(q)}`)).json(),near,q).slice(0,8);
}
async function search(){
  const q=$('q').value.trim();const ul=$('results');
  if(q.length<3){ul.hidden=true;return}
  try{
    const b=map.getBounds();
    const j=await placeSearch(q);
    ul.innerHTML=j.length?j.map((p,i)=>`<li tabindex="0" data-i="${i}">${esc(p.display_name)}</li>`).join(''):'<li>No matches</li>';
    ul.hidden=false;ul._data=j;
  }catch{ul.innerHTML='<li>Search is unavailable right now</li>';ul.hidden=false}
}
function pick(li){
  const p=$('results')._data?.[+li.dataset.i];if(!p)return;
  const lat=+p.lat,lng=+p.lon;
  addPoint(lat,lng,p.display_name.split(',').slice(0,2).join(','));
  map.setView([lat,lng],Math.max(map.getZoom(),11));
  $('results').hidden=true;$('q').value='';
}
$('results').addEventListener('click',e=>{const li=e.target.closest('li[data-i]');if(li)pick(li)});
$('results').addEventListener('keydown',e=>{if(e.key==='Enter'){const li=e.target.closest('li[data-i]');if(li)pick(li)}});

// ---------- add a stop (typed search, like a navigation app) ----------
function stopClosed(){$('addStop').innerHTML='<button id="bStop" type="button" class="stopbtn">＋ Add a stop</button>'}
function stopOpen(){
  $('addStop').innerHTML=`<div class="stopcard"><span class="dot" style="background:var(--via)">＋</span><input id="stopQ" type="search" placeholder="${wps.length?wps.length<2?'Search for your end point':'Search for a stop':'Search for your start'}" autocomplete="off" aria-label="Search for a stop"><button class="ib" id="stopX" type="button" aria-label="Cancel">✕</button></div><ul id="stopRes" hidden></ul>`;
  const q=$('stopQ');q.focus();let tm=null,seq=0;
  q.addEventListener('input',()=>{clearTimeout(tm);tm=setTimeout(async()=>{
    const v=q.value.trim(),ul=$('stopRes');if(!ul)return;if(v.length<3){ul.hidden=true;return}
    const my=++seq;
    try{const b=map.getBounds();
      const j=await placeSearch(v);
      if(my!==seq||!$('stopRes'))return;
      ul.innerHTML=j.length?j.map((p,i)=>`<li tabindex="0" data-i="${i}">${esc(p.display_name)}</li>`).join(''):'<li>No matches</li>';ul.hidden=false;ul._data=j;
    }catch{ul.innerHTML='<li>Search is unavailable right now</li>';ul.hidden=false}
  },350)});
  q.addEventListener('keydown',e=>{if(e.key==='Escape')stopClosed();if(e.key==='Enter'){e.preventDefault();$('stopRes')?.querySelector('li[data-i]')?.click()}});
}
function stopPick(li){
  const p=$('stopRes')?._data?.[+li.dataset.i];if(!p)return;
  const w={lat:+p.lat,lng:+p.lon,name:p.display_name.split(',').slice(0,2).join(',')};
  if(wps.length<2||openE)wps.push(w);else wps.splice(wps.length-1,0,w); // new stops go just before your end point
  movedW=w;changed();map.setView([w.lat,w.lng],Math.max(map.getZoom(),10));stopClosed();
  msg(wps.length>2?'Stop added before your end point. Drag it in the list to move it.':'');
}
$('addStop').addEventListener('click',e=>{
  if(e.target.closest('#bStop'))return stopOpen();
  if(e.target.closest('#stopX'))return stopClosed();
  const li=e.target.closest('#stopRes li[data-i]');if(li)stopPick(li);
});
$('addStop').addEventListener('keydown',e=>{const li=e.target.closest('#stopRes li[data-i]');if(li&&e.key==='Enter')stopPick(li)});

// ---------- controls ----------
document.querySelectorAll('input[name=mode]').forEach(r=>r.addEventListener('change',()=>{mode=r.value;store.set('mm.mode',mode);saveHash();route();markDirty()}));
if($('bVia'))$('bVia').onclick=()=>{
  const c=map.getCenter();
  if(wps.length<2){addPoint(c.lat,c.lng);msg(wps.length<2?'Start added in the middle of the map. Drag it where you want, then add another point for the end.':'End added in the middle of the map. Drag it where you want.');return}
  addPoint(c.lat,c.lng);msg('Via point added in the middle of the map. Drag the blue pin to where you want to go.');
};
$('bRound').onclick=()=>{if(!wps.length)return;const s=wps[0];wps.push({lat:s.lat,lng:s.lng,name:s.name});openE=false;changed()};
$('bRev').onclick=()=>{wps.reverse();[openS,openE]=[openE,openS];changed()};
let undo=null;
function showUndo(){const b=document.createElement('button');b.textContent='Undo';b.className='ib';b.style.cssText='display:inline-grid;width:auto;padding:0 8px;color:var(--ink)';b.onclick=()=>{if(undo){wps=undo;undo=null;changed();fit();msg('')}};$('msg').append(' ',b)}
$('bLoc').onclick=()=>{
  if(!navigator.geolocation){msg('Location is not available in this browser.');return}
  msg('Finding you…');
  navigator.geolocation.getCurrentPosition(p=>{msg('');map.setView([p.coords.latitude,p.coords.longitude],12);if(!wps.length)addPoint(p.coords.latitude,p.coords.longitude)},()=>msg('Location permission was refused.'));
};
$('sheetbtn').onclick=()=>{document.body.classList.toggle('min');$('sheetbtn').textContent=document.body.classList.contains('min')?'▴':'▾';setTimeout(()=>map.invalidateSize(),50)};
function fit(){if(routeCoords.length)map.fitBounds(L.latLngBounds(routeCoords),{padding:[40,40]});else if(wps.length)map.fitBounds(L.latLngBounds(wps.map(w=>[w.lat,w.lng])),{padding:[60,60],maxZoom:12})}

// ---------- saved trips ----------
function newId(){return 'r'+Date.now().toString(36)+Math.random().toString(36).slice(2,6)}
// Every change to the saved rides goes through saveTrips, so cloud sync can hook in at one place.
const tripHooks=[];
function saveTrips(t){store.set('mm.trips',t);for(const f of tripHooks){try{f(t)}catch(e){console.warn('ride sync hook failed',e)}}}
function trips(){const t=store.get('mm.trips',[]);let ch=false;t.forEach(x=>{if(!x.id){x.id=newId();ch=true}});if(ch)saveTrips(t);return t}
// ---------- document-style saving: the ride you're on keeps its identity until you start a new one ----------
let curId=store.get('mm.curId',null),dirty=store.get('mm.dirty',false);
function persistState(){store.set('mm.curId',curId);store.set('mm.dirty',dirty);updateSaveState()}
function markDirty(){if(!dirty){dirty=true;persistState()}}
function updateSaveState(){
  const el=$('saveState');if(!el)return;
  const r=curId&&trips().find(x=>x.id===curId);
  el.textContent=r?(dirty?`Unsaved changes to “${r.name}”`:`Saved as “${r.name}”`):(wps.length?'New ride, not saved yet':'');
  el.classList.toggle('dirty',!!(dirty&&wps.length));
}
function ask({title,text,input,buttons}){
  return new Promise(res=>{
    const d=$('dlg');$('dlgT').textContent=title;$('dlgX').textContent=text||'';
    const I=$('dlgI');I.hidden=input==null;if(input!=null)I.value=input;
    const B=$('dlgB');B.innerHTML='';
    const done=v=>{d.close();res(v==null?null:{v,input:I.value})};
    buttons.forEach(b=>{const e=document.createElement('button');e.type='button';e.textContent=b.label;e.className=[b.pri&&'pri',b.cls].filter(Boolean).join(' ');e.onclick=()=>done(b.v);B.append(e)});
    I.onkeydown=e=>{if(e.key==='Enter'){e.preventDefault();done(buttons.find(b=>b.pri)?.v)}};
    d.oncancel=e=>{e.preventDefault();done(null)};
    d.showModal();if(input!=null){I.focus();I.select()}else B.lastChild.focus();
  });
}
function suggestName(){
  const s=x=>(x||'').split(',')[0].trim(),a=s(wps[0]?.name),b=s(wps[wps.length-1]?.name);
  let n=a&&b&&a!==b?`${a} to ${b}`:a?`${a} loop`:`Ride ${new Date().toLocaleDateString('en-NZ',{day:'numeric',month:'short'})}`;
  const t=trips();if(t.some(x=>x.name.toLowerCase()===n.toLowerCase())){let k=2;while(t.some(x=>x.name.toLowerCase()===`${n} ${k}`.toLowerCase()))k++;n=`${n} ${k}`}
  return n;
}
async function askName(start,title,text){
  let name=start;
  for(;;){
    const r=await ask({title,text,input:name,buttons:[{label:'Cancel',v:null},{label:'Save',v:'ok',pri:1}]});
    if(!r)return null;name=r.input.trim();
    if(!name){title='Your ride needs a name';text='Type a name for this ride.';name=suggestName();continue}
    if(trips().some(x=>x.id!==curId&&x.name.toLowerCase()===name.toLowerCase())){title='That name is taken';text=`You already have a ride called “${name}”. Pick a different name so it isn't overwritten.`;continue}
    return name;
  }
}
// Ride name with its edit count, e.g. "Hamilton to Rotorua (v.2)". The first save has no number.
const vName=x=>x.name+(x.ver?` (v.${x.ver})`:'');
async function saveRide(asCopy,quiet){
  if(wps.length<2){msg('Add at least a start and an end first.');return false}
  if(!(await requireSignIn()))return false;
  let t=trips(),name=$('tname').value.trim();
  // Saving over a ride that's already saved always asks first, so nothing is overwritten by accident.
  // A changed name is offered as the new ride's name.
  if(!asCopy&&curId&&!quiet){const old=t.find(x=>x.id===curId);
    if(old){
      if(!dirty){msg(`No changes to save. “${vName(old)}” is up to date.`);return true}
      const r=await ask({title:`Update “${vName(old)}”?`,
        text:'Update the saved ride with your changes, or keep it as it was and save this as a new ride. You can change the name here too.',
        input:old.name,
        buttons:[{label:'Cancel',v:null},{label:'Save as new ride',v:'copy'},{label:'Update',v:'update',pri:1,cls:'good'}]});
      if(!r)return false;
      name=r.input.trim()||old.name;
      if(r.v==='copy')asCopy=true}}
  if(asCopy&&curId){const keep=curId;curId=null;
    const old0=t.find(x=>x.id===keep),n=await askName(name&&old0&&name.toLowerCase()!==old0.name.toLowerCase()?name:`${name||'Ride'} copy`,'Save as a new ride','The ride you opened stays as it was. Give this copy its own name.');
    if(!n){curId=keep;return false}
    curId=newId();t=trips();
    const rec={id:curId,name:n,wps:wps.map(({lat,lng,name,night,fuel})=>({lat,lng,name,...(night?{night:true}:{}),...(fuel?{fuel:true}:{})})),mode,...(openS||openE?{open:[openS,openE]}:{}),dist:routeInfo?.distance||0,time:routeInfo?.duration||0,
      line:packLine(routeCoords),created:Date.now(),saved:Date.now()};
    t.unshift(rec);saveTrips(t);$('tname').value=n;dirty=false;persistState();renderTrips();if(!$('rides').hidden)renderRides();
    msg(`Saved a copy as “${n}”. You're now editing the copy.`);return true}
  const ex=curId?t.findIndex(x=>x.id===curId):-1;
  if(ex<0){
    name=await askName(name||suggestName(),'Name this ride','New rides need a name before saving, so they never overwrite another ride.');
    if(!name)return false;curId=newId();
  }else if(!name||t.some(x=>x.id!==curId&&x.name.toLowerCase()===name.toLowerCase())){
    name=await askName(name||t[ex].name,name?'That name is taken':'Your ride needs a name',name?`You already have a ride called “${name}”. Pick a different name.`:'Type a name for this ride.');
    if(!name)return false;
  }
  t=trips();const k=t.findIndex(x=>x.id===curId);
  const rec={id:curId,name,wps:wps.map(({lat,lng,name,night,fuel})=>({lat,lng,name,...(night?{night:true}:{}),...(fuel?{fuel:true}:{})})),mode,...(openS||openE?{open:[openS,openE]}:{}),dist:routeInfo?.distance||0,time:routeInfo?.duration||0,
    line:packLine(routeCoords),created:k>=0?(t[k].created||t[k].saved):Date.now(),saved:Date.now(),
    ver:k>=0?(t[k].ver||0)+(dirty?1:0):0}; // count a new version only when something changed
  if(k>=0)t[k]=rec;else t.unshift(rec);
  saveTrips(t);$('tname').value=name;dirty=false;persistState();renderTrips();if(!$('rides').hidden)renderRides();
  msg(`Saved “${vName(rec)}”.`);return true;
}
// true = carry on, false = user cancelled
async function guardUnsaved(){
  if(!dirty||wps.length<2)return true;
  const r=curId&&trips().find(x=>x.id===curId);
  const a=await ask({title:r?`Save changes to “${r.name}”?`:'Save this ride?',
    text:r?'You have changes that aren\'t saved yet.':'This ride hasn\'t been saved. Save it, or scrap it and carry on?',
    buttons:[{label:'Cancel',v:null},{label:'Scrap it',v:'scrap',cls:'bad'},{label:'Save',v:'save',pri:1,cls:'good'}]});
  if(!a)return false;if(a.v==='save')return await saveRide(false,true);return true;
}
function loadRec(x){
  wps=x.wps.map(w=>({...w}));[openS,openE]=x.open||[false,false];mode=x.mode==='twisty'?'nohwy':(x.mode||'fast');
  document.querySelector(`input[name=mode][value=${mode}]`).checked=true;$('tname').value=x.name;
  curId=x.id;changed();dirty=false;persistState();fit();msg(`Opened “${x.name}”.`);
}
async function newRide(){
  if(!await guardUnsaved())return;
  wps=[];openS=openE=false;curId=null;$('tname').value='';changed();dirty=false;persistState();msg('New ride started. Right-click the map to set your start.');
}
$('bNew').onclick=newRide;
$('bClear').onclick=newRide; // clearing the waypoints starts a fresh ride, so the saved one is never overwritten
$('tname').addEventListener('input',()=>{if(wps.length)markDirty()});
// route line kept with each saved ride (thinned and encoded) so My rides can preview it without routing again
function renderTrips(){
  const t=trips();
  $('trips').innerHTML=t.length?t.map((x,i)=>`<li data-i="${i}"><span class="wname" data-a="load">${esc(vName(x))}<small>${x.wps.length} points${x.dist?' · '+fmtDist(x.dist):''} · ${esc(x.mode||'fast')}</small></span><button class="ib" data-a="del" aria-label="Delete trip">✕</button></li>`).join(''):'<li style="color:var(--mute)">No saved trips yet.</li>';
}
$('bSave').onclick=()=>saveRide();
$('trips').addEventListener('click',e=>{
  const li=e.target.closest('li[data-i]');if(!li)return;const i=+li.dataset.i;const t=trips();
  const a=e.target.closest('[data-a]')?.dataset.a;
  if(a==='del'){const [gone]=t.splice(i,1);saveTrips(t);if(gone.id===curId){curId=null;markDirty()}renderTrips();msg(`Deleted “${gone.name}”.`);return}
  const x=t[i];if(x.id===curId&&!dirty)return;guardUnsaved().then(ok=>{if(ok)loadRec(x)});
});

// ---------- roads I've ridden: completed rides drawn as a see-through blue line ----------
// Only rides marked as ridden (or imported from a recorded track) show here, never plans.
map.createPane('ridden');map.getPane('ridden').style.zIndex=390; // under the route line and pins
const riddenLayer=L.layerGroup();
function ridden(){return store.get('mm.ridden',[])}
function riddenOf(planId){return ridden().find(r=>r.planId===planId&&!r.day)}
function riddenDay(planId,n){return ridden().find(r=>r.planId===planId&&r.day===n)}
const fmtDay=t=>new Date(t).toLocaleDateString('en-NZ',{day:'numeric',month:'short'});
// planner badge: how far through a ride you are
function progressPills(x){
  if(!x.id||!x.wps)return '';
  const nd=dayRanges(x.wps).length;
  if(nd<2)return riddenOf(x.id)?'<span class="pill done">Ridden</span>':'';
  const done=[...Array(nd)].filter((_,k)=>riddenDay(x.id,k+1)).length;
  return `<span class="pill">${nd} days</span>`+(done?`<span class="pill done">${done===nd?'Ridden':`${done} of ${nd} days done`}</span>`:'');
}
function drawRidden(){
  riddenLayer.clearLayers();const r=ridden();let km=0;
  r.forEach(z=>{const c=decode(z.line,5);if(c.length<2)return;km+=(z.dist||0)/1000;
    L.polyline(c,{pane:'ridden',color:'#2f7bff',weight:6,opacity:.5,lineCap:'round'})
      .bindTooltip(`${esc(z.name)}, ridden ${new Date(z.date).toLocaleDateString('en-NZ',{day:'numeric',month:'short',year:'numeric'})}`,{sticky:true}).addTo(riddenLayer)});
  $('riddenHint').textContent=map.hasLayer(riddenLayer)?(r.length?`${r.length} ride${r.length>1?'s':''} done${km?', about '+Math.round(km).toLocaleString('en-NZ')+' km':''}.`:'No rides marked as ridden yet. Open My rides and press Mark as ridden, or import a GPX you recorded.'):'';
}
overlays["Roads I've ridden"]=riddenLayer;layerCtl.addOverlay(riddenLayer,"Roads I've ridden");
map.on('overlayadd',e=>{if(e.layer===riddenLayer){$('ridden').checked=true;store.set('mm.riddenOn',true);drawRidden()}});
map.on('overlayremove',e=>{if(e.layer===riddenLayer){$('ridden').checked=false;store.set('mm.riddenOn',false);$('riddenHint').textContent=''}});
$('ridden').addEventListener('change',e=>{e.target.checked?riddenLayer.addTo(map):map.removeLayer(riddenLayer)});
if(store.get('mm.riddenOn',false))setTimeout(()=>riddenLayer.addTo(map),0);
// speed and climbing from a recorded track: [lat, lon, elevation, time]
$('bImpDone').onclick=()=>$('fImpDone').click();
$('fImpDone').onchange=async e=>{
  const f=e.target.files[0];if(!f)return;e.target.value='';
  const doc=new DOMParser().parseFromString(await f.text(),'application/xml');
  let pts=[...doc.getElementsByTagName('trkpt')];if(pts.length<2)pts=[...doc.getElementsByTagName('rtept')];
  if(pts.length<2){msg('That GPX file has no track to add.');return}
  const raw=pts.map(p=>{const e=p.getElementsByTagName('ele')[0]?.textContent,t=p.getElementsByTagName('time')[0]?.textContent;
    return [+p.getAttribute('lat'),+p.getAttribute('lon'),e!=null?+e:null,t?Date.parse(t):null]}).filter(([a,b])=>isFinite(a)&&isFinite(b));
  const c=raw.map(p=>[p[0],p[1]]);
  let dist=0;for(let i=1;i<c.length;i++)dist+=havA(c[i-1],c[i]);
  const stats=trackStats(raw);
  const tm=doc.getElementsByTagName('time')[0]?.textContent,date=tm&&!isNaN(Date.parse(tm))?Date.parse(tm):Date.now();
  const name=doc.getElementsByTagName('name')[0]?.textContent?.trim()||f.name.replace(/\.gpx$/i,'');
  const id=newId(),r=ridden();r.push({id,planId:null,name,date,line:packLine(c,3000),dist,stats});store.set('mm.ridden',r);
  idb.set('trk:'+id,raw); // full recorded track (position, elevation, time) kept for later charts
  if(!map.hasLayer(riddenLayer))riddenLayer.addTo(map);else drawRidden();
  map.fitBounds(L.latLngBounds(c),{padding:[40,40]});
  msg(`Added “${name}” (${fmtDist(dist)}) to the roads you've ridden.`);
};

// ---------- My rides panel ----------
let rMap=null,rLine=null,rCase=null,rSel=null,rBase=null;
let rTab='plan';
function rideList(){
  if(rTab==='done')return ridden().map(z=>({...z,kind:'done',saved:z.date})).sort((a,b)=>b.saved-a.saved);
  const t=trips().map((x,i)=>({...x,i}));
  const list=t.sort((a,b)=>(b.saved||0)-(a.saved||0));
  if(wps.length>=2&&!(curId&&t.some(x=>x.id===curId)))
    list.unshift({name:$('tname').value.trim()||'Current plan',wps,mode,dist:routeInfo?.distance||0,time:routeInfo?.duration||0,line:packLine(routeCoords),saved:Date.now(),i:-1});
  return list;
}
function openRides(){
  $('rides').hidden=false;$('rFind').value='';renderRides();
  if(!rMap){
    rMap=L.map('rMap',{zoomControl:false,attributionControl:true,dragging:true,scrollWheelZoom:true,doubleClickZoom:false,boxZoom:false,keyboard:false});rMap.attributionControl.setPrefix(false);
    rCase=L.polyline([],{color:'#fff',weight:7,opacity:.9}).addTo(rMap);
    rLine=L.polyline([],{color:'#ff4d3d',weight:4}).addTo(rMap);
    rMap.setView([-41.2,174],5);
  }
  const tok=store.get('mm.mbkey','')||window.MM_SHARED_MB?.token;
  if(rBase)rMap.removeLayer(rBase);
  rBase=tok?mbTiles('mapbox/streets-v12',tok):L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/{z}/{y}/{x}',{maxZoom:19,attribution:'Tiles © Esri'});
  rBase.addTo(rMap);
  setTimeout(()=>{rMap.invalidateSize();const first=rideList()[0];if(first)previewRide(first)},50);
}
function closeRides(){$('rides').hidden=true;rSel=null}
function renderRides(){
  const f=$('rFind').value.trim().toLowerCase(),all=rideList(),list=all.filter(x=>!f||x.name.toLowerCase().includes(f));
  $('rCount').textContent=rTab==='done'?`${ridden().length} completed`:`${trips().length} saved`;
  if(!all.length){$('rList').innerHTML=`<p class="hint" style="margin-top:16px">${rTab==='done'?'No completed rides yet. Mark a planned ride as ridden, or use Import a ride I\'ve done with a GPX you recorded.':'No rides yet. Plan a trip, give it a name and press Save ride.'}</p>`;$('rList')._list=[];return}
  let html='',last='';
  list.forEach((x,n)=>{
    const m=new Date(x.saved||Date.now()).toLocaleDateString('en-NZ',{month:'long',year:'numeric'});
    if(m!==last){html+=`<div class="rmonth">${esc(m)}</div>`;last=m}
    if(x.kind==='done'){const st=x.stats||{};
      html+=`<div class="rcard${rSel===x.id?' sel':''}" role="listitem" tabindex="0" data-n="${n}"><b>${esc(vName(x))}</b><div class="pills">`+
        `<span class="pill">${esc(new Date(x.date).toLocaleDateString('en-NZ',{day:'numeric',month:'short'}))}</span>`+(x.dist?`<span class="pill">${fmtDist(x.dist)}</span>`:'')+
        (st.moving?`<span class="pill">${fmtTime(st.moving)}</span>`:'')+(st.climb?`<span class="pill">↑ ${Math.round(st.climb)} m</span>`:'')+`</div></div>`;return}
    html+=`<div class="rcard${rSel===(x.id||'cur')?' sel':''}" role="listitem" tabindex="0" data-n="${n}"><b>${esc(vName(x))}</b><div class="pills">`+
      (x.i<0?'<span class="pill now">Not saved</span>':'')+progressPills(x)+
      (x.dist?`<span class="pill">${fmtDist(x.dist)}</span>`:'')+(x.time?`<span class="pill">${fmtTime(x.time)}</span>`:'')+
      `<span class="pill">${{fast:'Fastest',short:'Shortest',nohwy:'No highways'}[x.mode==='twisty'?'nohwy':x.mode]||'Fastest'}</span></div></div>`;
  });
  $('rList').innerHTML=html||'<p class="hint" style="margin-top:16px">No rides match that search.</p>';
  $('rList')._list=list;
}
function previewRide(x){
  if(!rMap)return;
  if(x.kind==='done')return previewDone(x);
  const coords=x.line?decode(x.line,5):x.wps.map(w=>[w.lat,w.lng]);
  rLine.setStyle({dashArray:x.line?null:'6 8',color:'#ff4d3d'});rCase.setStyle({opacity:x.line?.9:0});
  rLine.setLatLngs(coords);rCase.setLatLngs(coords);
  if(coords.length>1)rMap.fitBounds(L.latLngBounds(coords),{padding:[24,24],animate:false});
  const d=new Date(x.saved||Date.now()).toLocaleDateString('en-NZ',{day:'numeric',month:'short',year:'numeric'});
  $('rInfo').innerHTML=`<h3>${esc(vName(x))}</h3><div class="pills">`+(x.dist?`<span class="pill">${fmtDist(x.dist)}</span>`:'')+
    (x.time?`<span class="pill">${fmtTime(x.time)}</span>`:'')+`<span class="pill">${x.wps.length} points</span><span class="pill">${x.i<0?'Not saved yet':'Saved '+esc(d)}</span></div>`+
    (x.line?'':'<p class="hint">Straight-line sketch. Open this ride once and its real route is saved for the preview.</p>')+
    `<div class="row"><button type="button" class="pri" data-r="open">${x.i<0?'Back to planning':'Open ride'}</button>`+
    (x.i<0?'':`<button type="button" data-r="del">Delete</button>`)+`</div>`+
    (x.i<0?'':dayRanges(x.wps).length>1?dayList(x):riddenOf(x.id)?`<p class="hint">Ridden ${esc(new Date(riddenOf(x.id).date).toLocaleDateString('en-NZ',{day:'numeric',month:'short',year:'numeric'}))}. It shows on your map as roads you've ridden.</p><div class="row"><button type="button" data-r="unride">Not ridden after all</button></div>`
      :`<div class="row"><button type="button" data-r="ride"${x.line?'':' disabled title="Open this ride once first so its route is saved"'}>Mark as ridden</button></div>`);
  $('rInfo')._ride=x;
}
function dayList(x){
  const days=x.line?daySplit(x.wps,decode(x.line,5),x.time||0,x.dist||0):dayRanges(x.wps).map((d,k)=>({day:k+1,...d}));
  return `<div class="dlist">`+days.map(d=>{const r=riddenDay(x.id,d.day);
    return `<div class="drow"><b>Day ${d.day}</b><span>${esc(stopName(x.wps[d.from]))} to ${esc(stopName(x.wps[d.to]))}${d.dist?` · ${fmtDist(d.dist)}`:''}</span>`+
      (r?`<em class="ok">✓ Ridden ${esc(fmtDay(r.date))}</em><button type="button" class="mini" data-r="urday" data-day="${d.day}">Undo</button>`
        :`<button type="button" class="mini" data-r="rday" data-day="${d.day}"${x.line?'':' disabled title="Open this ride once first so its route is saved"'}>Mark day ${d.day} ridden</button>`)+`</div>`}).join('')+
    `</div><p class="hint">Marking a day ridden adds it to Completed rides and to roads you've ridden. The plan stays as it is, so you can carry on from the next day.</p>`;
}
function previewDone(x){
  const c=decode(x.line,5);rLine.setStyle({dashArray:null,color:'#2f7bff'});rCase.setStyle({opacity:.9});
  rLine.setLatLngs(c);rCase.setLatLngs(c);if(c.length>1)rMap.fitBounds(L.latLngBounds(c),{padding:[24,24],animate:false});
  const st=x.stats||{},plan=x.planId&&trips().find(t=>t.id===x.planId);
  const box=(v,l)=>`<div><b>${v}</b><small>${l}</small></div>`;
  $('rInfo').innerHTML=`<h3>${esc(x.name)}</h3><div class="pills"><span class="pill done">Completed ${esc(new Date(x.date).toLocaleDateString('en-NZ',{weekday:'short',day:'numeric',month:'short',year:'numeric'}))}</span></div>`+
    `<div class="rstats">${box(x.dist?fmtDist(x.dist):'–','Distance')}${box(st.moving?fmtTime(st.moving):'–','Riding time')}${box(st.avg?Math.round(st.avg)+' km/h':'–','Average speed')}`+
    `${box(st.max?Math.round(st.max)+' km/h':'–','Top speed')}${box(st.climb?Math.round(st.climb).toLocaleString('en-NZ')+' m':'–','Climbing')}${box(st.elapsed?fmtTime(st.elapsed):'–','Total time')}</div>`+
    (st.moving?'':'<p class="hint">Speed and elevation appear for rides recorded on a GPS or phone. This one was marked as ridden from its plan.</p>')+
    (plan?`<p class="hint">Planned as “${esc(vName(plan))}”. Your plan isn't changed by what you actually rode.</p>`:'')+
    `<div class="row"><button type="button" class="pri" data-r="show">Show on map</button><button type="button" data-r="ddel">Delete</button></div>`;
  $('rInfo')._ride=x;
}
function openRide(x){
  if(x.kind==='done'){const c=decode(x.line,5);if(!map.hasLayer(riddenLayer))riddenLayer.addTo(map);closeRides();if(c.length>1)map.fitBounds(L.latLngBounds(c),{padding:[40,40]});return}
  if(x.i<0||(x.id===curId&&!dirty)){closeRides();return}
  guardUnsaved().then(ok=>{if(!ok)return;const r=trips().find(t=>t.id===x.id);if(r)loadRec(r);closeRides()});
}
$('bRides').onclick=()=>$('rides').hidden?openRides():closeRides();
$('rClose').onclick=closeRides;
function setRTab(t){rTab=t;rSel=null;$('rTabPlan').classList.toggle('on',t==='plan');$('rTabDone').classList.toggle('on',t==='done');
  $('rTabPlan').setAttribute('aria-selected',t==='plan');$('rTabDone').setAttribute('aria-selected',t==='done');
  renderRides();const f=$('rList')._list[0];if(f)previewRide(f);else{$('rInfo').innerHTML='';rLine.setLatLngs([]);rCase.setLatLngs([])}}
$('rTabPlan').onclick=()=>setRTab('plan');$('rTabDone').onclick=()=>setRTab('done');
$('rFind').addEventListener('input',renderRides);
$('rList').addEventListener('mouseover',e=>{const c=e.target.closest('.rcard');if(!c)return;previewRide($('rList')._list[+c.dataset.n])});
$('rList').addEventListener('mouseleave',()=>{if(rSel){const x=$('rList')._list.find(r=>(r.id||'cur')===rSel);if(x)previewRide(x)}});
$('rList').addEventListener('click',e=>{const c=e.target.closest('.rcard');if(!c)return;const x=$('rList')._list[+c.dataset.n];
  rSel=rSel===(x.id||'cur')?null:(x.id||'cur');renderRides();previewRide(x)});
$('rList').addEventListener('dblclick',e=>{const c=e.target.closest('.rcard');if(c)openRide($('rList')._list[+c.dataset.n])});
$('rList').addEventListener('keydown',e=>{const c=e.target.closest('.rcard');if(c&&e.key==='Enter')openRide($('rList')._list[+c.dataset.n])});
$('rInfo').addEventListener('click',e=>{const b=e.target.closest('[data-r]');if(!b)return;const x=$('rInfo')._ride;
  if(b.dataset.r==='open'||b.dataset.r==='show')return openRide(x);
  if(b.dataset.r==='ddel'){
    if(b.dataset.sure!=='1'){b.dataset.sure='1';b.textContent='Tap again to delete';return}
    store.set('mm.ridden',ridden().filter(z=>z.id!==x.id));idb.set('trk:'+x.id,null);drawRidden();rSel=null;renderRides();
    $('rInfo').innerHTML=`<p class="hint">Deleted “${esc(x.name)}”.</p>`;rLine.setLatLngs([]);rCase.setLatLngs([]);return;
  }
  if(b.dataset.r==='rday'||b.dataset.r==='urday'){
    const n=+b.dataset.day;let r=ridden();
    if(b.dataset.r==='rday'){const t=trips().find(t=>t.id===x.id);if(!t||!t.line)return;
      const seg=daySplit(t.wps,decode(t.line,5),t.time||0,t.dist||0).find(d=>d.day===n);if(!seg)return;
      r.push({id:newId(),planId:t.id,day:n,name:`${t.name}, day ${n}`,date:Date.now(),line:packLine(seg.coords,3000),dist:seg.dist})}
    else r=r.filter(z=>!(z.planId===x.id&&z.day===n));
    store.set('mm.ridden',r);drawRidden();renderRides();previewRide({...x});
    if(b.dataset.r==='rday'&&!map.hasLayer(riddenLayer))riddenLayer.addTo(map);
    return;
  }
  if(b.dataset.r==='ride'||b.dataset.r==='unride'){
    let r=ridden();
    if(b.dataset.r==='ride'){const t=trips().find(t=>t.id===x.id);if(!t||!t.line)return;
      r.push({id:newId(),planId:t.id,name:t.name,date:Date.now(),line:t.line,dist:t.dist||0})}
    else r=r.filter(z=>!(z.planId===x.id&&!z.day));
    store.set('mm.ridden',r);drawRidden();renderRides();previewRide({...x});
    if(b.dataset.r==='ride'&&!map.hasLayer(riddenLayer))riddenLayer.addTo(map);
    return;
  }
  if(b.dataset.r==='del'){
    if(b.dataset.sure!=='1'){b.dataset.sure='1';b.textContent='Tap again to delete';return}
    const t=trips();const k=t.findIndex(r=>r.id===x.id);if(k>=0){t.splice(k,1);saveTrips(t)}if(x.id===curId){curId=null;dirty=true;persistState()}
    rSel=null;renderRides();renderTrips();$('rInfo').innerHTML=`<p class="hint">Deleted “${esc(x.name)}”.</p>`;rLine.setLatLngs([]);rCase.setLatLngs([]);
  }});
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!$('rides').hidden)closeRides()});

// ---------- GPX ----------
function gpx(){
  const name=$('tname').value.trim()||'MotoMaps trip';
  const x=s=>esc(s);
  const rte=wps.map((w,i)=>`    <rtept lat="${w.lat.toFixed(6)}" lon="${w.lng.toFixed(6)}"><name>${x(w.name||labelOf(i))}</name>${isNight(i)?'<type>overnight</type>':''}</rtept>`).join('\n');
  const trk=routeCoords.map(c=>`      <trkpt lat="${c[0].toFixed(6)}" lon="${c[1].toFixed(6)}"/>`).join('\n');
  return `<?xml version="1.0" encoding="UTF-8"?>
<gpx version="1.1" creator="MotoMaps" xmlns="http://www.topografix.com/GPX/1/1">
  <metadata><name>${x(name)}</name></metadata>
  <rte>
    <name>${x(name)}</name>
${rte}
  </rte>
  <trk>
    <name>${x(name)}</name>
    <trkseg>
${trk}
    </trkseg>
  </trk>
</gpx>
`;
}
$('bGpx').onclick=()=>{
  if(wps.length<2){msg('Plan a route first.');return}
  const blob=new Blob([gpx()],{type:'application/gpx+xml'});
  const a=document.createElement('a');a.href=URL.createObjectURL(blob);
  a.download=(($('tname').value.trim()||'motomaps-trip').replace(/[^\w\- ]+/g,'').replace(/\s+/g,'-'))+'.gpx';
  document.body.append(a);a.click();a.remove();setTimeout(()=>URL.revokeObjectURL(a.href),2000);
  msg('GPX downloaded. It has your via points as a route and the full line as a track.');
};
$('bImp').onclick=async()=>{if(await guardUnsaved())$('fImp').click()};
$('fImp').onchange=async e=>{
  const f=e.target.files[0];if(!f)return;
  const doc=new DOMParser().parseFromString(await f.text(),'application/xml');
  // Files from other apps often hold a few waypoints plus hundreds of route points: use the smaller set as pins
  const rp=[...doc.getElementsByTagName('rtept')],wp=[...doc.getElementsByTagName('wpt')];
  let pts=[rp,wp].filter(a=>a.length>=2).sort((a,b)=>a.length-b.length)[0]||[];
  const MAXP=40;
  if(pts.length>MAXP){const all=pts;pts=Array.from({length:MAXP},(_,k)=>all[Math.round(k*(all.length-1)/(MAXP-1))]);pts.sampled=all.length}
  if(!pts.length){const tp=[...doc.getElementsByTagName('trkpt')];if(tp.length>=2){const n=Math.min(10,tp.length);pts=Array.from({length:n},(_,k)=>tp[Math.round(k*(tp.length-1)/(n-1))])}}
  if(pts.length<2){msg('That GPX file has no usable points.');return}
  wps=pts.map(p=>({lat:+p.getAttribute('lat'),lng:+p.getAttribute('lon'),name:p.getElementsByTagName('name')[0]?.textContent||'',...(p.getElementsByTagName('type')[0]?.textContent==='overnight'?{night:true}:{})}));
  openS=openE=false;wps.forEach(w=>{if(!w.name)nameIt(w)});
  const n=doc.getElementsByTagName('name')[0]?.textContent;$('tname').value=n||'';curId=null;
  changed();fit();msg(`Imported ${wps.length} points${pts.sampled?` (spread evenly from ${pts.sampled})`:''}.`);e.target.value='';
};

// ---------- share link (hash) ----------
function saveHash(){
  // n = overnight stop, f = fuel stop, so shared links and refreshes keep them
  const h=wps.map(w=>w.lat.toFixed(5)+','+w.lng.toFixed(5)+(w.night||w.fuel?','+(w.night?'n':'')+(w.fuel?'f':''):'')).join(';');
  try{history.replaceState(null,'',h?'#r='+h+'&m='+mode:location.pathname)}catch{}
  store.set('mm.current',wps);
}
$('bLink').onclick=async()=>{
  saveHash();
  try{await navigator.clipboard.writeText(location.href);msg('Link copied. Anyone who opens MotoMaps with it sees this route.')}
  catch{msg('Copy failed. Copy the address bar instead.')}
};
let linkIsNew=false;
function loadInitial(){
  const m=location.hash.match(/r=([^&]+)(?:&m=(\w+))?/);
  if(m){
    const fromLink=decodeURIComponent(m[1]).split(';').map(s=>{const [a,b,fl='']=s.split(',');const w={lat:Number(a),lng:Number(b),name:''};
      if(fl.includes('n'))w.night=true;if(fl.includes('f'))w.fuel=true;return w}).filter(w=>isFinite(w.lat)&&isFinite(w.lng));
    if(m[2]&&['fast','short','nohwy','twisty'].includes(m[2])){mode=m[2]==='twisty'?'nohwy':m[2];document.querySelector(`input[name=mode][value=${mode}]`).checked=true}
    // A refresh of your own plan: the link matches what this browser already has, so keep
    // the place names, overnight and fuel stops, and which saved ride it is.
    const mine=store.get('mm.current',[]);
    const same=mine.length===fromLink.length&&mine.every((w,i)=>Math.abs(w.lat-fromLink[i].lat)<2e-5&&Math.abs(w.lng-fromLink[i].lng)<2e-5);
    if(same){wps=mine.map((w,i)=>({...w,...(fromLink[i].night?{night:true}:{}),...(fromLink[i].fuel?{fuel:true}:{})}));const r=curId&&trips().find(x=>x.id===curId);if(r)$('tname').value=r.name;else curId=null}
    else{wps=fromLink;wps.forEach(nameIt);curId=null;openS=openE=false;linkIsNew=true}
  }else{wps=store.get('mm.current',[]);const r=curId&&trips().find(x=>x.id===curId);if(r)$('tname').value=r.name;else curId=null}
}

{const d0=dirty;loadInitial();renderTrips();changed();dirty=linkIsNew?true:d0;persistState()}setTimeout(fit,100);
if(!wps.length)msg('Tip: search for your home town, or right-click the map to set your start.');

// ---------- accounts and cloud saving (only when the site has a Firebase config) ----------
// Saving a ride needs an account, so rides are never kept only in one browser where they could be lost.
// Planning still works without signing in; the plan in progress stays in this browser until it's saved.
async function requireSignIn(){
  if(!cloud||cloud.user)return true;
  const r=await ask({title:'Sign in to save your ride',text:'Rides are saved to your account, so they’re safe if your browser is cleared and you can open them on any device. Your plan stays here while you sign in.',buttons:[{label:'Cancel',v:null},{label:'Email me a link',v:'email'},{label:'Sign in with Google',v:'google',pri:1}]});
  if(!r)return false;
  if(r.v==='google'){
    try{await cloud.signInGoogle();return true}
    catch(e){if(e?.code!=='auth/popup-closed-by-user'&&e?.code!=='auth/cancelled-popup-request')msg('Google sign-in didn’t finish. Try again, or use the email link.');return false}
  }
  await emailLink();
  msg('Open the link in your email, then press Save ride again. Your plan will still be here.');
  return false;
}
async function emailLink(){
  const r=await ask({title:'Email me a sign-in link',text:'Type your email address. We’ll send a link: open it on this device and you’re signed in. No password needed.',input:'',buttons:[{label:'Cancel',v:null},{label:'Send link',v:'ok',pri:1}]});
  const email=r?.input.trim();if(!email)return;
  if(!/^\S+@\S+\.\S+$/.test(email)){$('acctMsg').textContent='That doesn’t look like an email address.';return}
  try{await cloud.sendLink(email);$('acctMsg').textContent=`Link sent to ${email}. Open it on this device to sign in (check spam if it’s not there in a minute).`}
  catch(e){console.warn(e);$('acctMsg').textContent='Couldn’t send the link. Check the address and try again.'}
}
function showAcct(u){
  $('acctOut').hidden=!!u;$('acctIn').hidden=!u;
  $('acctWho').textContent=u?`☁ Signed in as ${u.displayName||u.email||'you'}`:'';
  if(!u)$('acctMsg').textContent='';
}
const cloud=initCloud({
  getTrips:()=>store.get('mm.trips',[]),
  setLocal:t=>store.set('mm.trips',t),
  onChange:()=>{renderTrips();if(!$('rides').hidden)renderRides()},
  status:s=>{$('acctMsg').textContent=s},
  onUser:showAcct,
});
if(cloud){
  tripHooks.push(t=>cloud.push(t));
  $('acct').hidden=false;$('localNote').hidden=true;
  $('bSignG').onclick=()=>cloud.signInGoogle().catch(e=>{if(e?.code!=='auth/popup-closed-by-user'&&e?.code!=='auth/cancelled-popup-request')$('acctMsg').textContent='Google sign-in didn’t finish. Try again, or use the email link.'});
  $('bSignE').onclick=emailLink;
  $('bSignOut').onclick=async e=>{e.preventDefault();
    const r=await ask({title:'Sign out?',text:'Your saved rides stay safe in your account and come back when you sign in again. They’ll be removed from this browser.',buttons:[{label:'Cancel',v:null},{label:'Sign out',v:'ok',pri:1}]});
    if(r)await cloud.signOut();
  };
}
