#!/bin/bash
# Corre los tests instrumentados y trae capturas, video exportado y registro.
P=com.juanmamix.tomasvocales
mkdir -p recorrido
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
# Un argumento opcional limita qué clase correr.
adb shell am instrument -w -r $P.test/androidx.test.runner.AndroidJUnitRunner | tee recorrido/resultado.txt
adb logcat -d > recorrido/logcat.txt
adb pull /sdcard/Android/data/$P/files/recorrido recorrido/capturas || true
adb pull /sdcard/Movies/TomasVocales recorrido/video || true
grep -E "FATAL EXCEPTION" -A 25 recorrido/logcat.txt | head -80
grep -q "^OK (" recorrido/resultado.txt
