package co.firmas.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MensajesFirmaTest {
    @Test
    fun elSiguienteActivoDesplazaLaConfirmacionSinIntervencion() {
        assertEquals("TRX-001", confirmacionVisible(null, "TRX-001"))
        assertNull(confirmacionVisible(28, "TRX-001"))
    }

    @Test
    fun elAvisoSoloAcompanaAlMismoIdQueRequiereRecaptura() {
        assertNotNull(avisoAlCambiar(null, 27, 0, null))
        assertNull(avisoAlCambiar(28, 27, 0, null))
        assertNull(avisoAlCambiar(28, null, 0, null))
        assertNull(avisoAlCambiar(28, null, 27, null))
        assertNotNull(avisoAlCambiar(27, null, 27, null))
    }
}
