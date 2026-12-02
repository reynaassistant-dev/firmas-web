'use strict';

const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { createReadStream, readFileSync } = require('node:fs');
const { mkdtemp, rm } = require('node:fs/promises');
const { tmpdir } = require('node:os');
const { pipeline } = require('node:stream/promises');
const { Worker } = require('node:worker_threads');
const compression = require('compression');
const express = require('express');
const store = require('./src/db');
const auth = require('./src/auth');
const { construirPdf } = require('./src/pdf');

const app = express();
const PUERTO = Number(process.env.PORT || 3000);
const operacionWeb = process.env.RETIRAR_OPERACION_WEB !== '1';
const publico = path.join(__dirname, 'public');

function soloOperacionWeb(req, res, next) {
  if (operacionWeb) return next();
  res.status(404).json({ codigo: 'RUTA_RETIRADA', error: 'La operación web está deshabilitada' });
}

app.use(express.json({ limit: '8mb' }));      // las firmas viajan como data URL PNG

// La puerta va antes que los estaticos: si no, /firmar y el CSS se servirian sin pasar por ella.
auth.instalar(app);

app.get('/', (req, res) => res.redirect('/registros'));
const vistas = path.join(__dirname, 'src', 'vistas');
const panel = readFileSync(path.join(vistas, 'registros.html'), 'utf8')
  .replace('="OPERACION_WEB"', `="${operacionWeb}"`)
  .replaceAll('="CLASE_OPERACION"', operacionWeb ? '=""' : '="oculto"');
app.get(['/registros', '/registros.html'], (req, res) => res.type('html').send(panel));
if (operacionWeb) {
  app.get(['/rapida', '/index', '/index.html'], (req, res) => res.sendFile(path.join(vistas, 'index.html')));
  app.get(['/detallada', '/detallada.html'], (req, res) => res.sendFile(path.join(vistas, 'detallada.html')));
  app.get(['/firmar', '/firmar.html'], (req, res) => res.sendFile(path.join(vistas, 'firmar.html')));
}
app.use(express.static(publico, { index: false }));
app.use('/firmas', express.static(store.FIRMAS_DIR));

// ------------------------------------------------------- avisos en vivo (SSE)
const clientes = new Set();

function avisar(evento, datos) {
  const carga = `event: ${evento}\ndata: ${JSON.stringify(datos ?? null)}\n\n`;
  for (const res of clientes) res.write(carga);
}

app.get('/api/eventos', soloOperacionWeb, (req, res) => {
  res.writeHead(200, {
    'Content-Type': 'text/event-stream',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
    'X-Accel-Buffering': 'no',
  });
  // Relleno inicial: algunos proxies (Cloudflare entre ellos) retienen la respuesta
  // hasta juntar unos kilobytes. Estos bytes de comentario la empujan fuera.
  res.write(':' + ' '.repeat(2048) + '\n\n');
  res.write('retry: 3000\n\n');
  clientes.add(res);

  // El latido es un evento con nombre y no un comentario: EventSource descarta los
  // comentarios, y el cliente necesita ver senales para distinguir un flujo vivo de
  // uno que se quedo atascado en un proxy.
  const latir = () => res.write('event: latido\ndata: {}\n\n');
  latir();
  const latido = setInterval(latir, 8000);
  req.on('close', () => {
    clearInterval(latido);
    clientes.delete(res);
    res.end();
  });
});

// ------------------------------------------------------------------- API
function manejar(fn) {
  return async (req, res) => {
    try {
      await fn(req, res);
    } catch (err) {
      console.error(err);
      res.status(400).json({ error: err.message });
    }
  };
}

app.get('/api/activo', soloOperacionWeb, (req, res) => res.json(store.activo()));

app.get('/api/movimientos', (req, res) => res.json(store.listar()));

// El panel pide todos los grupos. La consulta sin parámetros conserva su límite.
const inicioHistorial = randomUUID();
const cambiosLocales = store.db.prepare('SELECT total_changes()').pluck();
const cambiosExternos = store.db.prepare('PRAGMA data_version').pluck();
app.get('/api/historial', compression(), (req, res) => {
  if (req.query.completo === '1') {
    const version = `W/"${inicioHistorial}-${cambiosLocales.get()}-${cambiosExternos.get()}"`;
    res.set({ ETag: version, 'Cache-Control': 'private, no-store' });
    res.vary('Accept-Encoding');
    if (req.get('If-None-Match') === version) return res.status(304).end();
    return res.json({ ...store.historial(-1), operacionWeb });
  }
  res.json(store.historial());
});

// Entregas firmadas con herramientas sin devolver: es la lista de la que se elige
// al registrar una devolucion.
app.get('/api/entregas-pendientes', soloOperacionWeb, (req, res) => res.json(store.entregasPendientes()));

