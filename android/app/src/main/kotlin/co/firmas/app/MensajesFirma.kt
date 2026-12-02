package co.firmas.app

internal fun confirmacionVisible(activo: Long?, confirmado: String?): String? =
    confirmado.takeIf { activo == null }

internal fun avisoAlCambiar(nuevo: Long?, anterior: Long?, recuperado: Long, confirmado: String?): String? = when {
    nuevo != null && nuevo == recuperado -> "La aplicación se cerró. Vuelve a capturar las firmas de este movimiento."
    nuevo != null -> null
    recuperado != 0L -> "La aplicación se cerró y el movimiento anterior terminó."
    anterior != null && confirmado == null -> "El movimiento anterior ya no está disponible para firmar."
    else -> null
}
