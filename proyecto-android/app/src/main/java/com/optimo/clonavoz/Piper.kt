package com.optimo.clonavoz

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Voz de Piper (.onnx + .onnx.json). Texto -> fonemas con [Fonemas] (las reglas de Optimo Voces) -> audio. */
class Piper private constructor(
    private val env: OrtEnvironment,
    private var sesion: OrtSession,
    private val ruta: String,
    private val mapa: Map<String, IntArray>,
    val fm: Int, private val ruido: Float, private val ruidoW: Float, private val longitud: Float
) {
    fun hablar(texto: String): FloatArray {
        try {
            return hablarUnaVez(texto)
        } catch (e: ai.onnxruntime.OrtException) {
            // Fallo visto en el móvil: la 2ª vez que se repite una frase, ONNX Runtime da un error de Reshape.
            // Se registra con detalle y se reintenta con una sesión nueva.
            Registro.e("Piper falló con «" + texto.take(40) + "» (se reintenta con una sesión nueva)", e)
            try { sesion.close() } catch (x: Exception) { }
            sesion = crearSesion(env, ruta)
            return hablarUnaVez(texto)
        }
    }

    private fun hablarUnaVez(texto: String): FloatArray {
        val fon = Fonemas.fonemizar(texto)
        val ids = Fonemas.ids(fon, mapa)
        Registro.l("  Piper: " + ids.size + " ids, fonemas «" + fon.take(50) + (if (fon.length > 50) "…" else "") + "»")
        if (ids.size < 4) throw IllegalStateException("El texto no produce fonemas: «" + texto.take(40) + "»")
        val ent = HashMap<String, OnnxTensor>()
        try {
            ent["input"] = OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1L, ids.size.toLong()))
            ent["input_lengths"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(ids.size.toLong())), longArrayOf(1L))
            ent["scales"] = OnnxTensor.createTensor(env, FloatBuffer.wrap(floatArrayOf(ruido, longitud, ruidoW)), longArrayOf(3L))
            if (sesion.inputNames.contains("sid")) ent["sid"] = OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(0L)), longArrayOf(1L))
            sesion.run(ent).use { r ->
                val fb = (r.get(0) as OnnxTensor).floatBuffer
                val a = FloatArray(fb.remaining()); fb.get(a)
                return Audio.normalizar(a, 0.85f)
            }
        } finally { for (t in ent.values) { try { t.close() } catch (e: Exception) { } } }
    }

    fun cerrar() { try { sesion.close() } catch (e: Exception) { } }

    companion object {
        private fun crearSesion(env: OrtEnvironment, ruta: String): OrtSession {
            val op = OrtSession.SessionOptions()
            op.setIntraOpNumThreads(Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())))
            op.setMemoryPatternOptimization(false)   // con formas dinámicas da errores raros en algunos móviles
            return env.createSession(ruta, op)
        }

        fun faltan(dir: File): List<String> = listOf("piper.onnx", "piper.onnx.json").filter { !File(dir, it).exists() }

        fun cargar(dir: File): Piper {
            val f = faltan(dir)
            if (f.isNotEmpty()) throw IllegalStateException("Faltan archivos de la voz Piper: " + f.joinToString(", "))
            val j = JSONObject(File(dir, "piper.onnx.json").readText(Charsets.UTF_8))
            val fm = j.getJSONObject("audio").optInt("sample_rate", 22050)
            val inf = j.optJSONObject("inference")
            val ruido = (inf?.optDouble("noise_scale", 0.667) ?: 0.667).toFloat()
            val longitud = (inf?.optDouble("length_scale", 1.0) ?: 1.0).toFloat()
            val ruidoW = (inf?.optDouble("noise_w", 0.8) ?: 0.8).toFloat()
            val pim = j.getJSONObject("phoneme_id_map")
            val mapa = HashMap<String, IntArray>()
            for (k in pim.keys()) { val a = pim.getJSONArray(k); mapa[k] = IntArray(a.length()) { a.getInt(it) } }
            Registro.l("» cargando voz Piper (" + File(dir, "piper.onnx").length() / 1048576 + " MB, $fm Hz, " + mapa.size + " símbolos, fonemas tipo " + (j.optJSONObject("espeak")?.optString("voice", "?") ?: "?") + ")")
            val env = OrtEnvironment.getEnvironment()
            val ruta = File(dir, "piper.onnx").absolutePath
            val s = crearSesion(env, ruta)
            Registro.l("  Piper cargado. entradas: " + s.inputNames + ". " + Registro.memoria())
            return Piper(env, s, ruta, mapa, fm, ruido, ruidoW, longitud)
        }
    }
}
