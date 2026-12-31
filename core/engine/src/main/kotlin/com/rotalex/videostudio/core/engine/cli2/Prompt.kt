package com.rotalex.videostudio.core.engine.cli2

/**
 * Interactive prompt state machines. Pure models: key events in, state and
 * rendered lines out. The terminal adapter (Mordant/Kotter/JLine) only
 * feeds keys and paints lines, which keeps every prompt unit-testable and
 * lets `--no-input` fail fast instead of hanging a CI job.
 */
enum class Key {
    ENTER,
    ESCAPE,
    BACKSPACE,
    DELETE,
    TAB,
    SHIFT_TAB,
    UP,
    DOWN,
    LEFT,
    RIGHT,
    HOME,
    END,
    PAGE_UP,
    PAGE_DOWN,
    CTRL_C,
    CTRL_D,
    CTRL_A,
    CTRL_E,
    CTRL_U,
    CTRL_K,
    CTRL_W,
    SPACE,
}

sealed class KeyEvent {
    data class CharKey(
        val char: Char,
    ) : KeyEvent()

    data class Special(
        val key: Key,
    ) : KeyEvent()

    /** Raw escape sequence the adapter could not classify. */
    data class Raw(
        val sequence: String,
    ) : KeyEvent()

    companion object {
        /** Decode one input chunk (as read from a raw terminal) into events. */
        fun decode(input: String): List<KeyEvent> {
            val out = mutableListOf<KeyEvent>()
            var i = 0
            while (i < input.length) {
                val c = input[i]
                when {
                    c == '\u001B' -> {
                        val rest = input.substring(i)
                        val (event, len) =
                            when {
                                rest.startsWith("\u001B[A") -> Special(Key.UP) to 3
                                rest.startsWith("\u001B[B") -> Special(Key.DOWN) to 3
                                rest.startsWith("\u001B[C") -> Special(Key.RIGHT) to 3
                                rest.startsWith("\u001B[D") -> Special(Key.LEFT) to 3
                                rest.startsWith("\u001B[H") -> Special(Key.HOME) to 3
                                rest.startsWith("\u001B[F") -> Special(Key.END) to 3
                                rest.startsWith("\u001B[5~") -> Special(Key.PAGE_UP) to 4
                                rest.startsWith("\u001B[6~") -> Special(Key.PAGE_DOWN) to 4
                                rest.startsWith("\u001B[3~") -> Special(Key.DELETE) to 4
                                rest.startsWith("\u001B[Z") -> Special(Key.SHIFT_TAB) to 3
                                rest.length == 1 -> Special(Key.ESCAPE) to 1
                                else -> Raw(rest.take(3)) to minOf(3, rest.length)
                            }
                        out.add(event)
                        i += len
                    }
                    c == '\r' || c == '\n' -> {
                        out.add(Special(Key.ENTER))
                        i++
                    }
                    c == '\t' -> {
                        out.add(Special(Key.TAB))
                        i++
                    }
                    c == '\u007F' || c == '\b' -> {
                        out.add(Special(Key.BACKSPACE))
                        i++
                    }
                    c == '\u0003' -> {
                        out.add(Special(Key.CTRL_C))
                        i++
                    }
                    c == '\u0004' -> {
                        out.add(Special(Key.CTRL_D))
                        i++
                    }
                    c == '\u0001' -> {
                        out.add(Special(Key.CTRL_A))
                        i++
                    }
                    c == '\u0005' -> {
                        out.add(Special(Key.CTRL_E))
                        i++
                    }
                    c == '\u0015' -> {
                        out.add(Special(Key.CTRL_U))
                        i++
                    }
                    c == '\u000B' -> {
                        out.add(Special(Key.CTRL_K))
                        i++
                    }
                    c == '\u0017' -> {
                        out.add(Special(Key.CTRL_W))
                        i++
                    }
                    c == ' ' -> {
                        out.add(Special(Key.SPACE))
                        i++
                    }
                    c.code >= 0x20 -> {
                        out.add(CharKey(c))
                        i++
                    }
                    else -> i++
                }
            }
            return out
        }
    }
}

enum class PromptStatus { EDITING, DONE, CANCELLED }

