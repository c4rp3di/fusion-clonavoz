package com.optimo.clonavoz

import java.io.ByteArrayOutputStream

/** Audio mono en coma flotante (-1..1) con su frecuencia de muestreo. */
class Pcm(val fm: Int, val datos: FloatArray)

/** Lectura y escritura de WAV. Lógica pura (sin Android). */
object Wav {

    private fun le16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    private fun le32(b: ByteArray, o: Int): Long =
        (le16(b, o).toLong()) or (le16(b, o + 2).toLong() shl 16)

    /**
     * Lee un WAV PCM de 16 bits (o 8/24/32 bits, o float de 32) y lo devuelve en mono.
     * Tolera cabeceras con tamaño 0 o 0xFFFFFFFF (algunos motores de voz las dejan así al escribir en archivo).
     */
    fun leer(b: ByteArray): Pcm? {
        if (b.size < 44) return null
        if (String(b, 0, 4, Charsets.ISO_8859_1) != "RIFF" || String(b, 8, 4, Charsets.ISO_8859_1) != "WAVE") return null
        var pos = 12
        var formato = 0
        var canales = 1
        var fm = 0
        var bits = 16
        var datosIni = -1
        var datosLen = 0
        while (pos + 8 <= b.size) {
            val id = String(b, pos, 4, Charsets.ISO_8859_1)
            var tam = le32(b, pos + 4)
            val cuerpo = pos + 8
            if (id == "fmt " && cuerpo + 16 <= b.size) {
                formato = le16(b, cuerpo)
                canales = le16(b, cuerpo + 2)
                fm = le32(b, cuerpo + 4).toInt()
                bits = le16(b, cuerpo + 14)
                // WAVE_FORMAT_EXTENSIBLE: el formato real va en el subformato
                if (formato == 0xFFFE && tam >= 26 && cuerpo + 26 <= b.size) formato = le16(b, cuerpo + 24)
            } else if (id == "data") {
                datosIni = cuerpo
                val resto = (b.size - cuerpo).toLong()
                if (tam == 0L || tam > resto) tam = resto
                datosLen = tam.toInt()
                break
            }
            if (tam < 0 || cuerpo + tam > b.size) break
            pos = (cuerpo + tam + (tam and 1L)).toInt()
        }
        if (datosIni < 0 || fm <= 0 || canales < 1) return null
        val bytesMuestra = bits / 8
        if (bytesMuestra < 1) return null
        val trama = bytesMuestra * canales
        val n = datosLen / trama
        val out = FloatArray(n)
        for (i in 0 until n) {
            var suma = 0f
            for (c in 0 until canales) {
                val o = datosIni + i * trama + c * bytesMuestra
                val v: Float = when {
                    formato == 3 && bits == 32 -> java.lang.Float.intBitsToFloat(le32(b, o).toInt())
                    bits == 16 -> le16(b, o).toShort() / 32768f
                    bits == 8 -> ((b[o].toInt() and 0xFF) - 128) / 128f
                    bits == 24 -> (((b[o + 2].toInt() shl 16) or ((b[o + 1].toInt() and 0xFF) shl 8) or (b[o].toInt() and 0xFF)) / 8388608f)
                    bits == 32 -> le32(b, o).toInt() / 2147483648f
                    else -> 0f
                }
                suma += v
            }
            out[i] = suma / canales
        }
        return Pcm(fm, out)
    }

    fun aShort(x: FloatArray): ShortArray {
        val s = ShortArray(x.size)
        for (i in x.indices) {
            val v = Math.round(x[i] * 32767f)
            s[i] = (if (v > 32767) 32767 else if (v < -32768) -32768 else v).toShort()
        }
        return s
    }

    /** Muestras de 16 bits little-endian, sin cabecera (lo que espera SynthesisCallback.audioAvailable). */
    fun bytes16(x: FloatArray): ByteArray {
        val s = aShort(x)
        val b = ByteArray(s.size * 2)
        for (i in s.indices) {
            b[2 * i] = (s[i].toInt() and 0xFF).toByte()
            b[2 * i + 1] = ((s[i].toInt() shr 8) and 0xFF).toByte()
        }
        return b
    }

    fun escribir16(fm: Int, mono: ShortArray): ByteArray {
        val datos = mono.size * 2
        val o = ByteArrayOutputStream(44 + datos)
        fun i32(v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF); o.write((v shr 16) and 0xFF); o.write((v shr 24) and 0xFF) }
        fun i16(v: Int) { o.write(v and 0xFF); o.write((v shr 8) and 0xFF) }
        o.write("RIFF".toByteArray(Charsets.ISO_8859_1)); i32(36 + datos)
        o.write("WAVE".toByteArray(Charsets.ISO_8859_1))
        o.write("fmt ".toByteArray(Charsets.ISO_8859_1)); i32(16); i16(1); i16(1); i32(fm); i32(fm * 2); i16(2); i16(16)
        o.write("data".toByteArray(Charsets.ISO_8859_1)); i32(datos)
        for (v in mono) { o.write(v.toInt() and 0xFF); o.write((v.toInt() shr 8) and 0xFF) }
        return o.toByteArray()
    }
}
