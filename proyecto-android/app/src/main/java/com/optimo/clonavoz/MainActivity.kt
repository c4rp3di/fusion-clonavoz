package com.optimo.clonavoz

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import java.io.File

class MainActivity : Activity() {
    private lateinit var clon: Clonador
    private lateinit var tvEstado: TextView
    private lateinit var tvMuestra: TextView
    private lateinit var tvLog: TextView
    private lateinit var tvTau: TextView
    private lateinit var etTexto: EditText
    private lateinit var btClonar: Button
    private lateinit var btGrabar: Button
    private var muestra: Pcm? = null
    private var resultado: Pcm? = null
    private var tau = 0.3f
    private var pista: AudioTrack? = null
    @Volatile private var trabajando = false
    @Volatile private var grabando = false
    private var hiloGrabacion: Thread? = null

    private val RC_OV = 1; private val RC_PIPER = 2; private val RC_MUESTRA = 3; private val RC_GUARDAR = 4; private val RC_PERMISO = 5

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun boton(t: String, f: () -> Unit): Button {
        val b = Button(this); b.text = t; b.isAllCaps = false; b.setTextColor(Color.WHITE)
        b.setBackgroundColor(Color.parseColor("#2F5D8C")); b.setOnClickListener { f() }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.topMargin = dp(6); b.layoutParams = lp
        return b
    }

    private fun texto(t: String, tam: Float = 14f, color: String = "#E8E8E8"): TextView {
        val v = TextView(this); v.text = t; v.textSize = tam; v.setTextColor(Color.parseColor(color))
        v.setPadding(0, dp(6), 0, dp(2)); return v
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Registro.iniciar(applicationContext)
        val previo = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Registro.e("EXCEPCIÓN NO CONTROLADA (la app se cierra)", e)
            previo?.uncaughtException(t, e)
        }
        clon = Clonador(applicationContext)

        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL; col.setPadding(dp(16), dp(16), dp(16), dp(24))
        val scroll = ScrollView(this); scroll.setBackgroundColor(Color.parseColor("#14121F")); scroll.addView(col)
        setContentView(scroll)

        col.addView(texto("ClonaVoz", 24f, "#FFFFFF"))
        col.addView(texto("Prueba de clonación de timbre (OpenVoice V2 + voz Piper). Todo queda en el registro de abajo.", 13f, "#B8B8C8"))

        col.addView(texto("1. Modelos", 17f, "#9CC4FF"))
        tvEstado = texto("", 13f); col.addView(tvEstado)
        col.addView(boton("Descargar OpenVoice (160 MB, de Hugging Face)") { descargar(Descarga.OPENVOICE) })
        col.addView(boton("Descargar una voz Piper de ejemplo en español (davefx, ~60 MB)") { descargar(Descarga.PIPER_EJEMPLO) })
        col.addView(boton("Importar OpenVoice (elige a la vez tone_extract.onnx, tone_color.onnx y tone_config.json)") { elegir(RC_OV, "*/*", true) })
        col.addView(boton("Importar voz Piper (elige a la vez el .onnx y el .onnx.json)") { elegir(RC_PIPER, "*/*", true) })

        col.addView(texto("2. Voz que quieres copiar (5-15 s hablando)", 17f, "#9CC4FF"))
        tvMuestra = texto("Sin muestra", 13f); col.addView(tvMuestra)
        col.addView(boton("Elegir archivo de audio") { elegir(RC_MUESTRA, "audio/*", false) })
        btGrabar = boton("Grabar con el micrófono (toca otra vez para parar)") { alternarGrabacion() }
        col.addView(btGrabar)

        col.addView(texto("3. Texto", 17f, "#9CC4FF"))
        etTexto = EditText(this)
        etTexto.setText("Hola, esta es una prueba de mi voz clonada. Quiero comprobar si el timbre se parece y si suena natural al leer una página web.")
        etTexto.setTextColor(Color.WHITE); etTexto.setBackgroundColor(Color.parseColor("#262338"))
        etTexto.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        etTexto.minLines = 3; etTexto.gravity = Gravity.TOP; etTexto.setPadding(dp(10), dp(10), dp(10), dp(10))
        col.addView(etTexto)

