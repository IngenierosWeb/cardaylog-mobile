# CarDayLog

Clientes móviles de CarDayLog para registrar viajes con un adaptador OpenDiag BLE compatible y consultar el historial del vehículo.

## Android

En `android/`, compila con JDK 21, Android SDK 36 y `./gradlew :app:assembleDebug`. El paquete conserva el identificador `com.ingenierosweb.jumper` para las actualizaciones. Para compilar la entrega de Play, configura la clave de subida y ejecuta `./gradlew :app:bundleRelease`.

Los viajes y las lecturas OBD estándar funcionan con la configuración genérica del móvil. Cuando Android identifica el bastidor y hay una cuenta vinculada, puede solicitar al archivo privado las señales adicionales autorizadas para ese vehículo. El servidor selecciona los comandos de lectura, las unidades y las fórmulas. El teléfono comprueba el protocolo y la centralita antes de usar una señal. Sin conexión al archivo o sin un perfil asignado, siguen disponibles las funciones genéricas compatibles con el vehículo.

Para comprobar un APK de distribución ejecuta `python scripts/check-public-profiles.py --apk ruta/al/archivo.apk`. La comprobación busca patrones de perfiles o identificadores de vehículo en el código público, los recursos y el APK. Las pruebas utilizan datos sintéticos.

En la candidata 0.37.1, **Diagnóstico → Leer averías e identificar módulos** consulta también las identificaciones y averías de las centralitas que han respondido y para las que el servidor autoriza una lectura compatible. El informe indica los módulos que no se han podido consultar. Puedes volver a abrirlo desde el historial de ese vehículo.

## iPhone

En macOS, instala Xcode y XcodeGen, abre `ios/`, ejecuta `swift test`, después `xcodegen generate` y abre `CarDayLog.xcodeproj`. El proyecto requiere iOS 17 o posterior. Su identificador es `com.ingenierosweb.cardaylog`.

Añade un vehículo en Garaje, enciende el adaptador y búscalo desde Viaje. Se usa el servicio UART BLE de OpenDiag y el PID estándar de velocidad. Cuando aparezca la primera lectura, pulsa **Iniciar viaje**. La distancia se integra entre muestras próximas. Un corte de conexión cierra el registro como interrumpido. Los viajes se guardan en el iPhone. Desde Garaje se puede autorizar una cuenta de archivo, enviar los resúmenes pendientes y abrir el portal para consultar los datos sincronizados. La disponibilidad de cada vehículo en el portal depende de los permisos de la cuenta.

## Entregas

Las ramas principales y las solicitudes de cambio compilan los dos clientes. Una etiqueta como `v0.36.1` sobre el commit de entrega valida las versiones, compila, prueba y activa la distribución. Incrementa también el código de compilación de ambas plataformas. La publicación depende de la aceptación de cada tienda.

Configura los siguientes entornos de GitHub Actions en el repositorio. Usa las credenciales de distribución específicas de la aplicación. Mantén las claves privadas fuera de Git.

Para preparar una compilación de iPhone para TestFlight, usa una etiqueta protegida `v<versión>-ios.<compilación>`, con un número disponible superior al de la versión base. Esta etiqueta ejecuta las pruebas y sube el binario de iOS a TestFlight. El envío a revisión de la tienda se gestiona por separado.

| Entorno | Secretos | Variables |
| --- | --- | --- |
| `google-play` | `ANDROID_UPLOAD_P12_BASE64`, `ANDROID_UPLOAD_PASSWORD`, `PLAY_PUBLISHER_JSON` | `ANDROID_UPLOAD_ALIAS` |
| `app-store` | `APPLE_DISTRIBUTION_P12_BASE64`, `APPLE_P12_PASSWORD`, `APPLE_PROFILE_BASE64`, `ASC_KEY_P8_BASE64` | `APPLE_TEAM_ID`, `ASC_KEY_ID`, `ASC_ISSUER_ID` |

La primera publicación Android requiere crear la aplicación en Play Console, configurar Play App Signing, vincular el certificado correcto y completar la ficha y las declaraciones. Para iPhone, registra el identificador, crea la ficha de App Store Connect y configura el certificado y perfil de distribución. Completa la información de privacidad, las capturas y las instrucciones de revisión antes de enviar una versión. Después, la etiqueta envía el AAB al canal de producción de Google Play y el binario de iOS a revisión con publicación automática tras la aprobación.

El servicio de archivo se utiliza por HTTPS. Su implementación y los datos de las cuentas se mantienen en la infraestructura privada.
