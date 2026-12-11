// SPDX-License-Identifier: GPL-3.0-only
package com.newoether.agora.developer

/** Bounded ANSI/VT screen projection. Raw output is retained by the existing job store.
 * No terminal escape can open links, access a clipboard, invoke code or perform I/O.
 * This is a conservative ANSI subset, not an xterm or complete Unicode-width emulator.
 */
internal class ProjectAnsiScreen(rows: Int = 24, columns: Int = 80) {
    internal data class Style(val foreground: Int? = null, val background: Int? = null,
        val bold: Boolean = false, val underline: Boolean = false, val inverse: Boolean = false)
    internal data class Cell(val text: String = " ", val style: Style = Style(), val continuation: Boolean = false)
    internal data class InputModes(val applicationCursor: Boolean = false, val bracketedPaste: Boolean = false) {
        fun arrow(letter: Char): String {
            require(letter in "ABCDHF")
            return "\u001b" + (if (applicationCursor) "O" else "[") + letter
        }
        fun paste(text: String): String = if (bracketedPaste) "\u001b[200~$text\u001b[201~" else text
    }
    internal data class Snapshot(val lines: List<List<Cell>>, val row: Int, val column: Int,
        val cursor: Boolean, val inputModes: InputModes)
    private class Buffer(val rows: Int, val columns: Int) {
        var cells = Array(rows) { Array(columns) { Cell() } }
        var y = 0
        var x = 0
        var savedY = 0
        var savedX = 0
        var savedStyle = Style()
        var top = 0
        var bottom = rows - 1
        var pendingWrap = false
    }
    private var primary = Buffer(rows.coerceIn(2, 500), columns.coerceIn(2, 500))
    private var alternate = Buffer(primary.rows, primary.columns)
    private var useAlternate = false
    private val b get() = if (useAlternate) alternate else primary
    private var style = Style()
    private var showCursor = true
    private var autoWrap = true
    private var origin = false
    private var insert = false
    private var inputModes = InputModes()
    private var g0Graphics = false
    private var g1Graphics = false
    private var useG1 = false
    private var charsetTarget = 0
    private var tabs = BooleanArray(primary.columns) { it > 0 && it % 8 == 0 }
    private var state = 0 // 0=text, 1=ESC, 2=CSI, 3=ignored string, 4=string ESC, 5=ESC intermediate
    private val sequence = StringBuilder()
    private val palette = intArrayOf(0xff171b22.toInt(), 0xffe06c75.toInt(), 0xff98c379.toInt(),
        0xffe5c07b.toInt(), 0xff61afef.toInt(), 0xffc678dd.toInt(), 0xff56b6c2.toInt(), 0xffc7cdd6.toInt(),
        0xff727986.toInt(), 0xffff8692.toInt(), 0xffb7e29b.toInt(), 0xffffda99.toInt(),
        0xff85c4ff.toInt(), 0xffe4a4ff.toInt(), 0xff82e2ed.toInt(), 0xfff0f3f8.toInt())

    private fun blank() = Cell(style = style)
    private fun clearRow() = Array(b.columns) { blank() }
    private fun color(index: Int): Int? {
        if (index !in 0..255) return null
        if (index < 16) return palette[index]
        if (index >= 232) {
            val value = 8 + (index - 232) * 10
            return rgb(value, value, value)
        }
        val cube = index - 16
        fun level(v: Int) = if (v == 0) 0 else 55 + v * 40
        return rgb(level(cube / 36), level(cube / 6 % 6), level(cube % 6))
    }
    private fun rgb(r: Int, g: Int, blue: Int) =
        0xff000000.toInt() or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or blue.coerceIn(0, 255)

    fun resize(rows: Int, columns: Int) {
        val rr = rows.coerceIn(2, 500)
        val cc = columns.coerceIn(2, 500)
        if (rr == b.rows && cc == b.columns) return
        fun resize(old: Buffer): Buffer {
            val new = Buffer(rr, cc)
            val cut = (old.y - rr + 1).coerceAtLeast(0)
            for (y in 0 until minOf(rr, old.rows - cut))
                for (x in 0 until minOf(cc, old.columns)) new.cells[y][x] = old.cells[y + cut][x]
            new.y = (old.y - cut).coerceIn(0, rr - 1)
            new.x = old.x.coerceIn(0, cc - 1)
            new.savedY = (old.savedY - cut).coerceIn(0, rr - 1)
            new.savedX = old.savedX.coerceIn(0, cc - 1)
            new.savedStyle = old.savedStyle
            for (line in new.cells) normalize(line)
            return new
        }
        val previousTabs = tabs
        primary = resize(primary)
        alternate = resize(alternate)
        tabs = BooleanArray(cc) { i -> previousTabs.getOrNull(i) ?: (i > 0 && i % 8 == 0) }
    }