        tvTau = texto("", 13f); col.addView(tvTau)
        val sb = SeekBar(this); sb.max = 80; sb.progress = 20   // tau 0,1..0,9
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { tau = 0.1f + p / 100f; pintarTau() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(sb); pintarTau()

        btClonar = boton("Clonar y reproducir") { clonar() }
        col.addView(btClonar)
        col.addView(boton("Parar") { clon.cancelar = true; pista?.let { try { it.stop() } catch (e: Exception) { } } })
        col.addView(boton("Guardar el audio (WAV)") { guardar() })

        col.addView(texto("Registro", 17f, "#9CC4FF"))
        col.addView(boton("COPIAR LOG (para pegarlo en el chat)") { copiarLog() })
        col.addView(boton("Borrar log") { Registro.borrar() })
        tvLog = TextView(this); tvLog.typeface = Typeface.MONOSPACE; tvLog.textSize = 10f
        tvLog.setTextColor(Color.parseColor("#C8E6C9")); tvLog.setTextIsSelectable(true)
        col.addView(tvLog)

        Registro.alCambiar = { runOnUiThread { pintarLog() } }
        refrescar()
        pintarLog()
    }

    override fun onDestroy() {
        Registro.l("[cierre limpio]")
        Registro.alCambiar = null
        super.onDestroy()
    }

    private fun descargar(lista: List<Descarga.Item>) {
        if (trabajando) { Toast.makeText(this, "Espera a que termine lo que está en marcha", Toast.LENGTH_SHORT).show(); return }
        trabajando = true
        Thread {
            try {
                clon.reiniciar()
                Descarga.bajar(clon.dir, lista) { s -> runOnUiThread { tvEstado.text = s } }
            } catch (e: Throwable) { Registro.e("descargando", e) }
            trabajando = false
            runOnUiThread { refrescar() }
        }.start()
    }

    private fun pintarTau() { tvTau.text = "Fuerza del cambio de timbre (tau): " + "%.2f".format(tau) + "   (bajo = estable, alto = más parecido pero con más riesgo de sonidos raros)" }
    private fun pintarLog() { tvLog.text = Registro.cola(60) }
    private fun refrescar() { tvEstado.text = clon.estado() }

