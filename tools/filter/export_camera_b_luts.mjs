// Rebuild Android's compact lookup metadata and the six SDK tables that aren't shipped as RGB8.
// Run from the project root with Linux Node 24+ when the workspace is in WSL.
import fs from 'node:fs';
import path from 'node:path';
import { registerHooks } from 'node:module';
import { fileURLToPath, pathToFileURL } from 'node:url';

const sdk = path.resolve('modules/camera-b-sdk');
const output = path.resolve('app/src/main/assets/camera-b-native');
fs.mkdirSync(output, { recursive: true });
registerHooks({
  resolve(specifier, context, next) {
    if (specifier.startsWith('.') && context.parentURL && !path.extname(specifier)) {
      const file = fileURLToPath(new URL(specifier + '.ts', context.parentURL));
      if (fs.existsSync(file)) return next(pathToFileURL(file).href, context);
    }
    return next(specifier, context);
  },
});
const moduleAt = rel => import(pathToFileURL(path.join(sdk, 'src/color', rel)).href);
const { generateLut } = await moduleAt('rendering/lut/LutGenerator.ts');
const { FILTER_PRESETS } = await moduleAt('recommendation/filterLibrary.ts');
const { parseCube } = await moduleAt('library/adapters/cube.ts');
const catalog = {};
function generated(id, name, lut, internal) {
  fs.writeFileSync(path.join(output, id + '.rgb'), lut.data);
  catalog[id] = { name, size: lut.size, path: `camera-b-native/${id}.rgb`, internal };
}
for (const preset of FILTER_PRESETS) {
  if (preset.presetId !== 'standard') generated(preset.presetId, preset.name, generateLut(preset), true);
}
for (const manifest of ['manifest.json', 'gpuimage.json']) {
  const entries = JSON.parse(fs.readFileSync(path.join(sdk, 'src/color/library/assets', manifest), 'utf8'));
  for (const entry of entries) {
    const asset = path.basename(entry.assetPath);
    if (entry.assetFormat === 'rgb8') {
      catalog[entry.id] = { name: entry.name, size: entry.size, path: `camera-b/assets/luts/${asset}`, internal: false };
    } else if (entry.assetFormat === 'cube') {
      const text = fs.readFileSync(path.join(sdk, 'assets/luts', asset), 'utf8');
      generated(entry.id, entry.name, parseCube(text, entry.size), false);
    } else throw Error('Unsupported LUT format: ' + entry.assetFormat);
  }
}
fs.writeFileSync(path.join(output, 'catalog.json'), JSON.stringify(catalog, null, 2) + '\n');
