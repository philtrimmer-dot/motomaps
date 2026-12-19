// Downloads every fuel station in New Zealand from OpenStreetMap (via Overpass) into data/fuel-nz.json.
// Run weekly by .github/workflows/fuel.yml so MotoMaps can show fuel stations instantly
// instead of asking the busy public Overpass servers each time.
import { writeFileSync, mkdirSync } from 'node:fs';

const SERVERS = [
  'https://overpass-api.de/api/interpreter',
  'https://overpass.private.coffee/api/interpreter',
  'https://overpass.kumi.systems/api/interpreter',
  'https://maps.mail.ru/osm/tools/overpass/api/interpreter',
];
const KEEP = ['name', 'brand', 'opening_hours', 'fuel:octane_91', 'fuel:octane_95', 'fuel:octane_98', 'fuel:octane_100', 'fuel:diesel', 'fuel:lpg', 'fuel:e10'];
const query = '[out:json][timeout:180];area["ISO3166-1"="NZ"][admin_level=2]->.nz;nwr["amenity"="fuel"](area.nz);out center tags;';

let data = null;
for (const url of SERVERS) {
  try {
    const r = await fetch(url, { method: 'POST', body: 'data=' + encodeURIComponent(query), headers: { 'content-type': 'application/x-www-form-urlencoded', 'user-agent': 'MotoMaps fuel cache (GitHub Actions)' } });
    if (!r.ok) { console.warn(url, r.status); continue; }
    data = await r.json();
    if (data.elements?.length) break;
  } catch (e) { console.warn(url, e.message); }
}
if (!data?.elements?.length) { console.error('No server returned fuel stations'); process.exit(1); }

const out = data.elements.map(e => {
  const lat = e.lat ?? e.center?.lat, lon = e.lon ?? e.center?.lon;
  if (lat == null) return null;
  const tags = {};
  for (const k of KEEP) if (e.tags?.[k]) tags[k] = e.tags[k];
  return { type: e.type, id: e.id, lat: +lat.toFixed(6), lon: +lon.toFixed(6), tags };
}).filter(Boolean).sort((a, b) => (a.type + a.id).localeCompare(b.type + b.id));

if (out.length < 500) { console.error(`Only ${out.length} stations, not replacing the file`); process.exit(1); }
mkdirSync(new URL('../data/', import.meta.url), { recursive: true });
writeFileSync(new URL('../data/fuel-nz.json', import.meta.url), JSON.stringify({ updated: new Date().toISOString(), count: out.length, stations: out }));
console.log(`Saved ${out.length} fuel stations`);