/** Single-line text editor shared by text/password/search prompts. */
class LineEditor(
    initial: String = "",
) {
    var text: String = initial
        private set
    var cursor: Int = initial.length
        private set

    fun handle(event: KeyEvent): Boolean { // true when consumed
        when (event) {
            is KeyEvent.CharKey -> {
                text = text.substring(0, cursor) + event.char + text.substring(cursor)
                cursor++
            }
            is KeyEvent.Special ->
                when (event.key) {
                    Key.BACKSPACE ->
                        if (cursor > 0) {
                            text = text.removeRange(cursor - 1, cursor)
                            cursor--
                        }
                    Key.DELETE ->
                        if (cursor < text.length) {
                            text = text.removeRange(cursor, cursor + 1)
                        }
                    Key.LEFT -> if (cursor > 0) cursor--
                    Key.RIGHT -> if (cursor < text.length) cursor++
                    Key.HOME, Key.CTRL_A -> cursor = 0
                    Key.END, Key.CTRL_E -> cursor = text.length
                    Key.CTRL_U -> {
                        text = text.substring(cursor)
                        cursor = 0
                    }
                    Key.CTRL_K -> text = text.substring(0, cursor)
                    Key.CTRL_W -> {
                        var end = cursor
                        while (end > 0 && text[end - 1] == ' ') end--
                        while (end > 0 && text[end - 1] != ' ') end--
                        text = text.removeRange(end, cursor)
                        cursor = end
                    }
                    Key.SPACE -> {
                        text = text.substring(0, cursor) + ' ' + text.substring(cursor)
                        cursor++
                    }
                    else -> return false
                }
            is KeyEvent.Raw -> return false
        }
        return true
    }

    fun set(value: String) {
        text = value
        cursor = value.length
    }

    fun clear() = set("")
}

class ConfirmPrompt(
    val question: String,
    val default: Boolean = false,
) {
    var status: PromptStatus = PromptStatus.EDITING
        private set
    var answer: Boolean? = null
        private set

    fun handle(event: KeyEvent) {
        if (status != PromptStatus.EDITING) return
        when (event) {
            is KeyEvent.CharKey ->
                when (event.char.lowercaseChar()) {
                    'y' -> finish(true)
                    'n' -> finish(false)
                    else -> {}
                }
            is KeyEvent.Special ->
                when (event.key) {
                    Key.ENTER -> finish(default)
                    Key.ESCAPE, Key.CTRL_C -> status = PromptStatus.CANCELLED
                    else -> {}
                }
            is KeyEvent.Raw -> {}
        }
    }

    private fun finish(value: Boolean) {
        answer = value
        status = PromptStatus.DONE
    }

    fun render(): String {
        val hint = if (default) "[Y/n]" else "[y/N]"
        return when (status) {
            PromptStatus.EDITING -> "? $question $hint "
            PromptStatus.DONE -> "? $question ${if (answer == true) "yes" else "no"}"
            PromptStatus.CANCELLED -> "? $question (cancelled)"
        }
    }
}

class TextPrompt(
    val label: String,
    val default: String = "",
    val validator: (String) -> String? = { null },
    val completions: List<String> = emptyList(),
    val password: Boolean = false,
) {
    val editor = LineEditor(default)
    var status: PromptStatus = PromptStatus.EDITING
        private set
    var error: String? = null
        private set
    val value: String get() = editor.text.ifBlank { default }

    fun handle(event: KeyEvent) {
        if (status != PromptStatus.EDITING) return
        when {
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                val problem = validator(value)
                if (problem != null) {
                    error = problem
                } else {
                    error = null
                    status = PromptStatus.DONE
                }
            }
            event is KeyEvent.Special &&
                (event.key == Key.ESCAPE || event.key == Key.CTRL_C) ->
                status = PromptStatus.CANCELLED
            event is KeyEvent.Special && event.key == Key.TAB -> complete()
            else -> {
                editor.handle(event)
                error = null
            }
        }
    }

    /** Tab completes to the longest common prefix of matching candidates. */
    fun complete(): List<String> {
        val prefix = editor.text
        val matches = completions.filter { it.startsWith(prefix) }
        if (matches.isEmpty()) return emptyList()
        if (matches.size == 1) {
            editor.set(matches[0])
            return matches
        }
        var common = matches[0]
        for (m in matches.drop(1)) {
            var i = 0
            while (i < minOf(common.length, m.length) && common[i] == m[i]) i++
            common = common.substring(0, i)
        }
        if (common.length > prefix.length) editor.set(common)
        return matches
    }

    fun render(): List<String> {
        val shown = if (password) "•".repeat(editor.text.length) else editor.text
        val defaultHint =
            if (default.isNotEmpty() && editor.text.isEmpty()) {
                " ($default)"
            } else {
                ""
            }
        val lines = mutableListOf("? $label$defaultHint: $shown")
        error?.let { lines.add("  ! $it") }
        return lines
    }
}

