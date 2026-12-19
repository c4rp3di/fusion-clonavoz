package com.optimo.clonavoz

import android.content.Context
import java.io.File

/** Orquesta todo: carga los modelos, saca las huellas y convierte frase a frase. Todo queda en el [Registro]. */
class Clonador(ctx: Context) {
    val dir = File(ctx.filesDir, "ov").also { it.mkdirs() }
    private var ov: OpenVoice? = null
    private var piper: Piper? = null
    private var huellaOrigen: FloatArray? = null
    private var huellaDestino: FloatArray? = null
    private var muestraDeLaHuella: Pcm? = null
    @Volatile var cancelar = false

    fun estado(): String {
        val a = OpenVoice.faltan(dir); val b = Piper.faltan(dir)
        val s1 = if (a.isEmpty()) "OpenVoice: listo (" + (File(dir, "tone_color.onnx").length() / 1048576) + " MB)" else "OpenVoice: faltan " + a.joinToString(", ")
        val s2 = if (b.isEmpty()) "Voz Piper: lista (" + (File(dir, "piper.onnx").length() / 1048576) + " MB)" else "Voz Piper: faltan " + b.joinToString(", ")
        return s1 + "\n" + s2
    }

    /** Tras importar archivos nuevos: olvida lo cargado. */
    @Synchronized fun reiniciar() {
        ov?.cerrar(); ov = null
        piper?.cerrar(); piper = null
        huellaOrigen = null; huellaDestino = null; muestraDeLaHuella = null
        Registro.l("(modelos descargados de memoria)")
    }

    @Synchronized private fun asegurar() {
        if (ov == null) ov = OpenVoice.cargar(dir)
        if (piper == null) piper = Piper.cargar(dir)
    }

    /** La parte de [ref] más fuerte de [maxSeg] segundos (la huella no necesita más y así tarda menos). */
    private fun mejorTrozo(x: FloatArray, fm: Int, maxSeg: Int): FloatArray {
        val n = maxSeg * fm
        if (x.size <= n) return x
        var mejor = 0; var mejorR = -1.0
        var ini = 0
        while (ini + n <= x.size) {
            val r = Audio.rms(x.copyOfRange(ini, ini + n))
            if (r > mejorR) { mejorR = r; mejor = ini }
            ini += fm
        }
        return x.copyOfRange(mejor, mejor + n)
    }

    private fun coseno(a: FloatArray, b: FloatArray): Double {
        var ab = 0.0; var aa = 0.0; var bb = 0.0
        for (i in a.indices) { ab += a[i] * b[i]; aa += a[i] * a[i]; bb += b[i] * b[i] }
        return ab / Math.sqrt(aa * bb + 1e-12)
    }

    private fun estadistica(nombre: String, x: FloatArray) {
        var malos = 0; for (v in x) if (v.isNaN() || v.isInfinite()) malos++
        Registro.l("  $nombre: " + x.size + " valores, pico " + "%.3f".format(Audio.pico(x)) + ", rms " + "%.4f".format(Audio.rms(x)) + (if (malos > 0) ", ¡$malos NaN/inf!" else ""))
    }

