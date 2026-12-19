# MotoMaps

A motorcycle ride planner for New Zealand.

Live version: https://philtrimmer-dot.github.io/motomaps/

- Plan rides with Fastest, Shortest or No highways routing (Valhalla, OpenStreetMap data)
- Gravel roads, fuel stations, NZTA road information and roads-you've-ridden layers
- Save rides like documents, see planned and completed rides, import and export GPX

## How the project is laid out

| Path | What it is |
| --- | --- |
| `web/index.html` | The page markup |
| `web/src/app.js` | The planner: map, routing, layers, rides, panels |
| `web/src/core/` | Shared logic with no page code: distances, route lines, ride stats, formatting, state highway names |
| `web/src/styles.css` | MotoMaps' look |
| `tests/` | Automatic tests for `web/src/core` |
| `android/` | The Android riding app (offline navigation). See `android/README.md` |
| `index.html` | The built single-file app that GitHub Pages serves (made by `npm run build`, don't edit by hand) |
| `config.js` | Mapbox public token for the hosted version, restricted in Mapbox to this web address |

## Working on it

```
npm install
npm run dev     # live preview while editing
npm test        # automatic tests
npm run lint    # catches undefined names and similar mistakes
npm run build   # builds the single file and copies it to index.html
```

Opened straight from a computer, the built `index.html` works without `config.js` and asks for your own Mapbox token.
