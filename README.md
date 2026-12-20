# Tomas Vocales

App Android personal para grabar tomas vocales de una canción sobre una pista guía,
con video de la cámara frontal, y exportarlas como un video en grilla con todas las
tomas a la vez y el audio mezclado.

## Cómo se usa

1. **Calibrar la latencia** (menú ⋮ → *Calibrar latencia*), con los auriculares que vas a usar.
   Suenan 4 clicks de cuenta y 12 clicks; hay que aplaudir con cada uno. La app mide la demora
   entre el click y el aplauso grabado (mediana de los 12) y la usa para alinear las tomas.
   Si cambiás de auriculares (sobre todo cable ↔ Bluetooth), repetila.
2. **Nueva canción** (+): elegir la pista guía desde el teléfono (mp3, m4a, wav, flac, ogg…).
   Se copia y se decodifica una sola vez.
3. **Grabar toma**: con auriculares puestos, tocar el botón rojo. La guía arranca desde el
   principio y se graban la cámara frontal y el micrófono. Termina al tocar ■ o al acabar la guía.
4. En la lista de tomas: ▶ ver/escuchar la toma sobre la guía, ↻ regrabar (reemplaza la toma
   recién cuando la nueva se guarda), 🗑 borrar. *Escuchar todas juntas* en el menú.
5. **Exportar video** (🎬): arma un MP4 con todas las tomas en grilla (celdas 9:16, recorte
   centrado), sincronizadas con la guía, y el audio mezclado (guía + voces niveladas y
   normalizado). Se guarda en *Películas/TomasVocales* y se puede compartir.

## Cómo se sincroniza

- La guía se decodifica a PCM y se reproduce con `AudioTrack`; el micrófono se graba aparte
  con `AudioRecord` (a la misma frecuencia que la guía) y la cámara con CameraX (video sin audio).
- Durante la grabación se registran las marcas de tiempo de los dos lados
  (`AudioTrack.getTimestamp` / `AudioRecord.getTimestamp`, mismo reloj monotónico). Con eso se
  calcula qué frame de la guía sonaba cuando se capturó el primer frame de la voz.
- A eso se le resta la latencia calibrada con el aplauso (que incluye lo que el sistema no
  reporta: auriculares Bluetooth, etc.).
- El inicio del video se estima con los eventos de CameraX. Si en el export se ve la boca
  atrasada respecto de la voz, subir el *Retardo de cámara* en la pantalla de calibración
  (se aplica al exportar, no hace falta regrabar).
- Cada toma guarda los valores crudos y la latencia usada, así que un ajuste posterior
  (por ejemplo el ajuste fino por toma, `Take.nudgeMs`) no obliga a regrabar.

## Dónde se guarda

En la memoria interna de la app (`files/songs/<id>/`): `song.json` (metadatos, tomas, mezcla),
`guide.pcm` (guía decodificada, PCM 16 bit estéreo), `takes/<id>.mp4` (video) y
`takes/<id>.pcm` (voz, PCM 16 bit mono). Desinstalar la app borra todo.

## Preparado para la próxima versión

- **Guía MIDI con piano roll**: `Song.midiFile` en el modelo; `guideOverlay` en
  `activity_record.xml` es la capa reservada encima de la cámara; `pitch/PitchDetector.kt`
  define `GuideNote`.
- **Afinación en vivo**: `VocalRecorder.listeners` entrega cada bloque del micrófono (hoy lo usa
  el vúmetro); un `PitchDetector` se engancha ahí y se compara contra la nota del MIDI en
  `PcmPlayer.positionMs()`.
- **Mezcla con volúmenes y reverb**: `MixSettings` (volumen de guía, volumen/mute por toma,
  reverb) ya se guarda en `song.json` y lo usan la vista previa y el export. La reverb entra como
  un `AudioEffect` en `SongMix.source(...)` (bus de voces).

## Compilar

Cada push compila el APK con GitHub Actions (`.github/workflows/build.yml`): queda como
artefacto del run y como release `build-N`. El APK está firmado con una clave fija que está en
el repo (`app/tomasvocales.keystore`), así cada versión se instala encima de la anterior sin
desinstalar. Es una app personal, no para Play Store. Requiere Android 10 o superior.

Localmente: `./gradlew assembleRelease` (requiere Android SDK).