data class SelectItem(
    val value: String,
    val label: String,
    val hint: String = "",
    val disabled: Boolean = false,
)

class SelectPrompt(
    val label: String,
    val items: List<SelectItem>,
    val pageSize: Int = 8,
    val filterable: Boolean = true,
) {
    var status: PromptStatus = PromptStatus.EDITING
        private set
    var index: Int = items.indexOfFirst { !it.disabled }.coerceAtLeast(0)
        private set
    val filter = LineEditor()
    val visible: List<SelectItem>
        get() =
            if (filter.text.isEmpty()) {
                items
            } else {
                items.filter {
                    TextUtil.fuzzyScore(filter.text, it.label) != null ||
                        it.label.contains(filter.text, true)
                }
            }
    val selected: SelectItem? get() = visible.getOrNull(index)

    fun handle(event: KeyEvent) {
        if (status != PromptStatus.EDITING) return
        when (event) {
            is KeyEvent.Special ->
                when (event.key) {
                    Key.UP -> move(-1)
                    Key.DOWN -> move(1)
                    Key.PAGE_UP -> move(-pageSize)
                    Key.PAGE_DOWN -> move(pageSize)
                    Key.HOME -> index = 0
                    Key.END -> index = (visible.size - 1).coerceAtLeast(0)
                    Key.ENTER ->
                        if (selected != null && !selected!!.disabled) {
                            status = PromptStatus.DONE
                        }
                    Key.ESCAPE, Key.CTRL_C -> status = PromptStatus.CANCELLED
                    else -> if (filterable && filter.handle(event)) index = 0
                }
            is KeyEvent.CharKey ->
                when (event.char) {
                    'j' ->
                        if (!filterable) {
                            move(1)
                        } else {
                            filter.handle(event)
                            index = 0
                        }
                    'k' ->
                        if (!filterable) {
                            move(-1)
                        } else {
                            filter.handle(event)
                            index = 0
                        }
                    'q' ->
                        if (!filterable) {
                            status = PromptStatus.CANCELLED
                        } else {
                            filter.handle(event)
                            index = 0
                        }
                    else ->
                        if (filterable) {
                            filter.handle(event)
                            index = 0
                        }
                }
            is KeyEvent.Raw -> {}
        }
    }

    private fun move(delta: Int) {
        if (visible.isEmpty()) return
        var next = index
        var steps = kotlin.math.abs(delta)
        val dir = if (delta > 0) 1 else -1
        while (steps > 0) {
            next = ((next + dir) % visible.size + visible.size) % visible.size
            if (!visible[next].disabled) {
                steps--
            } else if (visible.all { it.disabled }) {
                return
            }
        }
        index = next
    }

    fun render(): List<String> {
        val lines =
            mutableListOf(
                "? $label" +
                    if (filterable && filter.text.isNotEmpty()) " /${filter.text}" else "",
            )
        if (visible.isEmpty()) {
            lines.add("  (no matches)")
            return lines
        }
        val start = (index / pageSize) * pageSize
        val page = visible.drop(start).take(pageSize)
        page.forEachIndexed { offset, item ->
            val absolute = start + offset
            val marker = if (absolute == index) "❯" else " "
            val hint = if (item.hint.isNotEmpty()) "  ${item.hint}" else ""
            val disabled = if (item.disabled) " (disabled)" else ""
            lines.add("$marker ${item.label}$hint$disabled")
        }
        if (visible.size > pageSize) {
            lines.add("  ${index + 1}/${visible.size}")
        }
        return lines
    }
}

