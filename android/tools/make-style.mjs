// Builds app/src/main/assets/style.json, the map style for the offline NZ map.
// Run: npm install --no-save @protomaps/basemaps && node make-style.mjs
import { layers, namedFlavor } from '@protomaps/basemaps';
import { writeFileSync } from 'node:fs';

const fixFonts = (v) => {
  if (Array.isArray(v) && v[0] === 'case') {
    // Pick the non-Devanagari fallback: NZ names are Latin script.
    return v[v.length - 1][1] ? v[v.length - 1][1] : ['Noto Sans Regular'];
  }
  return v;
};

const L = layers('protomaps', namedFlavor('light'), { lang: 'en' }).map((l) => {
  if (l.layout && l.layout['text-font']) l.layout['text-font'] = fixFonts(l.layout['text-font']);
  return l;
});

const style = {
  version: 8,
  name: 'MotoMaps offline',
  glyphs: 'asset://fonts/{fontstack}/{range}.pbf',
  sprite: 'asset://sprites/light',
  sources: {
    protomaps: {
      type: 'vector',
      url: '{{MAP_URL}}',
      attribution: '© OpenStreetMap contributors · Protomaps',
    },
  },
  layers: L,
};
const out = new URL('../app/src/main/assets/style.json', import.meta.url);
writeFileSync(out, JSON.stringify(style));
console.log('wrote', out.pathname, L.length, 'layers');
