package com.optimo.clonavoz

import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Descarga de modelos desde Hugging Face (con progreso en pantalla y en el registro). */
object Descarga {
    class Item(val url: String, val destino: String, val minimo: Long)

    private const val HF = "https://huggingface.co/Hinotsuba/OpenVoice-ONNX-v2/resolve/main/"
    private const val PI = "https://huggingface.co/rhasspy/piper-voices/resolve/v1.0.0/es/es_ES/davefx/medium/"

    val OPENVOICE = listOf(
        Item(HF + "tone_config.json", "tone_config.json", 100),
        Item(HF + "tone_extract.onnx", "tone_extract.onnx", 1_000_000),
        Item(HF + "tone_color.onnx", "tone_color.onnx", 50_000_000)
    )
    val PIPER_EJEMPLO = listOf(
        Item(PI + "es_ES-davefx-medium.onnx.json", "piper.onnx.json", 100),
        Item(PI + "es_ES-davefx-medium.onnx", "piper.onnx", 10_000_000)
    )

    fun bajar(dir: File, lista: List<Item>, estado: (String) -> Unit) {
        for (it in lista) {
            val f = File(dir, it.destino)
            if (f.exists() && f.length() >= it.minimo) { Registro.l("descarga: ${it.destino} ya está (" + f.length() / 1024 + " KB), se salta"); continue }
            val tmp = File(dir, it.destino + ".tmp")
            Registro.l("» descargando ${it.destino} de ${it.url}")
            val t0 = System.currentTimeMillis()
            var con: HttpURLConnection? = null
            try {
                var url = it.url
                var saltos = 0
                while (true) {
                    con = URL(url).openConnection() as HttpURLConnection
                    con.connectTimeout = 20000; con.readTimeout = 30000
                    con.instanceFollowRedirects = false
                    con.setRequestProperty("User-Agent", "ClonaVoz/0.1")
                    val cod = con.responseCode
                    if (cod in 300..399) {
                        val sig = con.getHeaderField("Location") ?: throw IllegalStateException("Redirección sin destino (HTTP $cod)")
                        url = URL(URL(url), sig).toString()
                        Registro.l("  redirige (HTTP $cod) a " + url.substringBefore('?').take(90))
                        con.disconnect()
                        if (++saltos > 6) throw IllegalStateException("Demasiadas redirecciones")
                        continue
                    }
                    if (cod != 200) throw IllegalStateException("HTTP $cod al descargar ${it.destino}")
                    break
                }
                val total = con!!.contentLengthLong
                Registro.l("  tamaño " + (if (total > 0) (total / 1048576).toString() + " MB" else "desconocido"))
                var hecho = 0L; var ultimo = -1
                con.inputStream.use { ent ->
                    tmp.outputStream().use { sal ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = ent.read(buf)
                            if (n < 0) break
                            sal.write(buf, 0, n); hecho += n
                            val pct = if (total > 0) (hecho * 100 / total).toInt() else (hecho / 1048576).toInt()
                            if (pct != ultimo) {
                                ultimo = pct
                                estado("Descargando " + it.destino + ": " + (if (total > 0) "$pct %" else (hecho / 1048576).toString() + " MB"))
                                if (total > 0 && pct % 20 == 0) Registro.l("  $pct % (" + hecho / 1048576 + " MB)")
                            }
                        }
                    }
                }
                if (total > 0 && hecho != total) throw IllegalStateException("Descarga incompleta: $hecho de $total bytes")
                if (hecho < it.minimo) throw IllegalStateException("Archivo demasiado pequeño (" + hecho + " bytes): ¿no es el modelo?")
                if (f.exists()) f.delete()
                tmp.renameTo(f)
                Registro.l("  listo ${it.destino}: " + hecho / 1024 + " KB en " + (System.currentTimeMillis() - t0) / 1000 + " s")
            } catch (e: Throwable) {
                Registro.e("descarga de ${it.destino}", e)
                try { tmp.delete() } catch (x: Exception) { }
                estado("Falló la descarga de ${it.destino} (mira el log)")
                return
            } finally { try { con?.disconnect() } catch (x: Exception) { } }
        }
        estado("Descarga terminada")
    }
}
