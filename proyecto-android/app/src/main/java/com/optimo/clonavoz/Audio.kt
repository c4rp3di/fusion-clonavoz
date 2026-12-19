package com.optimo.clonavoz

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/** Utilidades de audio: remuestreo, pico, troceado de texto, decodificar cualquier archivo de audio. */
object Audio {

    /** Remuestreo por sinc con ventana (calidad suficiente para voz). */
    fun remuestrear(x: FloatArray, de: Int, a: Int): FloatArray {
        if (de == a || x.isEmpty()) return x
        val razon = a.toDouble() / de
        val corte = if (razon < 1.0) razon * 0.97 else 0.97       // frecuencia de corte relativa a la original
        val mitad = 12
        val ancho = if (razon < 1.0) mitad / razon else mitad.toDouble()
        val n = (x.size * razon).toInt()
        val y = FloatArray(n)
        for (i in 0 until n) {
            val t = i / razon
            val ini = Math.max(0, Math.ceil(t - ancho).toInt())
            val fin = Math.min(x.size - 1, Math.floor(t + ancho).toInt())
            var s = 0.0; var norma = 0.0
            for (j in ini..fin) {
                val d = j - t
                val u = d / ancho
                val w = 0.5 + 0.5 * Math.cos(Math.PI * u)
                val arg = Math.PI * d * corte
                val h = if (Math.abs(arg) < 1e-9) corte else Math.sin(arg) / (Math.PI * d)
                val c = h * w
                s += x[j] * c; norma += c
            }
            y[i] = (if (norma != 0.0) s / norma else 0.0).toFloat()
        }
        return y
    }

    fun pico(x: FloatArray): Float { var p = 0f; for (v in x) { val a = Math.abs(v); if (a > p) p = a }; return p }
    fun rms(x: FloatArray): Double { if (x.isEmpty()) return 0.0; var s = 0.0; for (v in x) s += v.toDouble() * v; return Math.sqrt(s / x.size) }

    fun normalizar(x: FloatArray, objetivo: Float): FloatArray {
        val p = pico(x)
        if (p < 1e-6f) return x
        val g = objetivo / p
        return FloatArray(x.size) { x[it] * g }
    }

    /** Parte el texto en frases (máx. ~[max] letras) para convertir de una en una y no gastar memoria. */
    fun trocear(texto: String, max: Int = 220): List<String> {
        val frases = ArrayList<String>()
        val act = StringBuilder()
        for (ch in texto.replace("\r", "")) {
            act.append(if (ch == '\n') ' ' else ch)
            val fin = ch == '.' || ch == '!' || ch == '?' || ch == '…' || ch == '\n' || ch == ';' || ch == ':'
            if ((fin && act.length >= 25) || act.length >= max) { frases.add(act.toString().trim()); act.setLength(0) }
        }
        if (act.isNotBlank()) frases.add(act.toString().trim())
        return frases.filter { it.any { c -> c.isLetterOrDigit() } }
    }

    /** Lee un archivo de audio (WAV directamente; mp3, m4a, ogg, aac... con el decodificador del sistema). Máx. [maxSeg] s. */
    fun leer(ctx: Context, uri: Uri, maxSeg: Int = 40): Pcm {
        val cr = ctx.contentResolver
        val cab = ByteArray(12)
        var n = 0
        cr.openInputStream(uri)!!.use { n = it.read(cab) }
        if (n == 12 && String(cab, 0, 4, Charsets.ISO_8859_1) == "RIFF" && String(cab, 8, 4, Charsets.ISO_8859_1) == "WAVE") {
            val bytes = cr.openInputStream(uri)!!.use { it.readBytes() }
            val p = Wav.leer(bytes)
            if (p != null) { Registro.l("audio: WAV " + p.fm + " Hz, " + p.datos.size / p.fm.toFloat() + " s"); return p }
        }
        return decodificar(ctx, uri, maxSeg)
    }

    private fun decodificar(ctx: Context, uri: Uri, maxSeg: Int): Pcm {
        val ex = MediaExtractor()
        ex.setDataSource(ctx, uri, null)
        var pista = -1
        var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) { pista = i; fmt = f; break }
        }
        if (pista < 0 || fmt == null) { ex.release(); throw IllegalStateException("El archivo no tiene pista de audio") }
        ex.selectTrack(pista)
        val mime = fmt.getString(MediaFormat.KEY_MIME)!!
        var fm = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var canales = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        Registro.l("audio: decodificando $mime, $fm Hz, $canales canales")
        val dec = MediaCodec.createDecoderByType(mime)
        dec.configure(fmt, null, null, 0)
        dec.start()
        val info = MediaCodec.BufferInfo()
        var datos = ShortArray(fm * canales * 10)
        var usados = 0
        var entradaFin = false
        var salidaFin = false
        try {
            while (!salidaFin) {
                if (!entradaFin) {
                    val i = dec.dequeueInputBuffer(10000)
                    if (i >= 0) {
                        val b = dec.getInputBuffer(i)!!
                        val tam = ex.readSampleData(b, 0)
                        if (tam < 0) { dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); entradaFin = true }
                        else { dec.queueInputBuffer(i, 0, tam, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = dec.dequeueOutputBuffer(info, 10000)
                if (o >= 0) {
                    val b = dec.getOutputBuffer(o)!!
                    b.position(info.offset); b.limit(info.offset + info.size)
                    val sb = b.order(ByteOrder.nativeOrder()).asShortBuffer()
                    val k = sb.remaining()
                    if (usados + k > datos.size) datos = datos.copyOf(Math.max(datos.size * 2, usados + k))
                    sb.get(datos, usados, k)
                    usados += k
                    dec.releaseOutputBuffer(o, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) salidaFin = true
                    if (usados >= maxSeg * fm * canales) salidaFin = true
                } else if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = dec.outputFormat
                    fm = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); canales = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
            }
        } finally {
            try { dec.stop() } catch (e: Exception) { }
            dec.release(); ex.release()
        }
        val frames = usados / canales
        val mono = FloatArray(frames)
        for (i in 0 until frames) {
            var s = 0f
            for (c in 0 until canales) s += datos[i * canales + c] / 32768f
            mono[i] = s / canales
        }
        Registro.l("audio: decodificado " + frames / fm.toFloat() + " s a $fm Hz")
        return Pcm(fm, mono)
    }
}