class MultiSelectPrompt(
    val label: String,
    val items: List<SelectItem>,
    initiallyChecked: Set<String> = emptySet(),
    val minChecked: Int = 0,
    val maxChecked: Int = Int.MAX_VALUE,
    val pageSize: Int = 8,
) {
    var status: PromptStatus = PromptStatus.EDITING
        private set
    var index: Int = 0
        private set
    val checked: MutableSet<String> = initiallyChecked.toMutableSet()
    var error: String? = null
        private set

    fun handle(event: KeyEvent) {
        if (status != PromptStatus.EDITING) return
        when (event) {
            is KeyEvent.Special ->
                when (event.key) {
                    Key.UP ->
                        if (items.isNotEmpty()) {
                            index = (index - 1 + items.size) % items.size
                        }
                    Key.DOWN ->
                        if (items.isNotEmpty()) {
                            index = (index + 1) % items.size
                        }
                    Key.SPACE -> toggle()
                    Key.ENTER ->
                        when {
                            checked.size < minChecked ->
                                error = "select at least $minChecked"
                            checked.size > maxChecked ->
                                error = "select at most $maxChecked"
                            else -> {
                                error = null
                                status = PromptStatus.DONE
                            }
                        }
                    Key.ESCAPE, Key.CTRL_C -> status = PromptStatus.CANCELLED
                    else -> {}
                }
            is KeyEvent.CharKey ->
                when (event.char) {
                    'j' -> handle(KeyEvent.Special(Key.DOWN))
                    'k' -> handle(KeyEvent.Special(Key.UP))
                    'a' -> { // toggle all
                        if (checked.size == items.count { !it.disabled }) {
                            checked.clear()
                        } else {
                            items.filter { !it.disabled }.forEach { checked.add(it.value) }
                        }
                    }
                    else -> {}
                }
            is KeyEvent.Raw -> {}
        }
    }

    private fun toggle() {
        val item = items.getOrNull(index) ?: return
        if (item.disabled) return
        if (!checked.remove(item.value)) {
            if (checked.size >= maxChecked) {
                error = "select at most $maxChecked"
                return
            }
            checked.add(item.value)
        }
        error = null
    }

    fun render(): List<String> {
        val lines = mutableListOf("? $label (space toggles, enter confirms)")
        val start = (index / pageSize) * pageSize
        items.drop(start).take(pageSize).forEachIndexed { offset, item ->
            val absolute = start + offset
            val marker = if (absolute == index) "❯" else " "
            val box = if (item.value in checked) "[x]" else "[ ]"
            lines.add("$marker $box ${item.label}")
        }
        error?.let { lines.add("  ! $it") }
        return lines
    }
}

/** Number prompt with range/step; arrows adjust, typing replaces. */
class NumberPrompt(
    val label: String,
    initial: Double,
    val min: Double = Double.NEGATIVE_INFINITY,
    val max: Double = Double.POSITIVE_INFINITY,
    val step: Double = 1.0,
    val integer: Boolean = true,
) {
    val editor = LineEditor(format(initial))
    var status: PromptStatus = PromptStatus.EDITING
        private set
    var error: String? = null
        private set
    val value: Double? get() = editor.text.toDoubleOrNull()

    private fun format(v: Double): String = if (integer) v.toLong().toString() else v.toString()

    fun handle(event: KeyEvent) {
        if (status != PromptStatus.EDITING) return
        when {
            event is KeyEvent.Special && event.key == Key.ENTER -> {
                val v = value
                error =
                    when {
                        v == null -> "not a number"
                        v < min -> "must be >= ${format(min)}"
                        v > max -> "must be <= ${format(max)}"
                        else -> null
                    }
                if (error == null) status = PromptStatus.DONE
            }
            event is KeyEvent.Special && event.key == Key.UP ->
                value?.let { editor.set(format(minOf(max, it + step))) }
            event is KeyEvent.Special && event.key == Key.DOWN ->
                value?.let { editor.set(format(maxOf(min, it - step))) }
            event is KeyEvent.Special &&
                (event.key == Key.ESCAPE || event.key == Key.CTRL_C) ->
                status = PromptStatus.CANCELLED
            event is KeyEvent.CharKey &&
                (event.char.isDigit() || event.char in ".-") -> editor.handle(event)
            else -> editor.handle(event)
        }
    }

    fun render(): List<String> {
        val lines = mutableListOf("? $label: ${editor.text}")
        error?.let { lines.add("  ! $it") }
        return lines
    }
}