    private fun copiarLog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("log ClonaVoz", Registro.texto()))
        Toast.makeText(this, "Log copiado (" + Registro.texto().length / 1024 + " KB). Pégalo en el chat.", Toast.LENGTH_LONG).show()
    }

    private fun elegir(rc: Int, tipo: String, varios: Boolean) {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE); i.type = tipo
        if (varios) i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        startActivityForResult(i, rc)
    }

    private fun nombreDe(u: Uri): String {
        try {
            contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) return it.getString(0) ?: "" }
        } catch (e: Exception) { }
        return u.lastPathSegment ?: ""
    }

    private fun copiar(u: Uri, destino: String) {
        val f = File(clon.dir, destino)
        val tmp = File(clon.dir, destino + ".tmp")
        contentResolver.openInputStream(u)!!.use { ent -> tmp.outputStream().use { sal -> ent.copyTo(sal, 1 shl 20) } }
        if (f.exists()) f.delete()
        tmp.renameTo(f)
        Registro.l("importado " + destino + " (" + f.length() / 1024 + " KB)")
    }

    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        if (res != RESULT_OK || data == null) return
        when (rc) {
            RC_OV, RC_PIPER -> {
                val uris = ArrayList<Uri>()
                data.clipData?.let { for (i in 0 until it.itemCount) uris.add(it.getItemAt(i).uri) }
                data.data?.let { if (uris.isEmpty()) uris.add(it) }
                Thread {
                    try {
                        clon.reiniciar()
                        for (u in uris) {
                            val n = nombreDe(u).lowercase()
                            Registro.l("archivo elegido: $n")
                            val destino = when {
                                rc == RC_OV && n.contains("tone_extract") && n.endsWith(".onnx") -> "tone_extract.onnx"
                                rc == RC_OV && n.contains("tone_color") && n.endsWith(".onnx") -> "tone_color.onnx"
                                rc == RC_OV && n.contains("tone_config") && n.endsWith(".json") -> "tone_config.json"
                                rc == RC_PIPER && n.endsWith(".onnx.json") -> "piper.onnx.json"
                                rc == RC_PIPER && n.endsWith(".onnx") -> "piper.onnx"
                                else -> null
                            }
                            if (destino == null) Registro.l("  (ignorado: no es de los esperados)") else copiar(u, destino)
                        }
                    } catch (e: Throwable) { Registro.e("importando", e) }
                    runOnUiThread { refrescar() }
                }.start()
            }
            RC_MUESTRA -> {
                val u = data.data ?: return
                Thread {
                    try {
                        Registro.l("» leyendo muestra " + nombreDe(u))
                        val p = Audio.leer(applicationContext, u)
                        muestra = p
                        runOnUiThread { tvMuestra.text = nombreDe(u) + " · " + "%.1f".format(p.datos.size / p.fm.toFloat()) + " s" }
                    } catch (e: Throwable) { Registro.e("leyendo la muestra", e) }
                }.start()
            }
            RC_GUARDAR -> {
                val u = data.data ?: return
                val r = resultado ?: return
                try {
                    contentResolver.openOutputStream(u)!!.use { it.write(Wav.escribir16(r.fm, Wav.aShort(r.datos))) }
                    Registro.l("WAV guardado")
                    Toast.makeText(this, "Guardado", Toast.LENGTH_SHORT).show()
                } catch (e: Throwable) { Registro.e("guardando WAV", e) }
            }
        }
    }

    private fun guardar() {
        if (resultado == null) { Toast.makeText(this, "Todavía no hay audio", Toast.LENGTH_SHORT).show(); return }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT)
        i.addCategory(Intent.CATEGORY_OPENABLE); i.type = "audio/wav"; i.putExtra(Intent.EXTRA_TITLE, "voz_clonada.wav")
        startActivityForResult(i, RC_GUARDAR)
    }

    // ---------------------------------------------------------------- grabar muestra

    private fun alternarGrabacion() {
        if (grabando) { grabando = false; return }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RC_PERMISO); return
        }
        grabando = true
        btGrabar.text = "Grabando... toca para parar (máx. 15 s)"
        hiloGrabacion = Thread {
            try {
                val fm = 44100
                val minimo = AudioRecord.getMinBufferSize(fm, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                val rec = AudioRecord(MediaRecorder.AudioSource.MIC, fm, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimo, fm))
                if (rec.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("No se pudo abrir el micrófono")
                val datos = ShortArray(fm * 15)
                var n = 0
                rec.startRecording()
                val buf = ShortArray(4096)
                while (grabando && n < datos.size) {
                    val k = rec.read(buf, 0, Math.min(buf.size, datos.size - n))
                    if (k <= 0) break
                    System.arraycopy(buf, 0, datos, n, k); n += k
                }
                rec.stop(); rec.release()
                val f = FloatArray(n) { datos[it] / 32768f }
                muestra = Pcm(fm, f)
                Registro.l("grabados " + "%.1f".format(n / fm.toFloat()) + " s, pico " + "%.2f".format(Audio.pico(f)) + ", rms " + "%.4f".format(Audio.rms(f)))
                runOnUiThread { tvMuestra.text = "Grabación del micrófono · " + "%.1f".format(n / fm.toFloat()) + " s" }
            } catch (e: Throwable) { Registro.e("grabando", e) }
            grabando = false
            runOnUiThread { btGrabar.text = "Grabar con el micrófono (toca otra vez para parar)" }
        }
        hiloGrabacion!!.start()
    }

    override fun onRequestPermissionsResult(rc: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(rc, perms, res)
        if (rc == RC_PERMISO && res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) alternarGrabacion()
        else Registro.l("permiso de micrófono denegado")
    }

    // ---------------------------------------------------------------- clonar y reproducir

    private fun clonar() {
        if (trabajando) return
        val m = muestra
        if (m == null) { Toast.makeText(this, "Falta la muestra de voz", Toast.LENGTH_SHORT).show(); return }
        val t = etTexto.text.toString()
        if (t.isBlank()) return
        trabajando = true
        btClonar.isEnabled = false
        Thread {
            try {
                val r = clon.clonar(m, t, tau) { s -> runOnUiThread { btClonar.text = s } }
                resultado = r
                reproducir(r)
            } catch (e: Throwable) {
                Registro.e("al clonar", e)
                if (e is OutOfMemoryError) Registro.l("!!! Sin memoria. Cierra otras apps y vuelve a probar; copia el log.")
            }
            trabajando = false
            runOnUiThread { btClonar.isEnabled = true; btClonar.text = "Clonar y reproducir" }
        }.start()
    }

    private fun reproducir(r: Pcm) {
        try {
            pista?.release()
            val s = Wav.aShort(r.datos)
            val p = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(r.fm).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(Math.max(2, s.size * 2))
                .setTransferMode(AudioTrack.MODE_STATIC).build()
            p.write(s, 0, s.size)
            pista = p
            p.play()
            Registro.l("reproduciendo " + "%.1f".format(r.datos.size / r.fm.toFloat()) + " s")
        } catch (e: Throwable) { Registro.e("reproduciendo", e) }
    }
}
