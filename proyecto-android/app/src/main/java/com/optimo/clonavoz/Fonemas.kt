package com.optimo.clonavoz

import java.text.Normalizer
import java.util.Locale

/**
 * Texto en español -> fonemas IPA, por reglas (español de España: distinción z/c = θ, yeísmo).
 * Es lo que usa el motor neuronal en el móvil, y es lo mismo que se escribe en metadata_fonemas.csv al exportar el
 * dataset, para que el entrenamiento (Colab, --data.phoneme_type text) y la voz del móvil usen exactamente los mismos
 * fonemas. Todos los símbolos existen en el mapa de fonemas por defecto de Piper. Lógica pura (sin Android).
 *
 * Salida como la de espeak: palabras separadas por espacio, puntuación (, ; : . ? !) pegada a la palabra anterior y
 * la marca de acento ˈ justo antes de la vocal tónica.
 */
object Fonemas {

    // ------------------------------------------------------------------ Piper: de fonemas a ids

    /** BOS, luego cada fonema seguido de PAD, y EOS (como Piper). Los fonemas que el modelo no conoce se saltan. */
    fun ids(fonemas: String, mapa: Map<String, IntArray>): LongArray {
        val out = ArrayList<Long>()
        fun poner(k: String) { mapa[k]?.forEach { out.add(it.toLong()) } }
        poner("^")
        for (ch in fonemas) {
            val ids = mapa[ch.toString()] ?: continue
            ids.forEach { out.add(it.toLong()) }
            poner("_")
        }
        poner("\$")
        return out.toLongArray()
    }

    // ------------------------------------------------------------------ números y símbolos a palabras

    private val UNI = arrayOf(
        "cero", "uno", "dos", "tres", "cuatro", "cinco", "seis", "siete", "ocho", "nueve", "diez", "once", "doce",
        "trece", "catorce", "quince", "dieciséis", "diecisiete", "dieciocho", "diecinueve", "veinte", "veintiuno",
        "veintidós", "veintitrés", "veinticuatro", "veinticinco", "veintiséis", "veintisiete", "veintiocho", "veintinueve"
    )
    private val DEC = arrayOf("", "", "", "treinta", "cuarenta", "cincuenta", "sesenta", "setenta", "ochenta", "noventa")
    private val CEN = arrayOf(
        "", "ciento", "doscientos", "trescientos", "cuatrocientos", "quinientos", "seiscientos", "setecientos",
        "ochocientos", "novecientos"
    )

    private fun menorMil(n: Int): String {
        if (n == 100) return "cien"
        val p = ArrayList<String>()
        val c = n / 100
        val r = n % 100
        if (c > 0) p.add(CEN[c])
        if (r > 0) {
            if (r < 30) p.add(UNI[r])
            else {
                val d = r / 10
                val u = r % 10
                p.add(if (u > 0) DEC[d] + " y " + UNI[u] else DEC[d])
            }
        }
        return p.joinToString(" ")
    }

    private fun apocopar(s: String): String =
        if (s.endsWith("veintiuno")) s.dropLast(9) + "veintiún" else if (s.endsWith("uno")) s.dropLast(3) + "un" else s

    fun numeroAPalabras(n: Long): String {
        if (n == 0L) return "cero"
        if (n < 1000L) return menorMil(n.toInt())
        if (n < 1000000L) {
            val miles = (n / 1000).toInt()
            val r = (n % 1000).toInt()
            val m = if (miles == 1) "mil" else apocopar(menorMil(miles)) + " mil"
            return if (r > 0) m + " " + menorMil(r) else m
        }
        val mill = n / 1000000L
        val r = n % 1000000L
        val m = if (mill == 1L) "un millón" else apocopar(numeroAPalabras(mill)) + " millones"
        return if (r > 0) m + " " + numeroAPalabras(r) else m
    }

    private val RE_NUM = Regex("\\d{1,3}(?:\\.\\d{3})+(?:,\\d+)?|\\d+(?:[.,]\\d+)?")

    private fun digitos(s: String): String = s.map { UNI[it - '0'] }.joinToString(" ")

