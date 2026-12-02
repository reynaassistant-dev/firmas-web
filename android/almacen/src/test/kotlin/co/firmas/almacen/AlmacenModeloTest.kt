package co.firmas.almacen

import co.firmas.comun.ClienteApi
import co.firmas.comun.Herramienta
import co.firmas.comun.Movimiento
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlmacenModeloTest {
    @Test
    fun confirmacionLimpiaElBorradorYRecuperaLaFirmaDelMovimientoCorrecto() = runTest {
        val anterior = """{"id":1,"codigo":"TRX-PRUEBA-001","estado":"esperando"}"""
        val enviado = """
            {"id":2,"codigo":"TRX-PRUEBA-002","estado":"esperando","tipo":"ENTREGA",
            "modo":"rapida","empleado":"Persona sintética",
            "herramientas":[{"id":1,"descripcion":"Pinza sintética","cantidad":"1","estado":"Excelente"}]}
        """.trimIndent()
        val firmado = enviado.replace("esperando", "firmado")
        val activo = AtomicReference(anterior)
        val altas = AtomicInteger()
        val servidor = MockWebServer()
        servidor.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val (estado, cuerpo) = when (request.path) {
                    "/api/activo" -> 200 to activo.get()
                    "/api/movimientos/1/estado" -> 200 to anterior.replace("esperando", "firmado")
                    "/api/movimientos/2/estado" -> 200 to firmado
                    "/api/movimientos" -> {
                        altas.incrementAndGet()
                        activo.set(enviado)
                        500 to """{"error":"Respuesta simulada perdida después de guardar"}"""
                    }
                    else -> 404 to "{}"
                }
                return MockResponse().setResponseCode(estado)
                    .setHeader("Content-Type", "application/json").setBody(cuerpo)
            }
        }
        servidor.start(InetAddress.getByName("127.0.0.1"), 0)
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val modelo = AlmacenModelo()
            var marcaPersistida = false
            modelo.conectar(ClienteApi("http://127.0.0.1:${servidor.port}", permitirHttpLocal = true),
                false, false) { marcaPersistida = it; true }
            assertTrue(modelo.sondear())
            activo.set("null")
            assertTrue(modelo.sondear())
            assertEquals(1L, modelo.seguimiento?.id)
            modelo.rapida.empleado = "Persona sintética"
            modelo.rapida.lineas.single().descripcion = "Pinza sintética"
            modelo.detallada.empleado = "Otro borrador sintético"

            modelo.enviar()
            esperarOperacion(modelo)
            assertTrue(marcaPersistida)
            assertEquals("Persona sintética", modelo.rapida.empleado)
            assertFalse(modelo.turno.permiteAlta)
            activo.set("null")
            assertTrue(modelo.sondear())
            assertFalse(modelo.turno.permiteAlta)
            modelo.permitirRepetir()
            assertTrue(marcaPersistida)
            resolverComoRegistrado(modelo, 2)
            esperarOperacion(modelo)
            assertEquals(2L, modelo.seguimiento?.id)
            assertEquals("firmado", modelo.seguimiento?.estado)
            assertFalse(marcaPersistida)
            assertNull(modelo.candidato)
            assertEquals("", modelo.rapida.empleado)
            assertEquals("Otro borrador sintético", modelo.detallada.empleado)
            modelo.enviar()
            assertEquals(1, altas.get())
        } finally {
            Dispatchers.resetMain()
            servidor.shutdown()
        }
    }

    @Test
    fun cambioExigeUnaCantidadEnteraPositivaEIgnoraFilasVacias() {
        val entrega = Movimiento(
            1, "TRXD-PRUEBA-001", "firmado", null, "ENTREGA", "detallada",
            null, null, null, null, null, null, null, null, null, listOf(Herramienta(id = 1)),
        )
        val gestion = Gestion(entrega)
        gestion.cambio = true
        gestion.regresos.single().seleccionado = true
        val entrada = gestion.nuevas.single()
        entrada.descripcion = "Herramienta sintética"
        for (cantidad in listOf("abc", "0", "-1", "1.5", "Infinity", "9007199254740992")) {
            entrada.cantidad = cantidad
            assertThrows(IllegalArgumentException::class.java) { gestion.alta() }
        }
        entrada.cantidad = "2.0"
        gestion.nuevas = listOf(entrada, Linea())
        assertEquals(listOf("devuelve", "recibe"), gestion.alta().herramientas.map { it.sentido })
        assertEquals("2", gestion.alta().herramientas.last().cantidad)
        gestion.nuevas.last().notas = "Fila sintética incompleta"
        assertThrows(IllegalArgumentException::class.java) { gestion.alta() }
    }

    private fun resolverComoRegistrado(modelo: AlmacenModelo, id: Long) {
        assertEquals(id, modelo.candidato?.id)
        modelo.confirmarRegistrado(id)
    }

    private suspend fun esperarOperacion(modelo: AlmacenModelo) = withContext(Dispatchers.Default) {
        withTimeout(10_000) {
            while (modelo.ocupado) delay(10)
        }
    }
}
