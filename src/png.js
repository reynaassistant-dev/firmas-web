'use strict';

const { inflateSync } = require('node:zlib');
const { PNG } = require('pngjs');

const canalesPorTipo = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 };
const profundidadesPorTipo = {
  0: [1, 2, 4, 8, 16], 2: [8, 16], 3: [1, 2, 4, 8], 4: [8, 16], 6: [8, 16],
};
const pasadasAdam7 = [
  [0, 0, 8, 8], [4, 0, 8, 8], [0, 4, 4, 8], [2, 0, 4, 4],
  [0, 2, 2, 4], [1, 0, 2, 2], [0, 1, 1, 2],
];

function validarPng(png, admiteEntrelazado = false) {
  if (png.readUInt32BE(8) !== 13 || png.toString('ascii', 12, 16) !== 'IHDR') {
    throw new Error('Cabecera PNG no válida');
  }
  const ancho = png.readUInt32BE(16);
  const alto = png.readUInt32BE(20);
  const profundidad = png[24];
  const tipoColor = png[25];
  const canales = canalesPorTipo[tipoColor];
  const entrelazado = png[28];
  if (!ancho || !alto || ancho * alto > 8_000_000 || !profundidadesPorTipo[tipoColor]?.includes(profundidad) ||
      png[26] !== 0 || png[27] !== 0 ||
      (entrelazado !== 0 && !(admiteEntrelazado && entrelazado === 1))) {
    throw new Error('Formato PNG fuera de rango');
  }

  const bloques = [];
  let fin = false;
  for (let inicio = 33; inicio + 12 <= png.length;) {
    const longitud = png.readUInt32BE(inicio);
    const siguiente = inicio + 12 + longitud;
    const tipo = png.toString('ascii', inicio + 4, inicio + 8);
    if (siguiente > png.length || tipo === 'IHDR') throw new Error('Bloque PNG no válido');
    if (tipo === 'IDAT') bloques.push(png.subarray(inicio + 8, siguiente - 4));
    if (tipo === 'IEND') {
      fin = longitud === 0 && siguiente === png.length;
      break;
    }
    inicio = siguiente;
  }
  if (!fin || !bloques.length) throw new Error('PNG incompleto');

  // Cada fila de cada pasada comienza con un byte de filtro.
  const pasadas = entrelazado ? pasadasAdam7 : [[0, 0, 1, 1]];
  let esperado = 0;
  for (const [x, y, pasoX, pasoY] of pasadas) {
    if (x >= ancho || y >= alto) continue;
    const columnas = Math.ceil((ancho - x) / pasoX);
    const filas = Math.ceil((alto - y) / pasoY);
    esperado += filas * (1 + Math.ceil(columnas * canales * profundidad / 8));
  }

  const comprimido = Buffer.concat(bloques);
  const { buffer, engine } = inflateSync(comprimido, { maxOutputLength: esperado, info: true });
  if (buffer.length !== esperado || engine.bytesWritten !== comprimido.length) {
    throw new Error('Datos PNG incompletos o sobrantes');
  }
  // Comprueba CRC, paleta y filtros después de verificar el flujo zlib completo.
  PNG.sync.read(png);
}

module.exports = { validarPng };
