package com.cont.ocr

/** Tìm & kiểm tra số container theo ISO 6346 (4 chữ + 6 số serial + 1 số kiểm tra). */
object ContainerParser {

    data class Hit(val code: String, val checkOk: Boolean)

    // Giá trị chữ cái ISO 6346: A=10, B=12 ... (bỏ qua bội số của 11)
    private val letterValue: Map<Char, Int> = buildMap {
        var v = 10
        for (c in 'A'..'Z') {
            if (v % 11 == 0) v++
            put(c, v)
            v++
        }
    }

    fun checkDigit(first10: String): Int {
        var sum = 0
        for (i in 0 until 10) {
            val c = first10[i]
            val v = if (c.isDigit()) c - '0' else letterValue[c] ?: return -1
            sum += v shl i // v * 2^i
        }
        return (sum % 11) % 10
    }

    // Nhầm lẫn OCR thường gặp
    private val toDigit = mapOf('O' to '0', 'Q' to '0', 'D' to '0', 'I' to '1', 'L' to '1',
        'Z' to '2', 'S' to '5', 'G' to '6', 'B' to '8')
    private val toLetter = mapOf('0' to 'O', '1' to 'I', '2' to 'Z', '5' to 'S', '6' to 'G', '8' to 'B')

    private fun fix(window: String): String? {
        val sb = StringBuilder()
        for ((i, ch) in window.withIndex()) {
            if (i < 4) {
                val c = if (ch.isLetter()) ch else toLetter[ch] ?: return null
                sb.append(c)
            } else {
                val c = if (ch.isDigit()) ch else toDigit[ch] ?: return null
                sb.append(c)
            }
        }
        return sb.toString()
    }

    /** Quét mọi cửa sổ 11 ký tự trong chuỗi đã chuẩn hóa. */
    fun find(raw: String): List<Hit> {
        val s = raw.uppercase().filter { it.isLetterOrDigit() }
        val out = LinkedHashMap<String, Hit>()
        for (i in 0..(s.length - 11)) {
            val c = fix(s.substring(i, i + 11)) ?: continue
            if (c[3] !in "UJZ") continue // ký tự thứ 4: U (thường), J, Z
            val ok = checkDigit(c.substring(0, 10)) == (c[10] - '0')
            val prev = out[c]
            if (prev == null || (ok && !prev.checkOk)) out[c] = Hit(c, ok)
        }
        // Ưu tiên mã có check digit đúng
        return out.values.sortedByDescending { it.checkOk }
    }

    fun pretty(code: String) = "${code.substring(0, 4)} ${code.substring(4, 10)} ${code[10]}"
}
