// Multi-day rides: a via point marked as an overnight stop ends one day and starts the next.
import { havA } from './geo.js';

// Waypoint index ranges for each day, e.g. [{from:0,to:3},{from:3,to:6}].
// Only via points can be overnight stops; a flag on the start or end is ignored.
export function dayRanges(wps) {
  const out = [];
  let from = 0;
  for (let i = 1; i < wps.length - 1; i++) {
    if (wps[i].night) { out.push({ from, to: i }); from = i; }
  }
  if (wps.length >= 2) out.push({ from, to: wps.length - 1 });
  return out;
}

// Cut a route line where it passes each stop, searching forward so a route that
// passes near a stop twice is cut at the right place.
export function splitLineAt(coords, stops) {
  const parts = [];
  let start = 0;
  for (const s of stops) {
    let best = start, bd = Infinity;
    for (let i = start; i < coords.length; i++) {
      const d = (coords[i][0] - s[0]) ** 2 + (coords[i][1] - s[1]) ** 2;
      if (d < bd) { bd = d; best = i; }
    }
    parts.push(coords.slice(start, best + 1));
    start = best;
  }
  parts.push(coords.slice(start));
  return parts;
}

export function lineLength(c) {
  let m = 0;
  for (let i = 1; i < c.length; i++) m += havA(c[i - 1], c[i]);
  return m;
}

// Each day's piece of the route, with its share of the routed distance and ride time.
export function daySplit(wps, coords, totalTime = 0, totalDist = 0) {
  const days = dayRanges(wps);
  if (days.length < 2 || coords.length < 2) return [];
  const stops = days.slice(0, -1).map(d => [wps[d.to].lat, wps[d.to].lng]);
  const parts = splitLineAt(coords, stops);
  const lens = parts.map(lineLength), total = lens.reduce((a, b) => a + b, 0) || 1;
  return days.map((d, n) => ({ day: n + 1, from: d.from, to: d.to, coords: parts[n], dist: totalDist ? totalDist * lens[n] / total : lens[n], time: totalTime * lens[n] / total }));
}
