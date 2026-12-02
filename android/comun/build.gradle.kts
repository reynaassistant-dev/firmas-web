plugins { kotlin("jvm") }
kotlin { jvmToolchain(17) }
dependencies {
    implementation("com.google.code.gson:gson:2.11.0")
    testImplementation("junit:junit:4.13.2")
}
tasks.test {
    inputs.property("servidorPruebas", providers.environmentVariable("FIRMAS_URL_PRUEBAS").orElse(""))
    val turno = providers.environmentVariable("FIRMAS_URL_TURNO_PRUEBAS")
    inputs.property("turnoPruebasActivo", turno.map { true }.orElse(false))
    outputs.upToDateWhen { !turno.isPresent }
    providers.environmentVariable("FIRMAS_CONFIANZA_TLS_PRUEBAS").orNull?.let {
        systemProperty("javax.net.ssl.trustStore", it)
    }
}
