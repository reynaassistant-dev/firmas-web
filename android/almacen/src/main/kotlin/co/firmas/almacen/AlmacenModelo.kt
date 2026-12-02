package co.firmas.almacen

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.firmas.comun.Alta
import co.firmas.comun.ClienteApi
import co.firmas.comun.ErrorApi
import co.firmas.comun.Herramienta
import co.firmas.comun.Movimiento
import co.firmas.comun.Turno
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class Pantalla(val titulo: String) {
    Rapida("Recepción rápida"),
    Detallada("Recepción detallada"),
    Gestion("Gestionar recepción"),
}

internal class Linea {
    var descripcion by mutableStateOf("")
    var cantidad by mutableStateOf("1")
    var estado by mutableStateOf("Excelente")
    var notas by mutableStateOf("")

    val vacia get() = descripcion.isBlank() && cantidad.trim() in listOf("", "1") &&
        estado == "Excelente" && notas.isBlank()

    fun herramienta(sentido: String? = null) = Herramienta(
        descripcion = descripcion.trim(), cantidad = cantidad.trim().ifBlank { "1" },
        estado = estado, observaciones = notas.trim(), sentido = sentido,
    )
}

private fun List<Linea>.conDescripcion(): List<Linea> = filterNot { it.vacia }.also { lineas ->
    require(lineas.isNotEmpty() && lineas.all { it.descripcion.isNotBlank() }) {
        "Completa la descripción de cada herramienta y añade al menos una."
    }
}

internal class Recepcion(private val modo: String) {
    var empleado by mutableStateOf("")
    var cedula by mutableStateOf("")
    var departamento by mutableStateOf("")
    var ficha by mutableStateOf("")
    var responsable by mutableStateOf("")
    var notas by mutableStateOf("")
    var declaracion by mutableStateOf<String?>(null)
    var lineas by mutableStateOf(listOf(Linea()))

    fun alta(declaracionServidor: String?): Alta {
        require(empleado.isNotBlank()) { "Escribe el nombre del empleado." }
        val herramientas = lineas.conDescripcion()
        return Alta(
            tipo = "ENTREGA", modo = modo, empleado = empleado.trim(), cedula = cedula.trim(),
            departamento = departamento.trim(), responsable = responsable.trim(), observaciones = notas.trim(),
            herramientas = herramientas.map { it.herramienta() },
            codigoEmpleado = ficha.trim().takeIf { modo == "detallada" },
            declaracion = declaracion?.trim()?.takeUnless { it == declaracionServidor },
        )
    }
}

internal class Regreso(val herramienta: Herramienta) {
    var seleccionado by mutableStateOf(false)
    var estado by mutableStateOf(herramienta.estado.orEmpty().ifBlank { "Excelente" })
    var notas by mutableStateOf("")
}

internal class Gestion(val entrega: Movimiento) {
    val admiteCambio = entrega.modo == "detallada"
    var cambio by mutableStateOf(false)
    var responsable by mutableStateOf(entrega.responsable.orEmpty())
    var notas by mutableStateOf("")
    var nuevas by mutableStateOf(listOf(Linea()))
    val regresos = entrega.pendientes.orEmpty().filter { it.id != null }.map(::Regreso)

    fun alta(): Alta {
        val salidas = regresos.filter { it.seleccionado }.map {
            Herramienta(
                id = it.herramienta.id, estado = it.estado, observaciones = it.notas.trim(),
                sentido = if (cambio) "devuelve" else null,
            )
        }
        require(salidas.isNotEmpty()) { "Selecciona al menos una línea pendiente." }
        val entradas = if (cambio) {
            nuevas.conDescripcion().map { linea ->
                val herramienta = linea.herramienta("recibe")
                val cantidad = herramienta.cantidad?.toBigDecimalOrNull()
                    ?.let { runCatching(it::longValueExact).getOrNull() }
                require(cantidad != null && cantidad in 1..9_007_199_254_740_991L) {
                    "La cantidad de cada herramienta que recibe debe ser un número entero, 1 o más."
                }
                herramienta.copy(cantidad = cantidad.toString())
            }
        } else emptyList()
        return Alta(
            tipo = if (cambio) "CAMBIO" else "DEVOLUCION", entregaId = entrega.id,
            herramientas = salidas + entradas, responsable = responsable.trim(), observaciones = notas.trim(),
        )
    }
}

class AlmacenModelo : ViewModel() {
    private var api: ClienteApi? = null
    private val red = Mutex()
    private var guardarIncertidumbre: (Boolean) -> Boolean = { true }

