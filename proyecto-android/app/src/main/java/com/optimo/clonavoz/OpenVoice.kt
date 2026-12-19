package com.optimo.clonavoz

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/**
 * OpenVoice V2 en ONNX (tone_extract.onnx + tone_color.onnx + tone_config.json).
 *  - [huella]: de unos segundos de voz saca un vector (la «huella» del timbre).
 *  - [convertir]: coge un audio hablado y le cambia el timbre de la huella de origen a la de destino.
 * El audio entra como espectrograma de magnitud (STFT con ventana de Hann, relleno reflejado), igual que OpenVoice.
 */
class OpenVoice private constructor(
    private val env: OrtEnvironment,
    private val ext: OrtSession,
    private val col: OrtSession,
    val fm: Int, val nfft: Int, val hop: Int, val canales: Int
) {
    private val bins = nfft / 2 + 1
    private val ventana = FloatArray(nfft) { (0.5 - 0.5 * Math.cos(2.0 * Math.PI * it / nfft)).toFloat() }
    private val cosT = DoubleArray(nfft / 2) { Math.cos(-2.0 * Math.PI * it / nfft) }
    private val sinT = DoubleArray(nfft / 2) { Math.sin(-2.0 * Math.PI * it / nfft) }
    private val rev = IntArray(nfft).also { r ->
        var bitsN = 0; while ((1 shl bitsN) < nfft) bitsN++
        for (i in 0 until nfft) { var x = i; var y = 0; for (b in 0 until bitsN) { y = (y shl 1) or (x and 1); x = x shr 1 }; r[i] = y }
    }

    private fun fft(re: DoubleArray, im: DoubleArray) {
        val n = nfft
        for (i in 0 until n) { val j = rev[i]; if (j > i) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b } }
        var len = 2
        while (len <= n) {
            val paso = n / len
            var i = 0
            while (i < n) {
                for (k in 0 until len / 2) {
                    val wr = cosT[k * paso]; val wi = sinT[k * paso]
                    val u = i + k; val v = i + k + len / 2
                    val tr = re[v] * wr - im[v] * wi; val ti = re[v] * wi + im[v] * wr
                    re[v] = re[u] - tr; im[v] = im[u] - ti
                    re[u] = re[u] + tr; im[u] = im[u] + ti
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** Espectrograma de magnitud, ordenado por tramas: datos[trama * bins + bin]. Devuelve (datos, nº de tramas). */
    fun espectro(w: FloatArray): Pair<FloatArray, Int> {
        val pad = (nfft - hop) / 2
        if (w.size <= pad + 1) throw IllegalArgumentException("Audio demasiado corto (" + w.size + " muestras)")
        val p = FloatArray(w.size + 2 * pad)
        System.arraycopy(w, 0, p, pad, w.size)
        for (i in 0 until pad) { p[pad - 1 - i] = w[i + 1]; p[pad + w.size + i] = w[w.size - 2 - i] }
        val tramas = 1 + (p.size - nfft) / hop
        val out = FloatArray(tramas * bins)
        val re = DoubleArray(nfft); val im = DoubleArray(nfft)
        for (t in 0 until tramas) {
            val o = t * hop
            for (j in 0 until nfft) { re[j] = (p[o + j] * ventana[j]).toDouble(); im[j] = 0.0 }
            fft(re, im)
            for (b in 0 until bins) out[t * bins + b] = Math.sqrt(re[b] * re[b] + im[b] * im[b] + 1e-6).toFloat()
        }
        return Pair(out, tramas)
    }

    private fun nombre(s: OrtSession, preferido: String, entrada: Boolean): String {
        val nombres = if (entrada) s.inputNames else s.outputNames
        return if (nombres.contains(preferido)) preferido else nombres.first()
    }

    fun huella(w: FloatArray): FloatArray {
        val (esp, tramas) = espectro(w)
        val ent = nombre(ext, "input", true)
        val t = OnnxTensor.createTensor(env, FloatBuffer.wrap(esp), longArrayOf(1L, tramas.toLong(), bins.toLong()))
        try {
            ext.run(mapOf(ent to t)).use { r ->
                val o = r.get(0) as OnnxTensor
                val fb = o.floatBuffer
                val v = FloatArray(fb.remaining()); fb.get(v)
                if (v.size != canales) throw IllegalStateException("La huella tiene " + v.size + " valores y se esperaban " + canales)
                return v
            }
        } finally { t.close() }
    }

    fun convertir(w: FloatArray, origen: FloatArray, destino: FloatArray, tau: Float): FloatArray {
        val (esp, tramas) = espectro(w)
        // el convertidor quiere [1, bins, tramas]
        val tr = FloatArray(esp.size)
        for (t in 0 until tramas) for (b in 0 until bins) tr[b * tramas + t] = esp[t * bins + b]
        val tensores = ArrayList<OnnxTensor>()
        try {
            val m = HashMap<String, OnnxTensor>()
            fun poner(k: String, t: OnnxTensor) { tensores.add(t); m[k] = t }
            poner("audio", OnnxTensor.createTensor(env, FloatBuffer.wrap(tr), longArrayOf(1L, bins.toLong(), tramas.toLong())))
            poner("audio_length", OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(tramas.toLong())), longArrayOf(1L)))
            poner("src_tone", OnnxTensor.createTensor(env, FloatBuffer.wrap(origen), longArrayOf(1L, canales.toLong(), 1L)))
            poner("dest_tone", OnnxTensor.createTensor(env, FloatBuffer.wrap(destino), longArrayOf(1L, canales.toLong(), 1L)))
            poner("tau", OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(tau)), longArrayOf(1L)))
            col.run(m).use { r ->
                val o = (if (r.get("converted_audio").isPresent) r.get("converted_audio").get() else r.get(0)) as OnnxTensor
                val fb = o.floatBuffer
                val v = FloatArray(fb.remaining()); fb.get(v)
                return v
            }
        } finally { for (t in tensores) { try { t.close() } catch (e: Exception) { } } }
    }

    fun cerrar() { try { ext.close() } catch (e: Exception) { }; try { col.close() } catch (e: Exception) { } }

    companion object {
        fun faltan(dir: File): List<String> =
            listOf("tone_extract.onnx", "tone_color.onnx", "tone_config.json").filter { !File(dir, it).exists() }

        fun cargar(dir: File): OpenVoice {
            val f = faltan(dir)
            if (f.isNotEmpty()) throw IllegalStateException("Faltan archivos de OpenVoice: " + f.joinToString(", "))
            val j = JSONObject(File(dir, "tone_config.json").readText(Charsets.UTF_8))
            val d = j.optJSONObject("data")
            val fm = d?.optInt("sampling_rate", 22050) ?: 22050
            val nfft = d?.optInt("filter_length", 1024) ?: 1024
            val hop = d?.optInt("hop_length", 256) ?: 256
            val gin = j.optJSONObject("model")?.optInt("gin_channels", 256) ?: 256
            Registro.l("OpenVoice config: $fm Hz, fft $nfft, hop $hop, canales $gin")
            if (nfft and (nfft - 1) != 0) throw IllegalStateException("filter_length $nfft no es potencia de 2")
            val env = OrtEnvironment.getEnvironment()
            val hilos = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors()))
            fun sesion(nombre: String): OrtSession {
                val t0 = System.currentTimeMillis()
                Registro.l("» cargando $nombre (" + File(dir, nombre).length() / 1048576 + " MB)... " + Registro.memoria())
                val op = OrtSession.SessionOptions()
                op.setIntraOpNumThreads(hilos)
                op.setMemoryPatternOptimization(false)
                val s = env.createSession(File(dir, nombre).absolutePath, op)
                Registro.l("  $nombre cargado en " + (System.currentTimeMillis() - t0) + " ms. " + Registro.memoria())
                Registro.l("  entradas: " + s.inputInfo.entries.joinToString(" | ") { it.key + " " + it.value.info })
                Registro.l("  salidas : " + s.outputInfo.entries.joinToString(" | ") { it.key + " " + it.value.info })
                return s
            }
            val ext = sesion("tone_extract.onnx")
            val col = try { sesion("tone_color.onnx") } catch (e: Throwable) { ext.close(); throw e }
            val necesarios = listOf("audio", "audio_length", "src_tone", "dest_tone", "tau")
            val sobran = necesarios.filter { !col.inputNames.contains(it) }
            if (sobran.isNotEmpty()) Registro.l("AVISO: tone_color no tiene las entradas esperadas $sobran (tiene " + col.inputNames + "). Probablemente fallará.")
            return OpenVoice(env, ext, col, fm, nfft, hop, gin)
        }
    }
}
