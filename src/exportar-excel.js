'use strict';

const { createReadStream, createWriteStream } = require('node:fs');
const { Readable } = require('node:stream');
const { pipeline } = require('node:stream/promises');
const { workerData } = require('node:worker_threads');
const JSZip = require('jszip');
const { construirLibro } = require('./excel');

async function* leerFirma(ruta) {
  yield* createReadStream(ruta);
}

async function exportar({ firmados, grupos, firmasDir, archivo }) {
  const libro = await construirLibro(firmados, grupos, firmasDir);
  // ExcelJS genera los anclajes y las relaciones con imágenes vacías.
  // Después, el ZIP lee cada PNG solo cuando va a escribir esa entrada.
  const rutas = libro.media.map((imagen) => {
    const ruta = imagen.filename;
    delete imagen.filename;
    imagen.buffer = Buffer.alloc(0);
    return ruta;
  });
  const zip = await JSZip.loadAsync(await libro.xlsx.writeBuffer());
  for (const [indice, ruta] of rutas.entries()) {
    const nombre = `xl/media/image${indice + 1}.png`;
    if (!zip.file(nombre)) throw new Error('Falta una firma en la estructura del libro');
    zip.file(nombre, Readable.from(leerFirma(ruta), { objectMode: false }), { compression: 'STORE' });
  }

  await pipeline(
    zip.generateNodeStream({ streamFiles: true, compression: 'DEFLATE' }),
    createWriteStream(archivo, { mode: 0o600 })
  );
}

exportar(workerData).catch((error) => {
  // El proceso principal devuelve un mensaje de exportación al cliente.
  throw error;
});