app.post(
  '/api/movimientos',
  soloOperacionWeb,
  manejar((req, res) => {
    const { tipo } = req.body || {};
    if (!['ENTREGA', 'DEVOLUCION', 'CAMBIO'].includes(tipo)) {
      throw new Error('Tipo debe ser ENTREGA, DEVOLUCION o CAMBIO');
    }

    let herramientas = req.body.herramientas || [];
    if (!Array.isArray(herramientas)) throw new Error('La lista de herramientas no es válida');
    if (tipo === 'ENTREGA') {
      // En una entrega los datos se escriben a mano; en una devolucion o un cambio
      // salen de la entrega elegida, y de validarlos se encarga la capa de datos.
      if (!req.body.empleado || !String(req.body.empleado).trim()) {
        throw new Error('Falta el nombre del empleado');
      }
      herramientas = herramientas.filter((h) => h && String(h.descripcion || '').trim());
      if (herramientas.length === 0) throw new Error('Agregue al menos una herramienta');
    }

    const mov = store.crearYActivar({ ...req.body, herramientas });
    avisar('activo', mov);
    res.status(201).json(mov);
  })
);

app.post(
  '/api/movimientos/:id/firmar',
  soloOperacionWeb,
  manejar((req, res) => {
    const { firmaEmpleado, firmaResponsable } = req.body || {};
    if (!firmaEmpleado) throw new Error('Falta la firma del empleado');
    const mov = store.firmar(Number(req.params.id), firmaEmpleado, firmaResponsable || null);
    avisar('firmado', mov);
    avisar('activo', null);
    res.json(mov);
  })
);

app.post(
  '/api/movimientos/:id/cancelar',
  soloOperacionWeb,
  manejar((req, res) => {
    store.cancelar(Number(req.params.id));
    avisar('activo', null);
    res.json({ ok: true });
  })
);

// Comprobante de un solo registro: la entrega con sus devoluciones. El Excel sigue
// siendo la salida del histórico completo.
app.get(
  '/api/entregas/:id/pdf',
  manejar((req, res) => {
    const id = Number(req.params.id);
    const grupo = store.historial(1, id).grupos[0];
    if (!grupo) return res.status(404).json({ error: 'No existe ese registro' });

    res.setHeader('Content-Type', 'application/pdf');
    res.setHeader('Content-Disposition', `attachment; filename="${grupo.entrega.codigo}.pdf"`);
    construirPdf(grupo, res);
  })
);

const datosExcel = store.db.transaction(() => ({
  firmados: store.listar(-1).filter((m) => m.estado === 'firmado').reverse(),
  grupos: store.historial(-1).grupos,
}));

let exportando = false;
app.get('/api/export.xlsx', async (req, res) => {
  if (exportando) return res.status(503).json({ error: 'Ya se está exportando un Excel. Intente de nuevo.' });
  exportando = true;
  let carpeta;
  let hilo;
  const cancelar = () => {
    if (hilo) void hilo.terminate().catch(console.error);
  };
  res.once('close', cancelar);
  try {
    carpeta = await mkdtemp(path.join(tmpdir(), 'firmas-exportacion-'));
    if (res.destroyed) return;
    const archivo = path.join(carpeta, 'registro.xlsx');
    hilo = new Worker(require.resolve('./src/exportar-excel'), {
      workerData: { ...datosExcel(), firmasDir: store.FIRMAS_DIR, archivo },
    });
    await new Promise((resolver, rechazar) => {
      hilo.once('error', rechazar);
      hilo.once('exit', (codigo) => {
        if (codigo === 0) resolver();
        else rechazar(new Error('No se pudo generar el Excel'));
      });
    });
    hilo = null;
    if (res.destroyed) return;
    const hoy = new Date().toISOString().slice(0, 10);
    res.type('xlsx').attachment(`Registro_Firmas_${hoy}.xlsx`);
    await pipeline(createReadStream(archivo), res);
  } catch (err) {
    if (!res.destroyed && !res.headersSent) {
      console.error(err);
      res.status(500).json({ error: 'No se pudo exportar el Excel' });
    }
  } finally {
    res.removeListener('close', cancelar);
    try {
      if (hilo) await hilo.terminate();
      if (carpeta) await rm(carpeta, { recursive: true, force: true });
    } catch (err) {
      console.error(err);
    } finally {
      exportando = false;
    }
  }
});

// El texto por defecto, para que la entrega detallada pueda partir de el en vez de
// llevar una copia escrita en el HTML.
app.get('/api/declaraciones', soloOperacionWeb, (req, res) => res.json(store.DECLARACIONES));

app.get('/api/salud', (req, res) => res.json({ ok: true, conectados: clientes.size }));

app.listen(PUERTO, '0.0.0.0', () => {
  console.log(`Pantalla de firma escuchando en http://0.0.0.0:${PUERTO}`);
  console.log(`  Registros: http://localhost:${PUERTO}/registros`);
  if (operacionWeb) {
    console.log(`  Operador : http://localhost:${PUERTO}/rapida`);
    console.log(`  Tablet   : http://localhost:${PUERTO}/firmar`);
  }
});
