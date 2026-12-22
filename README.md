# Tomas Vocales

Un coro de una sola persona. Elegís una canción, grabás cada voz con la cámara del teléfono
leyendo la melodía y la letra, te quedás con la mejor toma de cada una y la app arma un solo
video en cuadrícula con todas las voces mezcladas.

Todo ocurre en el teléfono: no hay cuentas ni servidores propios, y lo que grabás no se sube a ningún
lado. Internet se usa solo para buscar archivos o letras, YouTube y bajar el separador. Android 10 o superior.

**Bajar:** el `TomasVocales.apk` del último [release](../../releases/latest).

## Qué hace

| | |
|---|---|
| **Traer una canción** | MIDI (`.mid`, `.kar` con letra), MusicXML, un audio por voz, o la canción entera |
| **Buscar** | Abre BitMidi, MuseScore, CPDL o Google con la búsqueda hecha; lo que bajás entra solo a la app. Letras desde LRCLIB, muchas con tiempos |
| **Repertorio** | Piezas de dominio público con todas las voces escritas y la letra nota por nota |
| **Separar** | De un audio entero saca la voz y los instrumentos, y escribe la melodía como notas |
| **Tu rango** | Barrés de grave a agudo, la app detecta tu rango y busca el tono donde te quedan cómodas todas las voces |
| **Partes** | Elegís de dónde a dónde cantar; la app sugiere los tramos donde más voces suenan juntas |
| **Ensayar** | Suena solo tu voz, cantás encima y ves la afinación en vivo; cada vuelta dice cómo salió. No se graba nada |
| **Grabar** | Cámara, notas que avanzan, letra y afinación en vivo. Cada toma se suma: ninguna pisa a otra |
| **Tomas** | Comparación A/B en el acto, inicio y fin con manijas, ajuste fino de sincronía, toma final |
| **Mezcla** | Volumen, paneo, solo y silencio por voz; reverb; con guía o a capella |
| **Video** | Vertical 9:16, 4:5, cuadrado u horizontal; grilla, solista, franjas o entradas; letra y título |
| **La original** | El video oficial de YouTube, con su reproductor, como referencia |

## Antes de la primera toma

**Calibrá los auriculares** (ícono de auriculares → *Calibrar auriculares*). Suena «tic, tic,
golpe» y aplaudís con el golpe, o tocás la pantalla si preferís no usar el micrófono; la app mide la
demora real y la guarda para ese par de auriculares. Con toques se descuentan 15 ms, lo que tarda en
avisar una pantalla típica.
Con Bluetooth es imprescindible. Si en los videos la boca se ve atrasada, se corrige en la misma
pantalla y vale para todas las tomas, sin regrabar.

## Lo que conviene saber

- **Separar no es adivinar un coro.** De una grabación se puede sacar «toda la voz» y «todos los
  instrumentos». Si ahí cantan cuatro personas, salen las cuatro juntas. Para tener cada voz aparte
  hace falta un MIDI, una partitura o las pistas originales.
- **Canciones famosas.** Las que tienen derechos vigentes figuran en el repertorio solo por su
  nombre: el archivo con las notas y la letra lo consigue cada persona, desde *Buscar* o por su cuenta.
- **YouTube es solo para escuchar.** La app no descarga ni graba nada de ahí.
- Desinstalar la app borra las canciones. Mantené apretada una canción → *Guardar copia de
  seguridad* deja un archivo `.coro` con todo.

## Cómo está hecha

Kotlin y Compose, un solo módulo (`app/src/main/java/com/juanmamix/tomasvocales/`):

| Carpeta | Contenido |
|---|---|
| `data/` | Modelo (`Song` › `Voice` › `Take`), persistencia, copias de seguridad |
| `music/` | MIDI, MusicXML, silabeo, ajuste de rango, sugerencia de partes, repertorio. Sin Android |
| `audio/` | Mezclador y transporte, sintetizador, detector de altura, reverb, calibración |
| `record/` | Cámara, micrófono y guía sincronizados |
| `video/` | Compositor OpenGL ES, vista previa y exportación con MediaCodec |
| `ai/` | Separación (MDX-Net) y transcripción (Basic Pitch) con ONNX Runtime |
| `net/` | Descarga de archivos elegidos en el navegador interno y búsqueda de letras |
| `jobs/` | Trabajos largos en primer plano |
| `ui/` | Pantallas y sistema visual |

**Sincronía.** Durante la toma se registran las marcas de tiempo de salida y entrada de audio, que
comparten reloj. Con eso se sabe qué cuadro de la canción sonaba cuando entró la primera muestra
de voz; a eso se le resta la latencia calibrada. Cada toma guarda los valores crudos, así que
cualquier ajuste posterior es reversible.

**Partes.** Cada tramo recuerda sus propias tomas finales. Cambiar de tramo intercambia las finales
y el rango del video, y el resto de la app no necesita enterarse (`Songs.focus`).

## Compilar

`./gradlew assembleRelease` (Android SDK 35, Java 17). Cada push corre las pruebas y publica el APK
como release `build-N`. Está firmado con una clave fija que vive en el repo, para que cada versión
se instale encima de la anterior: es una app personal, no va a Play Store.

Las pantallas se revisan con capturas: `./gradlew testDebugUnitTest --tests '*Capturas*'` las deja en
`app/build/capturas/`.

## Créditos

- Separación de voz: modelo MDX-Net del proyecto
  [Ultimate Vocal Remover](https://github.com/Anjok07/ultimatevocalremovergui) (Anjok07, aufr33). Se
  baja la primera vez que se usa.
- Transcripción: [Basic Pitch](https://github.com/spotify/basic-pitch), de Spotify (Apache 2.0).
- [ONNX Runtime](https://onnxruntime.ai) (MIT).
- Tipografías Grenze Gotisch y Archivo, de Omnibus-Type (SIL OFL, en `licenses/`).
