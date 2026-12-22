package com.juanmamix.tomasvocales.music

import java.io.File

/** Escribe todo el repertorio como .mid en la carpeta dada, para escucharlo o revisarlo con otras herramientas. */
fun main(args: Array<String>) {
    val dir = File(args[0]).also { it.mkdirs() }
    for (e in Catalog.entries()) File(dir, "${e.id}.mid").writeBytes(MidiExport.write(Catalog.score(e.id)))
}
