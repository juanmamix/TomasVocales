#!/bin/bash
# Corre los tests instrumentados y trae capturas, video exportado y registro.
P=com.juanmamix.tomasvocales
mkdir -p recorrido
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
# Los carteles de otras apps del emulador tapan la pantalla; los cuelgues nuestros se buscan en el registro.
adb shell settings put global hide_error_dialogs 1
if [ "$1" = menus ]; then
  # El peor caso: tres botones abajo, letra grande y todo ampliado.
  adb shell cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton
  adb shell settings put system font_scale 1.3
  adb shell wm density 480
  sleep 5
fi
# El argumento elige el paquete de pruebas.
adb shell am instrument -w -r ${1:+-e package $P.$1} $P.test/androidx.test.runner.AndroidJUnitRunner | tee recorrido/resultado.txt
adb logcat -d > recorrido/logcat.txt
grep -E "imagen a los| Superficie| Player *:|VistaPrevia: [A-Z]| Menus" recorrido/logcat.txt | cut -c1-200 | tee recorrido/tiempos.txt
# Android 11 no deja leer esa carpeta sin permisos de administrador.
adb root && sleep 4
adb pull /sdcard/Android/data/$P/files/recorrido recorrido/capturas || true
adb pull /sdcard/Movies/TomasVocales recorrido/video || true
grep -E "FATAL EXCEPTION" -A 25 recorrido/logcat.txt | head -80
if grep -E "ANR in $P" -A 12 recorrido/logcat.txt; then echo "La app se colgó"; exit 1; fi
grep -q "^OK (" recorrido/resultado.txt
