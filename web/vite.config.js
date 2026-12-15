import { defineConfig } from 'vite';
import { viteSingleFile } from 'vite-plugin-singlefile';

// Builds one self-contained index.html (styles, Leaflet and app code inlined),
// so it can be hosted on GitHub Pages or opened straight from Downloads.
export default defineConfig({
  root: new URL('.', import.meta.url).pathname,
  base: './',
  plugins: [viteSingleFile()],
  build: { outDir: '../dist', emptyOutDir: true, target: 'es2020' },
});
