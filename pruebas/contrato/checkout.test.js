'use strict';

const assert = require('node:assert/strict');
const { execFileSync } = require('node:child_process');
const fs = require('node:fs/promises');
const os = require('node:os');
const path = require('node:path');
const { test } = require('node:test');

test('La receta del APK conserva LF con core.autocrlf=true', async (t) => {
  const temporal = await fs.mkdtemp(path.join(os.tmpdir(), 'firmas-checkout-'));
  t.after(() => fs.rm(temporal, { recursive: true, force: true }));
  const cwd = path.resolve(__dirname, '../..');
  const receta = 'android/construir.sh';
  execFileSync('git', ['-c', 'core.autocrlf=true', 'checkout-index', '--prefix=' + temporal + '/', receta], { cwd });
  const contenido = await fs.readFile(path.join(temporal, receta), 'utf8');
  assert.ok(!contenido.includes('\r'), 'La receta montada por Docker debe tener saltos LF');
  execFileSync('bash', ['-e', '-c', contenido.split('\n')[1]], { cwd: temporal });
});