    private var origenDelEnvio: Pantalla? = null
    private var datosDelEnvio: Alta? = null
    internal var candidato by mutableStateOf<Movimiento?>(null)
        private set

    internal var pantalla by mutableStateOf(Pantalla.Rapida)
    internal var rapida by mutableStateOf(Recepcion("rapida"))
    internal var detallada by mutableStateOf(Recepcion("detallada"))
    internal var gestion by mutableStateOf<Gestion?>(null)
    internal var pendientes by mutableStateOf<List<Movimiento>?>(null)
    internal var declaracion by mutableStateOf<String?>(null)
    internal var turno by mutableStateOf(Turno())
        private set
    internal var seguimiento by mutableStateOf<Movimiento?>(null)
        private set
    internal var estadoDesconocido by mutableStateOf(false)
        private set
    internal var ocupado by mutableStateOf(false)
        private set
    internal var aviso by mutableStateOf<String?>(null)
    internal var errorConexion by mutableStateOf<String?>(null)
        private set

    suspend fun conectar(
        cliente: ClienteApi, incierto: Boolean, cambiaOrigen: Boolean, persistir: (Boolean) -> Boolean,
    ) = red.withLock {
        api = cliente
        guardarIncertidumbre = persistir
        turno = Turno(resultadoIncierto = incierto)
        if (cambiaOrigen) {
            olvidarEnvio()
            seguimiento = null
            estadoDesconocido = false
            pendientes = null
            gestion = null
            declaracion = null
            rapida = Recepcion("rapida")
            detallada = Recepcion("detallada")
        }
        errorConexion = null
        aviso = null
    }

    fun estaConectado() = api != null

    fun admiteCambioDeOrigen() = !ocupado && turno.activo == null && !turno.resultadoIncierto

    internal suspend fun sondear(): Boolean = red.withLock {
        intentarLectura()
    }

    private suspend fun intentarLectura(): Boolean = try {
        val cliente = checkNotNull(api)
        val turnoAnterior = turno
        val activo = consultar { cliente.activo() }
        turno = turno.trasLectura(activo)
        errorConexion = null
        if (turno.resultadoIncierto && candidato == null && activo != null && datosDelEnvio?.coincideCon(activo) == true) {
            candidato = activo
        }
        val previo = seguimiento
        if (previo != null && previo.estado == "esperando" && previo.id != activo?.id) {
            try {
                val estado = consultar { cliente.estado(previo.id) }
                estadoDesconocido = estado == null
                if (estado != null) seguimiento = estado
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                estadoDesconocido = true
            }
        }
        if (!turno.resultadoIncierto && activo != null && previo == null) {
            seguimiento = activo
            estadoDesconocido = false
        }
        if (pantalla == Pantalla.Gestion && gestion == null &&
            (turnoAnterior.activo?.id != activo?.id || !turnoAnterior.comprobado)
        ) {
            try {
                cargarPendientes(cliente)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                aviso = mensaje(error)
            }
        }
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        turno = turno.copy(comprobado = false)
        errorConexion = mensaje(error)
        false
    }

    internal fun cargar() = operacion { cliente ->
        when (pantalla) {
            Pantalla.Detallada -> declaracion = consultar { cliente.declaracion() }
            Pantalla.Gestion -> cargarPendientes(cliente)
            Pantalla.Rapida -> Unit
        }
    }

    private suspend fun cargarPendientes(cliente: ClienteApi) {
        pendientes = null
        pendientes = consultar { cliente.pendientes() }
    }