    /** Cifras y símbolos sueltos a palabras, para que se puedan leer. */
    fun expandir(texto: String): String {
        var t = RE_NUM.replace(texto) { m ->
            var s = m.value
            val miles = Regex("^\\d{1,3}(\\.\\d{3})+").find(s)
            var entera: String
            var dec = ""
            if (miles != null) {
                entera = miles.value.replace(".", "")
                val resto = s.substring(miles.value.length)
                if (resto.startsWith(",")) dec = resto.substring(1)
            } else {
                val i = s.indexOfFirst { it == ',' || it == '.' }
                if (i >= 0) { entera = s.substring(0, i); dec = s.substring(i + 1) } else entera = s
            }
            val pal = if (entera.length > 12) digitos(entera) else numeroAPalabras(entera.toLong())
            " " + pal + (if (dec.isNotEmpty()) " coma " + digitos(dec) else "") + " "
        }
        t = t.replace("%", " por ciento ").replace("€", " euros ").replace("$", " dólares ")
            .replace("&", " y ").replace("@", " arroba ").replace("+", " más ").replace("=", " igual a ")
        return t
    }

    // ------------------------------------------------------------------ palabra a fonemas

    private val FUNCION = setOf(
        "el", "la", "los", "las", "un", "de", "del", "en", "y", "a", "o", "u", "e", "con", "por", "que", "se", "lo", "le",
        "les", "me", "te", "mi", "tu", "su", "al", "sin", "ni", "si", "mis", "tus", "sus", "nos", "os"
    )
    private val SONORAS = setOf("b", "d", "g", "l", "m", "n", "ñ", "ll", "rr", "r", "y")

    private class It(val v: Boolean, val g: String, val ph: String, val acento: Boolean = false, val debil: Boolean = false)

    private fun esE_I(c: Char): Boolean = c == 'e' || c == 'i' || c == 'é' || c == 'í'

    private fun items(w: String): ArrayList<It> {
        val out = ArrayList<It>()
        var i = 0
        val n = w.length
        while (i < n) {
            val c = w[i]
            val sig = if (i + 1 < n) w[i + 1] else '\u0000'
            val sig2 = if (i + 2 < n) w[i + 2] else '\u0000'
            when (c) {
                'a', 'e', 'o' -> { out.add(It(true, c.toString(), c.toString())); i++ }
                'á' -> { out.add(It(true, "a", "a", acento = true)); i++ }
                'é' -> { out.add(It(true, "e", "e", acento = true)); i++ }
                'ó' -> { out.add(It(true, "o", "o", acento = true)); i++ }
                'i' -> { out.add(It(true, "i", "i", debil = true)); i++ }
                'u', 'ü' -> { out.add(It(true, "u", "u", debil = true)); i++ }
                'í' -> { out.add(It(true, "i", "i", acento = true)); i++ }
                'ú' -> { out.add(It(true, "u", "u", acento = true)); i++ }
                'y' -> {
                    if (i == n - 1) {
                        if (out.isNotEmpty() && out.last().v) out.add(It(false, "y", "j"))
                        else out.add(It(true, "i", "i"))
                    } else out.add(It(false, "y", "ʝ"))
                    i++
                }
                'h' -> i++
                'c' -> {
                    if (sig == 'h') { out.add(It(false, "ch", "tʃ")); i += 2 }
                    else { out.add(It(false, "c", if (esE_I(sig)) "θ" else "k")); i++ }
                }
                'l' -> {
                    if (sig == 'l') { out.add(It(false, "ll", "ʝ")); i += 2 } else { out.add(It(false, "l", "l")); i++ }
                }
                'r' -> {
                    if (sig == 'r') { out.add(It(false, "rr", "r")); i += 2 }
                    else {
                        val prev = if (i > 0) w[i - 1] else '\u0000'
                        out.add(It(false, "r", if (i == 0 || prev == 'n' || prev == 'l' || prev == 's') "r" else "ɾ")); i++
                    }
                }
                'q' -> {
                    if (sig == 'u') { out.add(It(false, "qu", "k")); i += 2 } else { out.add(It(false, "q", "k")); i++ }
                }
                'g' -> {
                    if (sig == 'u' && esE_I(sig2)) { out.add(It(false, "g", "ɡ")); i += 2 }
                    else if (esE_I(sig)) { out.add(It(false, "j", "x")); i++ }
                    else { out.add(It(false, "g", "ɡ")); i++ }
                }
                'j' -> { out.add(It(false, "j", "x")); i++ }
                'b', 'v' -> { out.add(It(false, "b", "b")); i++ }
                'd' -> { out.add(It(false, "d", "d")); i++ }
                'f' -> { out.add(It(false, "f", "f")); i++ }
                'k' -> { out.add(It(false, "k", "k")); i++ }
                'm' -> { out.add(It(false, "m", "m")); i++ }
                'n' -> { out.add(It(false, "n", "n")); i++ }
                'ñ' -> { out.add(It(false, "ñ", "ɲ")); i++ }
                'p' -> { out.add(It(false, "p", "p")); i++ }
                's' -> { out.add(It(false, "s", "s")); i++ }
                't' -> { out.add(It(false, "t", "t")); i++ }
                'w' -> { out.add(It(false, "w", "w")); i++ }
                'x' -> { out.add(It(false, "x", if (i == 0) "s" else "ks")); i++ }
                'z', 'ç' -> { out.add(It(false, "z", "θ")); i++ }
                else -> i++
            }
        }
        return out
    }

