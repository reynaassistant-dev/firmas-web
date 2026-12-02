# Firmas Almacén para Android

La aplicación requiere Android 8.0 o posterior. `app` aloja la actividad y
los ajustes, `almacen` contiene la operación del almacenista y `comun`
contiene los modelos y el cliente HTTP que puede reutilizar un módulo de Firma.

## Compilar el APK de depuración

Desde `android/`, con Docker Compose:

```sh
docker compose -f docker-compose.apk.yml run --rm --build apk
```

Con Java 17, Gradle 8.7 y el SDK de Android 34 instalados, ejecutar
`./construir.sh`. Ambos caminos usan la firma de depuración de Android y dejan
el APK en `salida/firmas-almacen-debug.apk`.

## Firmar un APK para actualizar el piloto

El APK de depuración que sale de un contenedor desechable puede llevar un
certificado distinto cada vez. Para el piloto, el responsable de distribución
debe usar un almacén de claves de publicación estable, fuera del repositorio y
del contexto de Docker. Guardar una copia cifrada y restringida del almacén y
recuperar siempre el mismo alias. Las contraseñas se introducen cuando las pide
la herramienta.

Con Java 17, Gradle 8.7 y las herramientas del SDK 34, desde `android/`:

```sh
gradle --no-daemon :app:assembleRelease
mkdir -p salida
"$ANDROID_HOME/build-tools/34.0.0/zipalign" -f 4 \
  app/build/outputs/apk/release/app-release-unsigned.apk salida/firmas-almacen-alineado.apk
"$ANDROID_HOME/build-tools/34.0.0/apksigner" sign \
  --ks /ruta/privada/almacen-publicacion.p12 --ks-type PKCS12 --ks-key-alias firmas-almacen \
  --out salida/firmas-almacen.apk salida/firmas-almacen-alineado.apk
"$ANDROID_HOME/build-tools/34.0.0/apksigner" verify --verbose --print-certs salida/firmas-almacen.apk
```

Registrar la huella SHA-256 del certificado de publicación y verificarla en cada
salida. Mantener el identificador `co.firmas.piloto` e incrementar
`versionCode` en cada publicación. Android exige el certificado original para
actualizar una instalación existente. Si la primera instalación usó otro
certificado, pasar al certificado de publicación requiere reinstalar, con
pérdida de la configuración local. Preparar el piloto con la firma estable
desde la primera instalación.

## Configurar y operar

En el primer arranque, indicar la URL base del servidor y comprobar el
acceso. La dirección queda guardada en el dispositivo. El campo de credencial
es opcional y envía un token Bearer únicamente por HTTPS. La credencial se
mantiene en memoria. La vinculación y la identidad del operador requieren
acordar la integración con #13. Cuando se introduce una credencial,
Almacén exige el rol `operacion` en `/api/dispositivos/sesion`. El piloto trabaja con un turno global para una
tablet y los catálogos del formulario actual.

La versión de depuración admite HTTP en `10.0.2.2` (servidor local desde el
emulador) y `127.0.0.1`. La versión normal requiere HTTPS.

Mientras un movimiento está esperando firma se puede seguir editando el
borrador. El botón de envío se habilita después de comprobar que el turno
está libre. Ante un conflicto se consulta el activo y el borrador sigue
abierto. Cuando se pierde la respuesta de un alta, el operador debe verificar
su resultado. «Sí quedó registrado» sigue el movimiento confirmado y borra
el borrador enviado. La app propone el ID si observó un activo coincidente.
Si el movimiento ya salió del turno y no se observó una coincidencia, hay que
obtener su ID del historial o pedirlo a quien tenga acceso. Solo se habilita
repetir tras verificar que no quedó registrado y comprobar que el turno está
libre. La obligación de verificar se conserva aunque se cierre el proceso.
Si el servidor anterior ya no está disponible, Ajustes permite autorizar el
cambio de dirección y descartar esos borradores. El envío anterior puede
seguir registrado en su servidor.

Los borradores se mantienen en memoria durante la rotación, al cambiar de
pestaña y al volver con Atrás. Si Android termina el proceso, se pierde el
texto del borrador.

Gestionar recepción toma las líneas pendientes de SQLite a través del
servidor. Cada devolución selecciona líneas completas. Para las recepciones detalladas también se puede registrar un cambio con
las herramientas nuevas. La cancelación pide confirmar el
código del movimiento activo y se envía para su ID.

El servidor de transición carece de la ruta de estado por ID. En ese caso se
consulta el listado de movimientos para recuperar una firma reciente. Una
cancelación no aparece en ese listado y su estado queda por confirmar. La
protección frente a dos altas concurrentes y la reconciliación definitiva por
ID requieren #14.

## Pruebas

Desde `android/`, `gradle :comun:test :almacen:test` ejecuta las pruebas JVM,
incluidas las de HTTP simulado. Desde la raíz del repositorio, con las dependencias Node instaladas:

```sh
npm test
FIRMAS_GRADLE_PRUEBAS="$(command -v gradle)" npm test
```

La segunda ejecución añade una prueba del cliente Kotlin con el servidor
local en un puerto efímero y una base SQLite temporal. Usa movimientos y
firmas sintéticos. Requiere Java 17 y el SDK de Android 34 para configurar el
proyecto Gradle.
