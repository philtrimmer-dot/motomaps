import { describe, it, expect } from 'vitest';
import { hav, havA, curviness, spurLen, backFrom } from '../web/src/core/geo.js';
import { decode, packLine } from '../web/src/core/polyline.js';
import { trackStats } from '../web/src/core/track.js';
import { fmtDist, fmtTime, esc } from '../web/src/core/format.js';
import { HWY } from '../web/src/core/highways.js';

describe('distances', () => {
  it('Hamilton to Raglan is about 37 km in a straight line', () => {
    const d = hav({ lat: -37.787, lng: 175.279 }, { lat: -37.802, lng: 174.873 });
    expect(d / 1000).toBeGreaterThan(35);
    expect(d / 1000).toBeLessThan(37);
  });
  it('array and object versions agree', () => {
    const a = [-39.06, 174.08], b = [-39.93, 175.05];
    expect(havA(a, b)).toBeCloseTo(hav({ lat: a[0], lng: a[1] }, { lat: b[0], lng: b[1] }), 3);
  });
});

describe('route shape', () => {
  it('a straight line has no twistiness', () => {
    const line = Array.from({ length: 50 }, (_, i) => [-38 + i * 0.001, 175]);
    expect(curviness(line)).toBe(0);
  });
  it('a zigzag is twisty', () => {
    const zig = Array.from({ length: 50 }, (_, i) => [-38 + i * 0.001, 175 + (i % 2) * 0.001]);
    expect(curviness(zig)).toBeGreaterThan(100);
  });
  it('spots a route that rides out to a via point and back the same way', () => {
    const inc = Array.from({ length: 11 }, (_, i) => [-38 + i * 0.001, 175]);
    const out = inc.slice().reverse().slice(0, 6).concat([[-38.005, 175.01]]);
    expect(spurLen(inc, out)).toBeGreaterThan(400);
  });
  it('no spur when the route carries on forward', () => {
    const inc = Array.from({ length: 11 }, (_, i) => [-38 + i * 0.001, 175]);
    const out = Array.from({ length: 11 }, (_, i) => [-37.99 + i * 0.001, 175]);
    expect(spurLen(inc, out)).toBe(0);
  });
  it('walks back along a line by distance', () => {
    const c = Array.from({ length: 11 }, (_, i) => [-38 + i * 0.001, 175]);
    expect(backFrom(c, 250)).toEqual(c[7]);
  });
});

describe('saved route lines', () => {
  it('pack and unpack keep points within a metre', () => {
    const c = [[-37.78712, 175.27934], [-37.80001, 175.1], [-38.1, 174.9]];
    const back = decode(packLine(c), 5);
    back.forEach((p, i) => expect(havA(p, c[i])).toBeLessThan(1));
  });
  it('thins long lines to the limit but keeps both ends', () => {
    const c = Array.from({ length: 5000 }, (_, i) => [-38 + i * 0.0001, 175]);
    const back = decode(packLine(c, 600), 5);
    expect(back.length).toBeLessThanOrEqual(601);
    expect(havA(back.at(-1), c.at(-1))).toBeLessThan(1);
    expect(havA(back[0], c[0])).toBeLessThan(1);
  });
  it('an empty route packs to nothing', () => {
    expect(packLine([])).toBe('');
  });
});

describe('ride stats from a recorded track', () => {
  const t0 = Date.parse('2026-12-01T00:00:00Z');
  const ride = Array.from({ length: 600 }, (_, i) => [-38 + i * 0.0002, 175, 100 + i * 0.1, t0 + i * 1000]);
  it('works out speed and time', () => {
    const s = trackStats(ride);
    expect(s.elapsed).toBe(599);
    expect(Math.round(s.avg)).toBe(80);
    expect(Math.round(s.max)).toBe(80);
  });
  it('counts climbing but ignores small GPS wobble', () => {
    const wobble = ride.map((p, i) => [p[0], p[1], 100 + (i % 2), p[3]]);
    expect(trackStats(wobble).climb).toBe(0);
    expect(Math.round(trackStats(ride).climb)).toBeGreaterThan(55);
  });
  it('a stop does not lower the moving average', () => {
    const stopped = ride.concat(Array.from({ length: 300 }, (_, i) => [ride.at(-1)[0], 175, 160, ride.at(-1)[3] + (i + 1) * 1000]));
    const s = trackStats(stopped);
    expect(Math.round(s.avg)).toBe(80);
    expect(s.elapsed).toBe(899);
  });
  it('a track without times still gives climbing', () => {
    const s = trackStats(ride.map(p => [p[0], p[1], p[2], null]));
    expect(s.moving).toBeUndefined();
    expect(s.climb).toBeGreaterThan(50);
  });
});

describe('formatting', () => {
  it('kilometres', () => {
    expect(fmtDist(5400)).toBe('5.4 km');
    expect(fmtDist(123456)).toBe('123 km');
  });
  it('ride time', () => {
    expect(fmtTime(45 * 60)).toBe('45 min');
    expect(fmtTime(2 * 3600 + 5 * 60)).toBe('2h 05m');
    expect(fmtTime(3599)).toBe('1h 00m');
    expect(fmtTime(2 * 3600 - 10)).toBe('2h 00m');
  });
  it('escapes text for the page', () => {
    expect(esc('<b>"Tom\'s"</b>')).toBe('&lt;b&gt;&quot;Tom&#39;s&quot;&lt;/b&gt;');
  });
});

describe('state highway names', () => {
  it.each(['State Highway 22', 'SH 1', 'SH4', 'Highway 3'])('%s is a state highway', n => expect(HWY.test(n)).toBe(true));
  it.each(['Kawhia Road', 'Te Mata Road', 'Highwater Lane'])('%s is not', n => expect(HWY.test(n)).toBe(false));
});

import { dayRanges, splitLineAt, daySplit } from '../web/src/core/days.js';
describe('multi-day rides', () => {
  const W = (night = []) => [0, 1, 2, 3, 4].map(i => ({ lat: -38 + i * 0.1, lng: 175, night: night.includes(i) }));
  it('one day when there are no overnight stops', () => {
    expect(dayRanges(W())).toEqual([{ from: 0, to: 4 }]);
  });
  it('overnight stops split the ride into days', () => {
    expect(dayRanges(W([1, 3]))).toEqual([{ from: 0, to: 1 }, { from: 1, to: 3 }, { from: 3, to: 4 }]);
  });
  it('a flag on the start or end does not add a day', () => {
    expect(dayRanges(W([0, 4]))).toHaveLength(1);
  });
  it('cuts the route line at each stop', () => {
    const line = Array.from({ length: 41 }, (_, i) => [-38 + i * 0.01, 175]);
    const parts = splitLineAt(line, [[-37.9, 175], [-37.7, 175]]);
    expect(parts.map(p => p.length)).toEqual([11, 21, 11]);
  });
  it('shares distance and time between days', () => {
    const line = Array.from({ length: 41 }, (_, i) => [-38 + i * 0.01, 175]);
    const d = daySplit(W([1]), line, 4000);
    expect(d).toHaveLength(2);
    expect(Math.round(d[0].time + d[1].time)).toBe(4000);
    expect(d[0].dist / (d[0].dist + d[1].dist)).toBeCloseTo(0.25, 2);
  });
  it('day distances add up to the routed distance', () => {
    const line = Array.from({ length: 41 }, (_, i) => [-38 + i * 0.01, 175]);
    const d = daySplit(W([1]), line, 4000, 100000);
    expect(Math.round(d[0].dist + d[1].dist)).toBe(100000);
  });
});
