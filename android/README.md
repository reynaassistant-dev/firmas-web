# Firmas para Android

La aplicación requiere Android 8.0 o posterior. `app` aloja la actividad y
los ajustes, `almacen` contiene la operación del almacenista y `comun`
contiene los modelos y el cliente HTTP compartidos.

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

## Preparar una tablet de firma

1. En la pantalla de servidor de Almacén, elige **Configurar modo Firma**.
   Indica la URL base HTTPS de `HOST_MOVIL` o importa una imagen con un QR
   que contenga esa URL. El host del panel devuelve 404 al vincular. En una tablet gestionada, el administrador puede
   fijar la dirección con la configuración de app `servidor_https`.
2. Solicita a administración el código de vinculación de un solo uso.
   Vincula la tablet antes de abrir el primer turno. Introduce el código
   tal como se emitió, o léelo desde una imagen QR, y crea un PIN local de soporte de 6 a 12 dígitos. La app
   cifra y guarda la credencial pendiente con Android Keystore al canjear el
   código. Comprueba la sesión antes de activar la dirección. Si falla la
   comprobación, deja el código vacío y vuelve a probar el mismo origen. Al cambiar de origen pide otro código.
3. Autoriza el paquete `co.firmas.piloto` para Lock Task desde el controlador
   de políticas de Android. Si el equipo carece de gestión, acepta la
   fijación de pantalla cuando Android la pida. El piloto usa una tablet
   vinculada y un turno global.

En modo Firma se revisan el resumen y la declaración, y se firman ambos
pasos. La app sondea por HTTPS en primer plano cada tres segundos, aumenta
la espera hasta treinta segundos cuando falla la consulta y vuelve a
consultar al recuperar la conexión. Al enviar conserva las dos firmas
hasta comprobar el resultado por ID. Si el proceso se cierra mientras
se dibuja, al volver avisa y pide capturar de nuevo si el turno sigue pendiente.

Para abrir soporte mantén tres dedos sobre la pantalla durante tres
segundos e introduce el PIN. Los ajustes y la salida a Almacén quedan
detrás de este acceso. Soporte se cierra al pausar o tras un minuto de
inactividad. Si se olvida el PIN, pide a administración que revoque la
tablet, borra los datos locales de la aplicación y vuelve a vincularla
con un código nuevo. Verifica primero cualquier firma pendiente. Para seleccionar una imagen QR, la app sale
temporalmente de Lock Task tras autenticar a soporte y lo vuelve a pedir
al regresar a Firma. **Volver** conserva la dirección y las firmas en curso.
Una dirección administrada nueva requiere comprobarla y vincular el equipo
antes de aplicarla. Si el servidor anterior ya no responde, soporte permite
autorizar el cambio tras advertir que la firma podría existir allí.

Para el piloto de Firma se necesitan la consulta de estado y el guardado de ambos PNG
del PR #20 y la vinculación y los permisos del PR #22.

## Pruebas

Desde `android/`, `gradle :comun:test :almacen:test :app:test` ejecuta las pruebas JVM,
incluidas las de HTTP simulado. Desde la raíz del repositorio, con las dependencias Node instaladas:

```sh
npm test
FIRMAS_GRADLE_PRUEBAS="$(command -v gradle)" npm test
```

La segunda ejecución añade una prueba del cliente Kotlin con el servidor
local en un puerto efímero y una base SQLite temporal. Usa movimientos y
firmas sintéticos. Requiere Java 17 y el SDK de Android 34 para configurar el
proyecto Gradle.