    internal fun enviar() {
        if (!turno.permiteAlta || ocupado) return
        val origen = pantalla
        val datos = try {
            when (origen) {
                Pantalla.Rapida -> rapida.alta(null)
                Pantalla.Detallada -> detallada.alta(declaracion)
                Pantalla.Gestion -> checkNotNull(gestion).alta()
            }
        } catch (error: IllegalArgumentException) {
            aviso = error.message
            return
        }
        operacion { cliente ->
            if (!intentarLectura() || !turno.permiteAlta) return@operacion
            check(guardarIncertidumbre(true)) { "No se pudo guardar el estado del envío." }
            origenDelEnvio = origen
            datosDelEnvio = datos
            turno = turno.copy(resultadoIncierto = true)
            val creado = try {
                consultar { cliente.alta(datos) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                turno = turno.trasFalloAlta(error)
                if (!turno.resultadoIncierto) {
                    if (guardarIncertidumbre(false)) olvidarEnvio()
                    else turno = turno.copy(resultadoIncierto = true)
                }
                intentarLectura()
                throw error
            }
            turno = turno.trasLectura(creado)
            registrarEnvio(creado)
            if (origen == Pantalla.Gestion) cargarPendientes(cliente)
        }
    }

    internal fun cancelar(id: Long) = operacion { cliente ->
        val activo = consultar { cliente.activo() }
        turno = turno.trasLectura(activo)
        if (activo?.id == id) {
            seguimiento = activo
            estadoDesconocido = false
            try {
                consultar { cliente.cancelar(id) }
            } finally {
                intentarLectura()
            }
        } else {
            intentarLectura()
            aviso = "El movimiento confirmado ya salió del turno."
        }
    }

    internal fun confirmarRegistrado(id: Long) = operacion { cliente ->
        check(turno.resultadoIncierto) { "El envío ya se resolvió." }
        val movimiento = turno.activo?.takeIf { turno.comprobado && it.id == id }
            ?: consultar { cliente.estado(id) }
            ?: error("No se encontró ese movimiento. Comprueba el identificador.")
        val gestionEnviada = origenDelEnvio == Pantalla.Gestion
        registrarEnvio(movimiento)
        if (gestionEnviada) cargarPendientes(cliente)
    }

    private fun registrarEnvio(movimiento: Movimiento) {
        when (origenDelEnvio) {
            Pantalla.Rapida -> rapida = Recepcion("rapida")
            Pantalla.Detallada -> detallada = Recepcion("detallada")
            Pantalla.Gestion -> { gestion = null; pendientes = null }
            null -> Unit
        }
        seguimiento = movimiento
        estadoDesconocido = false
        candidato = movimiento
        check(guardarIncertidumbre(false)) { "No se pudo guardar la confirmación del envío." }
        turno = turno.permitirRepetir()
        olvidarEnvio()
    }

    internal val permiteConfirmarAusencia get() =
        !ocupado && turno.resultadoIncierto && turno.comprobado && turno.activo == null && candidato == null

    internal fun permitirRepetir() {
        if (permiteConfirmarAusencia && guardarIncertidumbre(false)) {
            turno = turno.permitirRepetir()
            olvidarEnvio()
            aviso = null
        }
    }

    private fun olvidarEnvio() {
        origenDelEnvio = null
        datosDelEnvio = null
        candidato = null
    }

    private fun operacion(accion: suspend (ClienteApi) -> Unit) {
        val cliente = api ?: return
        if (ocupado) return
        ocupado = true
        aviso = null
        viewModelScope.launch {
            try {
                red.withLock { accion(cliente) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                aviso = mensaje(error)
            } finally {
                ocupado = false
            }
        }
    }

    private suspend fun <T> consultar(accion: () -> T): T = withContext(Dispatchers.IO) { accion() }

    private fun mensaje(error: Exception) = when (error) {
        is ErrorApi, is IllegalStateException -> error.message ?: "No se pudo completar la operación."
        else -> "No se pudo obtener una respuesta válida del servidor."
    }
}

// Una coincidencia sirve como propuesta. El operador confirma el registro.
private fun Alta.coincideCon(movimiento: Movimiento): Boolean {
    if (tipo != movimiento.tipo || entregaId != movimiento.entrega_id ||
        responsable.orEmpty() != movimiento.responsable.orEmpty() ||
        observaciones.orEmpty() != movimiento.observaciones.orEmpty()
    ) return false
    if (tipo == "ENTREGA" && (modo != movimiento.modo || empleado != movimiento.empleado ||
            cedula.orEmpty() != movimiento.cedula.orEmpty() ||
            departamento.orEmpty() != movimiento.departamento.orEmpty() ||
            codigoEmpleado.orEmpty() != movimiento.codigo_empleado.orEmpty() ||
            (declaracion?.isNotBlank() == true && declaracion != movimiento.declaracion))
    ) return false

    val recibidas = movimiento.herramientas.orEmpty()
    return recibidas.size == herramientas.size && herramientas.zip(recibidas).all { (enviada, recibida) ->
        enviada.sentido == recibida.sentido && enviada.estado == recibida.estado &&
            enviada.observaciones.orEmpty() == recibida.observaciones.orEmpty() &&
            if (enviada.id != null) enviada.id == recibida.id
            else enviada.descripcion == recibida.descripcion && enviada.cantidad == recibida.cantidad
    }
}
