package com.optimo.clonavoz

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de todo lo que pasa (se guarda en un archivo al instante, así que sobrevive si Android mata la app por falta de
 * memoria). El botón «Copiar log» de la pantalla lo copia entero para pegarlo en el chat.
 */
object Registro {
    private const val MAX = 160_000
    private var archivo: File? = null
    private val sb = StringBuilder()
    private val hora = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    @Volatile var alCambiar: (() -> Unit)? = null

    @Synchronized
    fun iniciar(ctx: Context) {
        if (archivo != null) return
        val f = File(ctx.filesDir, "registro.txt")
        archivo = f
        var previo = ""
        try { if (f.exists()) previo = f.readText(Charsets.UTF_8) } catch (e: Exception) { }
        if (previo.length > MAX / 2) previo = previo.substring(previo.length - MAX / 2)
        if (previo.isNotEmpty()) {
            sb.append("======== SESIÓN ANTERIOR (si termina sin «cierre limpio», la app se cerró sola) ========\n")
            sb.append(previo)
            if (!previo.contains("[cierre limpio]")) sb.append("\n!!! La sesión anterior NO terminó limpia: probablemente Android la cerró (memoria) o se colgó. Mira la última línea de arriba.\n")
            sb.append("======== SESIÓN NUEVA ========\n")
        }
        try { f.writeText(sb.toString(), Charsets.UTF_8) } catch (e: Exception) { }
        l("ClonaVoz 0.1.0 · " + Build.MANUFACTURER + " " + Build.MODEL + " · Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") · ABIs " + Build.SUPPORTED_ABIS.joinToString(","))
        try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo(); am.getMemoryInfo(mi)
            l("RAM total " + (mi.totalMem / 1048576) + " MB · libre " + (mi.availMem / 1048576) + " MB · límite de montón Java " + (Runtime.getRuntime().maxMemory() / 1048576) + " MB · núcleos " + Runtime.getRuntime().availableProcessors())
        } catch (e: Throwable) { l("(no se pudo leer la RAM: " + e.message + ")") }
    }

    @Synchronized
    fun l(msg: String) {
        val linea = hora.format(Date()) + " " + msg + "\n"
        sb.append(linea)
        if (sb.length > MAX) sb.delete(0, sb.length - MAX)
        try { archivo?.appendText(linea, Charsets.UTF_8) } catch (e: Exception) { }
        alCambiar?.invoke()
    }

    fun e(msg: String, t: Throwable) {
        val pila = t.stackTrace.take(12).joinToString("\n    ") { it.toString() }
        l("ERROR " + msg + ": " + t.javaClass.name + ": " + (t.message ?: "") + "\n    " + pila + (t.cause?.let { "\n  causa: " + it.javaClass.name + ": " + it.message } ?: ""))
    }

    /** Memoria del proceso ahora mismo (para ver si se acerca al límite). */
    fun memoria(): String {
        val java = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576
        val nativa = Debug.getNativeHeapAllocatedSize() / 1048576
        val pss = try { Debug.getPss() / 1024 } catch (e: Throwable) { -1 }
        return "memoria: Java $java MB, nativa $nativa MB, total del proceso (PSS) $pss MB"
    }

    @Synchronized fun texto(): String = sb.toString()

    @Synchronized fun cola(n: Int): String {
        val s = sb.toString().trimEnd('\n')
        val lineas = s.split('\n')
        return lineas.takeLast(n).joinToString("\n")
    }

    @Synchronized
    fun borrar() { sb.setLength(0); try { archivo?.writeText("") } catch (e: Exception) { } ; l("(registro borrado)") }
}