    private fun reset() {
        primary = Buffer(primary.rows, primary.columns)
        alternate = Buffer(primary.rows, primary.columns)
        useAlternate = false
        style = Style()
        showCursor = true
        autoWrap = true
        origin = false
        insert = false
        inputModes = InputModes()
        g0Graphics = false; g1Graphics = false; useG1 = false
        tabs = BooleanArray(primary.columns) { it > 0 && it % 8 == 0 }
        state = 0
        sequence.clear()
    }

    fun snapshot() = Snapshot(b.cells.map { it.toList() }, b.y, b.x, showCursor, inputModes)

    private fun tab(forward: Boolean, count: Int = 1) {
        repeat(count.coerceIn(1, b.columns)) {
            val next = if (forward) (b.x + 1 until b.columns).firstOrNull { tabs[it] }
                else (b.x - 1 downTo 0).firstOrNull { tabs[it] }
            move(b.y, next ?: if (forward) b.columns - 1 else 0)
        }
    }

    private fun graphic(cp: Int): Int {
        if (!(if (useG1) g1Graphics else g0Graphics) || cp !in 0x5f..0x7e) return cp
        // DEC special graphics, including the line-drawing characters used by ncurses.
        return " ◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"[cp - 0x5f].code
    }

    fun feed(text: String) {
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            index += Character.charCount(cp)
            consume(cp)
        }
    }

    private fun consume(cp: Int) {
        if (cp == 0x18 || cp == 0x1a) { state = 0; sequence.clear(); return }
        if (state == 3 || state == 4) {
            if (cp == 0x07 || cp == 0x9c || state == 4 && cp == 0x5c) state = 0
            else state = if (cp == 0x1b) 4 else 3
            return
        }
        if (cp == 0x1b) { state = 1; sequence.clear(); return }
        if (cp == 0x9b) { state = 2; sequence.clear(); return }
        if (cp in setOf(0x90, 0x9d, 0x9e, 0x9f)) { state = 3; return }
        if (cp < 32 || cp in 0x7f..0x9f) {
            when (cp) {
                8 -> move(b.y, b.x - 1)
                9 -> tab(true)
                14 -> useG1 = true
                15 -> useG1 = false
                10, 11, 12, 0x84 -> lineFeed()
                13 -> move(b.y, 0)
                0x85 -> { lineFeed(); move(b.y, 0) }
                0x8d -> reverseIndex()
            }
            return
        }
        when (state) {
            1 -> {
                state = 0
                when (cp.toChar()) {
                    '[' -> { state = 2; sequence.clear() }
                    ']', 'P', '^', '_' -> state = 3
                    '(', ')' -> { charsetTarget = if (cp == 40) 0 else 1; state = 5 }
                    '*', '+', '#', '%' -> { charsetTarget = -1; state = 5 }
                    'H' -> tabs[b.x] = true
                    '7' -> save()
                    '8' -> restore()
                    'D' -> lineFeed()
                    'M' -> reverseIndex()
                    'E' -> { lineFeed(); move(b.y, 0) }
                    'c' -> reset()
                }
            }
            5 -> {
                if (charsetTarget == 0) g0Graphics = cp == '0'.code
                if (charsetTarget == 1) g1Graphics = cp == '0'.code
                state = 0
            }
            2 -> {
                if (cp in 0x40..0x7e) {
                    csi(sequence.toString(), cp.toChar())
                    sequence.clear()
                    state = 0
                } else if (cp in 0x20..0x3f && sequence.length < 128) sequence.append(cp.toChar())
                else { sequence.clear(); state = 0 }
            }
            else -> put(graphic(cp))
        }
    }

    private fun move(row: Int, col: Int) {
        val min = if (origin) b.top else 0
        val max = if (origin) b.bottom else b.rows - 1
        b.y = row.coerceIn(min, max)
        b.x = col.coerceIn(0, b.columns - 1)
        b.pendingWrap = false
    }
    private fun lineFeed() {
        b.pendingWrap = false
        if (b.y == b.bottom) scrollUp(b.top, b.bottom, 1)
        else b.y = minOf(b.y + 1, b.rows - 1)
    }
    private fun reverseIndex() {
        b.pendingWrap = false
        if (b.y == b.top) scrollDown(b.top, b.bottom, 1)
        else b.y = maxOf(0, b.y - 1)
    }
    private fun scrollUp(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (i in top..bottom) b.cells[i] = if (i + n <= bottom) b.cells[i + n] else clearRow()
    }
    private fun scrollDown(top: Int, bottom: Int, count: Int) {
        val n = count.coerceIn(1, bottom - top + 1)
        for (i in bottom downTo top) b.cells[i] = if (i - n >= top) b.cells[i - n] else clearRow()
    }
    private fun save() {
        b.savedX = b.x; b.savedY = b.y; b.savedStyle = style
    }
    private fun restore() {
        style = b.savedStyle; move(b.savedY, b.savedX)
    }
    private fun width(cp: Int): Int {
        val kind = Character.getType(cp)
        if (kind == Character.NON_SPACING_MARK.toInt() || kind == Character.ENCLOSING_MARK.toInt() ||
            kind == Character.COMBINING_SPACING_MARK.toInt() || cp == 0x200d || cp in 0xfe00..0xfe0f) return 0
        return if (cp in 0x1100..0x115f || cp in 0x2e80..0xa4cf || cp in 0xac00..0xd7a3 ||
            cp in 0xf900..0xfaff || cp in 0xfe10..0xfe6f || cp in 0xff01..0xff60 ||
            cp in 0xffe0..0xffe6 || cp in 0x1f300..0x1faff || cp in 0x20000..0x3fffd) 2 else 1
    }
    private fun normalize(line: Array<Cell>) {
        for (x in line.indices) {
            if (line[x].continuation && (x == 0 || line[x - 1].continuation ||
                    width(line[x - 1].text.codePointAt(0)) != 2)) line[x] = blank()
            else if (!line[x].continuation && width(line[x].text.codePointAt(0)) == 2 &&
                (x == line.lastIndex || !line[x + 1].continuation)) line[x] = blank()
        }
    }
    private fun erase(row: Int, start: Int, end: Int) {
        val line = b.cells[row]
        for (x in start.coerceAtLeast(0)..end.coerceAtMost(b.columns - 1)) line[x] = blank()
        normalize(line)
    }
    private fun put(cp: Int) {
        val text = String(Character.toChars(cp))
        val w = width(cp)
        if (w == 0) {
            val line = b.cells[b.y]
            var x = if (b.pendingWrap) b.x else b.x - 1
            if (x >= 0 && line[x].continuation) x--
            if (x >= 0 && line[x].text.length < 32) line[x] = line[x].copy(text = line[x].text + text)
            return
        }
        if (b.pendingWrap && autoWrap || w == 2 && b.x == b.columns - 1 && autoWrap) {
            lineFeed(); b.x = 0
        }
        if (w == 2 && b.x == b.columns - 1) return
        if (insert) insertChars(w)
        val line = b.cells[b.y]
        if (line[b.x].continuation && b.x > 0) line[b.x - 1] = blank()
        if (b.x + w < b.columns && line[b.x + w].continuation) line[b.x + w] = blank()
        line[b.x] = Cell(text, style)
        if (w == 2) line[b.x + 1] = Cell(style = style, continuation = true)
        val next = b.x + w
        b.pendingWrap = next >= b.columns && autoWrap
        b.x = next.coerceAtMost(b.columns - 1)
    }

    private fun insertChars(count: Int) {
        val n = count.coerceIn(1, b.columns - b.x)
        val line = b.cells[b.y]
        for (x in b.columns - 1 downTo b.x) line[x] = if (x - n >= b.x) line[x - n] else blank()
        normalize(line)
    }
    private fun deleteChars(count: Int) {
        val n = count.coerceIn(1, b.columns - b.x)
        val line = b.cells[b.y]
        for (x in b.x until b.columns) line[x] = if (x + n < b.columns) line[x + n] else blank()
        normalize(line)
    }

    private fun csi(raw: String, command: Char) {
        val privateMode = raw.startsWith('?')
        val body = if (privateMode) raw.drop(1) else raw
        if (body.any { it !in "0123456789;" }) return
        val values = body.split(';').map { it.toIntOrNull()?.coerceIn(0, 100000) ?: 0 }
        fun value(index: Int, default: Int = 1) = values.getOrNull(index)?.takeIf { it != 0 } ?: default
        if (command == 'h' || command == 'l') {
            val enabled = command == 'h'
            for (v in values) if (privateMode) when (v) {
                1 -> inputModes = inputModes.copy(applicationCursor = enabled)
                2004 -> inputModes = inputModes.copy(bracketedPaste = enabled)
                6 -> { origin = enabled; move(if (enabled) b.top else 0, 0) }
                7 -> { autoWrap = enabled; b.pendingWrap = false }
                25 -> showCursor = enabled
                47, 1047, 1049 -> {
                    if (enabled && !useAlternate) {
                        if (v == 1049) save()
                        alternate = Buffer(primary.rows, primary.columns)
                        useAlternate = true
                    } else if (!enabled && useAlternate) {
                        useAlternate = false
                        if (v == 1049) restore()
                    }
                }
            } else if (v == 4) insert = enabled
            return
        }
        if (privateMode) return
        val base = if (origin) b.top else 0
        val n = value(0)
        when (command) {
            'A' -> move(b.y - n, b.x)
            'B', 'e' -> move(b.y + n, b.x)
            'C', 'a' -> move(b.y, b.x + n)
            'D' -> move(b.y, b.x - n)
            'E' -> move(b.y + n, 0)
            'F' -> move(b.y - n, 0)
            'G', '`' -> move(b.y, n - 1)
            'd' -> move(base + n - 1, b.x)
            'H', 'f' -> move(base + n - 1, value(1) - 1)
            'J' -> when (values.first()) {
                0 -> { erase(b.y, b.x, b.columns - 1); for (y in b.y + 1 until b.rows) b.cells[y] = clearRow() }
                1 -> { for (y in 0 until b.y) b.cells[y] = clearRow(); erase(b.y, 0, b.x) }
                2, 3 -> for (y in 0 until b.rows) b.cells[y] = clearRow()
                else -> Unit
            }
            'K' -> when (values.first()) {
                0 -> erase(b.y, b.x, b.columns - 1)
                1 -> erase(b.y, 0, b.x)
                2 -> erase(b.y, 0, b.columns - 1)
                else -> Unit
            }
            '@' -> insertChars(n)
            'P' -> deleteChars(n)
            'X' -> erase(b.y, b.x, b.x + n - 1)
            'L' -> if (b.y in b.top..b.bottom) scrollDown(b.y, b.bottom, n)
            'M' -> if (b.y in b.top..b.bottom) scrollUp(b.y, b.bottom, n)
            'S' -> scrollUp(b.top, b.bottom, n)
            'T' -> scrollDown(b.top, b.bottom, n)
            'r' -> {
                val top = n - 1
                val bottom = value(1, b.rows) - 1
                if (top >= 0 && bottom in top + 1 until b.rows) {
                    b.top = top; b.bottom = bottom; move(if (origin) top else 0, 0)
                }
            }
            'I' -> tab(true, n)
            'Z' -> tab(false, n)
            'g' -> when (values.first()) {
                0 -> tabs[b.x] = false
                3 -> tabs.fill(false)
                else -> Unit
            }
            's' -> save()
            'u' -> restore()
            'm' -> sgr(values)
        }
    }

    private fun sgr(values: List<Int>) {
        var i = 0
        while (i < values.size) {
            val n = values[i++]
            style = when (n) {
                0 -> Style()
                1 -> style.copy(bold = true)
                4 -> style.copy(underline = true)
                7 -> style.copy(inverse = true)
                22 -> style.copy(bold = false)
                24 -> style.copy(underline = false)
                27 -> style.copy(inverse = false)
                in 30..37 -> style.copy(foreground = color(n - 30))
                in 40..47 -> style.copy(background = color(n - 40))
                in 90..97 -> style.copy(foreground = color(n - 90 + 8))
                in 100..107 -> style.copy(background = color(n - 100 + 8))
                39 -> style.copy(foreground = null)
                49 -> style.copy(background = null)
                38, 48 -> {
                    val mode = values.getOrNull(i++)
                    val next = when {
                        mode == 5 && i < values.size -> color(values[i++])
                        mode == 2 && i + 2 < values.size -> rgb(values[i++], values[i++], values[i++])
                        else -> null
                    }
                    if (next != null) {
                        if (n == 38) style.copy(foreground = next) else style.copy(background = next)
                    } else style
                }
                else -> style
            }
        }
    }
}
