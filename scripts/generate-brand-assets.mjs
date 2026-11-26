// Re-export the owner-approved Tile N vector, without changing its geometry/colors.
// Usage: node scripts/generate-brand-assets.mjs [absolute path to sharp module]
import { createRequire } from 'node:module';
import { readFile, writeFile } from 'node:fs/promises';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { createHash } from 'node:crypto';

const require = createRequire(import.meta.url);
const sharp = require(process.argv[2] || 'sharp');
const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const source = 'app/src/desktopMain/composeResources/drawable/nemessixpaste_tray.svg';
const svg = await readFile(resolve(root, source));
const pngs = new Map();
for (const size of [16, 24, 32, 48, 64, 128, 256, 512, 1024]) {
  pngs.set(size, await sharp(svg, { density: 72 * size / 20 })
    .resize(size, size).png().toBuffer());
}

const sizes = [16, 24, 32, 48, 64, 128, 256];
const header = Buffer.alloc(6 + sizes.length * 16);
header.writeUInt16LE(1, 2);
header.writeUInt16LE(sizes.length, 4);
let offset = header.length;
for (const [index, size] of sizes.entries()) {
  const at = 6 + index * 16;
  header[at] = header[at + 1] = size === 256 ? 0 : size;
  header.writeUInt16LE(1, at + 4);
  header.writeUInt16LE(32, at + 6);
  header.writeUInt32LE(pngs.get(size).length, at + 8);
  header.writeUInt32LE(offset, at + 12);
  offset += pngs.get(size).length;
}
const ico = Buffer.concat([header, ...sizes.map(size => pngs.get(size))]);
const chunks = [];
for (const [type, size] of [
  ['icp4', 16], ['icp5', 32], ['icp6', 64], ['ic07', 128], ['ic08', 256],
  ['ic09', 512], ['ic10', 1024], ['ic11', 32], ['ic12', 64], ['ic13', 256], ['ic14', 512],
]) {
  const chunk = Buffer.alloc(8);
  chunk.write(type);
  chunk.writeUInt32BE(8 + pngs.get(size).length, 4);
  chunks.push(chunk, pngs.get(size));
}
const icnsHeader = Buffer.alloc(8);
icnsHeader.write('icns');
icnsHeader.writeUInt32BE(8 + chunks.reduce((n, b) => n + b.length, 0), 4);
const outputs = {
  'app/src/desktopMain/composeResources/drawable/application_icon.png': pngs.get(1024),
  'app/src/desktopMain/resources/branding/NemessixPaste.ico': ico,
  'app/src/desktopMain/resources/branding/NemessixPaste.icns': Buffer.concat([icnsHeader, ...chunks]),
};
const hash = bytes => createHash('sha256').update(bytes).digest('hex');
for (const [path, bytes] of Object.entries(outputs)) await writeFile(resolve(root, path), bytes);
const manifest = {
  source, sourceSha256: hash(svg), renderer: { sharp: sharp.versions.sharp, vips: sharp.versions.vips },
  ownerApproval: '2026-09-09: 是的，应该统一，任何地方',
  scope: 'Asset exports only; native runtime and UIOS release verification remain separate.',
  outputs: Object.fromEntries(Object.entries(outputs).map(([path, bytes]) => [path, { bytes: bytes.length, sha256: hash(bytes) }])),
};
await writeFile(resolve(root, 'app/src/desktopMain/resources/branding/manifest.json'), JSON.stringify(manifest, null, 2) + '\n');
console.log(JSON.stringify(manifest, null, 2));
