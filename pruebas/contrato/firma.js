'use strict';

const assert = require('node:assert/strict');

function post(cuerpo) {
  return {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(cuerpo),
  };
}

async function json(pedir, ruta, estado = 200, opciones) {
  const respuesta = await pedir(ruta, opciones);
  assert.equal(respuesta.status, estado, ruta);
  assert.match(respuesta.headers.get('content-type'), /^application\/json/);
  return respuesta.json();
}

const alta = (pedir, cuerpo) => json(pedir, '/api/movimientos', 201, post(cuerpo));
const firmar = (pedir, id, cuerpo, estado = 200) =>
  json(pedir, `/api/movimientos/${id}/firmar`, estado, post(cuerpo));
// En el servidor con roles, cada petición usa el cliente de su propio perfil.
module.exports = async function comprobarFirma({ operar, tablet, administrar, rapida, detallada, turnoUnico }) {
  const pngEmpleado = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAQAAABeK7cBAAAADUlEQVR4nGPg/8/AAAADPgEPpjFeOQAAAABJRU5ErkJggg==',
    'base64'
  );
  const pngAlmacenista = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAQAAABeK7cBAAAADUlEQVR4nGNgYHD7DwABkAFGdxMcdAAAAABJRU5ErkJggg==',
    'base64'
  );
  const dosFirmas = {
    firmaEmpleado: 'data:image/png;base64,' + pngEmpleado.toString('base64'),
    firmaResponsable: 'data:image/png;base64,' + pngAlmacenista.toString('base64'),
  };

  assert.equal(await json(tablet, '/api/activo'), null);
  const enEspera = await alta(operar, detallada);
  const activo = await json(tablet, '/api/activo');
  assert.equal(activo.id, enEspera.id);
  assert.equal(activo.declaracion, detallada.declaracion);
  assert.equal((await json(tablet, '/api/activo')).id, activo.id);
  const confirmado = await firmar(tablet, activo.id, dosFirmas);
  assert.equal(confirmado.id, activo.id);
  assert.equal(confirmado.estado, 'firmado');
  assert.ok(confirmado.firmado_en);
  assert.equal(await json(tablet, '/api/activo'), null);
  const siguiente = await alta(operar, rapida);
  const conflicto = await firmar(tablet, activo.id, dosFirmas, turnoUnico ? 409 : 400);
  if (turnoUnico) {
    assert.equal(conflicto.codigo, 'ESTADO_INCOMPATIBLE');
    const estado = await json(tablet, `/api/movimientos/${activo.id}/estado`);
    assert.equal(estado.id, activo.id);
    assert.equal(estado.estado, 'firmado');
    assert.equal(estado.firmado_en, confirmado.firmado_en);
  }
  assert.equal((await json(tablet, '/api/activo')).id, siguiente.id);
  for (const [url, esperado] of [
    [confirmado.firmaEmpleadoUrl, pngEmpleado], [confirmado.firmaResponsableUrl, pngAlmacenista],
  ]) {
    const archivo = await administrar(url);
    assert.equal(archivo.status, 200);
    assert.deepEqual(Buffer.from(await archivo.arrayBuffer()), esperado);
  }
};
