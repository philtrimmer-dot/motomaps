// Copies the built single file to the repository root, where GitHub Pages serves it.
import { copyFileSync } from 'node:fs';
copyFileSync(new URL('../dist/index.html', import.meta.url), new URL('../index.html', import.meta.url));
console.log('index.html updated from dist/');