    private fun esNasal(c: Char?): Boolean = c == 'm' || c == 'n' || c == 'ŋ' || c == 'ɲ'

    /** [antes] = último fonema de la palabra anterior (null al empezar frase o tras puntuación). */
    fun palabra(w: String, antes: Char?): String {
        val it = items(w)
        if (it.isEmpty()) return ""
        // núcleos silábicos: vocal fuerte (a, e, o, í, ú) o, si solo hay débiles, la última de ellas
        val nuc = ArrayList<Int>()
        var enGrupo = false
        for (idx in it.indices) {
            val x = it[idx]
            if (!x.v) { enGrupo = false; continue }
            if (!enGrupo) { nuc.add(idx); enGrupo = true; continue }
            val prev = it[idx - 1]
            val hiato = !prev.debil && !x.debil
            if (hiato) nuc.add(idx)
            else if (!x.debil || (prev.debil && x.debil)) nuc[nuc.size - 1] = idx
        }
        val estres: Int = run {
            val marcado = nuc.firstOrNull { it2 -> it[it2].acento }
            if (marcado != null) marcado
            else if (nuc.isEmpty()) -1
            else if (nuc.size == 1) { if (w in FUNCION) -1 else nuc[0] }
            else {
                val ult = it.last()
                if (ult.v || ult.g == "n" || ult.g == "s") nuc[nuc.size - 2] else nuc.last()
            }
        }
        val sb = StringBuilder()
        var prevSon: Char? = antes
        for (idx in it.indices) {
            val x = it[idx]
            val sig: It? = if (idx + 1 < it.size) it[idx + 1] else null
            val ph: String
            if (x.v) {
                ph = if (idx in nuc) x.g else if (x.g == "i") "j" else "w"
                if (idx == estres) sb.append('ˈ')
            } else {
                ph = when (x.g) {
                    "b" -> if (prevSon == null || esNasal(prevSon)) "b" else "β"
                    "d" -> if (prevSon == null || esNasal(prevSon) || prevSon == 'l') "d" else "ð"
                    "g" -> if (prevSon == null || esNasal(prevSon)) "ɡ" else "ɣ"
                    "s" -> if (sig != null && !sig.v && sig.g in SONORAS) "z" else "s"
                    "n" -> if (sig != null && !sig.v && (sig.g == "b" || sig.g == "p")) "m"
                    else if (sig != null && !sig.v && (sig.ph == "k" || sig.ph == "x" || sig.ph == "ɡ")) "ŋ" else "n"
                    else -> x.ph
                }
            }
            sb.append(ph)
            prevSon = ph.last()
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------ texto completo

    private fun letra(c: Char): Char? {
        if ((c in 'a'..'z') || c == 'á' || c == 'é' || c == 'í' || c == 'ó' || c == 'ú' || c == 'ü' || c == 'ñ' || c == 'ç') return c
        val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).filter { it in 'a'..'z' }
        return if (base.length == 1) base[0] else null
    }

    private fun signo(c: Char): Char? = when (c) {
        ',', ';', ':', '.', '?', '!' -> c
        '…' -> '.'
        '—', '–', '(', ')', '«', '»' -> ','
        else -> null
    }

    fun fonemizar(texto: String): String {
        val t = expandir(Normalizer.normalize(texto, Normalizer.Form.NFC)).lowercase(Locale.ROOT)
        val out = StringBuilder()
        val pal = StringBuilder()
        var antes: Char? = null
        var hayPalabra = false
        var ultimoSigno = false

        fun cerrar() {
            if (pal.isEmpty()) return
            val f = palabra(pal.toString(), antes)
            pal.setLength(0)
            if (f.isEmpty()) return
            if (out.isNotEmpty() && !ultimoSigno) out.append(' ') else if (out.isNotEmpty()) out.append(' ')
            out.append(f)
            antes = f.last()
            hayPalabra = true
            ultimoSigno = false
        }

        for (c in t) {
            val l = letra(c)
            if (l != null) { pal.append(l); continue }
            cerrar()
            val s = signo(c)
            if (s != null && hayPalabra && !ultimoSigno) {
                out.append(s)
                antes = null
                ultimoSigno = true
            }
        }
        cerrar()
        return out.toString()
    }
}