    fun clonar(muestra: Pcm, texto: String, tau: Float, estado: (String) -> Unit): Pcm {
        val t0 = System.currentTimeMillis()
        cancelar = false
        Registro.l("=== CLONAR === texto " + texto.length + " letras, tau $tau, muestra " + "%.1f".format(muestra.datos.size / muestra.fm.toFloat()) + " s a " + muestra.fm + " Hz")
        estado("Cargando modelos...")
        asegurar()
        val o = ov!!; val p = piper!!
        Registro.l(Registro.memoria())

        if (huellaDestino == null || muestraDeLaHuella !== muestra) {
            estado("Analizando tu muestra...")
            Registro.l("» huella de la muestra")
            val t = System.currentTimeMillis()
            var w = if (muestra.fm != o.fm) Audio.remuestrear(muestra.datos, muestra.fm, o.fm) else muestra.datos
            w = Audio.normalizar(mejorTrozo(w, o.fm, 15), 0.95f)
            Registro.l("  muestra usada: " + "%.1f".format(w.size / o.fm.toFloat()) + " s, rms " + "%.4f".format(Audio.rms(w)))
            if (w.size < o.fm * 3) Registro.l("  AVISO: muestra muy corta (<3 s); la huella será pobre")
            huellaDestino = o.huella(w); muestraDeLaHuella = muestra
            Registro.l("  huella destino lista en " + (System.currentTimeMillis() - t) + " ms")
            estadistica("huella destino", huellaDestino!!)
        }
        if (huellaOrigen == null) {
            estado("Analizando la voz Piper...")
            Registro.l("» huella de la voz Piper (lee una frase de referencia)")
            val t = System.currentTimeMillis()
            val ref = "En un lugar de la Mancha, de cuyo nombre no quiero acordarme, no ha mucho tiempo que vivía un hidalgo de los de lanza en astillero, adarga antigua, rocín flaco y galgo corredor."
            val a = p.hablar(ref)
            var w = if (p.fm != o.fm) Audio.remuestrear(a, p.fm, o.fm) else a
            w = Audio.normalizar(w, 0.95f)
            huellaOrigen = o.huella(w)
            Registro.l("  huella origen lista en " + (System.currentTimeMillis() - t) + " ms (audio de referencia " + "%.1f".format(w.size / o.fm.toFloat()) + " s)")
            estadistica("huella origen", huellaOrigen!!)
        }
        val cos = coseno(huellaOrigen!!, huellaDestino!!)
        Registro.l("  parecido entre la voz Piper y tu muestra (coseno de huellas): " + "%.3f".format(cos) + "  (1 = idénticas; si es ~1 la clonación no cambiará nada)")

        val frases = Audio.trocear(texto)
        Registro.l("  texto troceado en " + frases.size + " frases")
        val salida = ArrayList<FloatArray>()
        var totalAudio = 0.0; var totalConv = 0.0; var totalPiper = 0.0
        for ((i, f) in frases.withIndex()) {
            if (cancelar) { Registro.l("(cancelado)"); break }
            estado("Frase " + (i + 1) + " de " + frases.size + "...")
            Registro.l("» frase " + (i + 1) + "/" + frases.size + ": «" + f.take(60) + (if (f.length > 60) "…" else "") + "»")
            val tp = System.currentTimeMillis()
            val a = p.hablar(f)
            val base = Audio.normalizar(if (p.fm != o.fm) Audio.remuestrear(a, p.fm, o.fm) else a, 0.95f)
            val dp = System.currentTimeMillis() - tp
            val tc = System.currentTimeMillis()
            val c = o.convertir(base, huellaOrigen!!, huellaDestino!!, tau)
            val dc = System.currentTimeMillis() - tc
            val dur = base.size / o.fm.toDouble()
            Registro.l("  Piper " + dp + " ms · conversión " + dc + " ms · audio " + "%.1f".format(dur) + " s (conversión x" + "%.2f".format(dc / 1000.0 / dur) + " del tiempo real) · " + Registro.memoria())
            estadistica("convertido", c)
            salida.add(Audio.normalizar(c, 0.9f))
            salida.add(FloatArray((0.15 * o.fm).toInt()))
            totalAudio += dur; totalConv += dc / 1000.0; totalPiper += dp / 1000.0
        }
        val total = salida.sumOf { it.size }
        val todo = FloatArray(total)
        var pos = 0
        for (s in salida) { System.arraycopy(s, 0, todo, pos, s.size); pos += s.size }
        val seg = (System.currentTimeMillis() - t0) / 1000.0
        Registro.l("=== LISTO === audio " + "%.1f".format(totalAudio) + " s generados en " + "%.1f".format(seg) + " s (Piper " + "%.1f".format(totalPiper) + " s + conversión " + "%.1f".format(totalConv) + " s). " + Registro.memoria())
        return Pcm(o.fm, todo)
    }
}
