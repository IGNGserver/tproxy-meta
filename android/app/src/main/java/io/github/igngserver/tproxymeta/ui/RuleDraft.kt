package io.github.igngserver.tproxymeta.ui

import io.github.igngserver.tproxymeta.core.ConfigCompiler

data class RuleOrder(val rows: List<RuleRow>, val protectedCount: Int)

data class RuleDraft(
    val profileId: String,
    val document: RuleDocument,
    val rows: List<RuleRow> = document.original,
    val previous: List<RuleRow>? = null,
    private val nextId: Int = -1,
    // If ctl committed the file but reload failed, never append the changes a second time.
    val committed: String? = null
) {
    val dirty get() = rows != document.original || committed != null

    fun replace(newRows: List<RuleRow>): RuleDraft =
        if (newRows == rows) this else copy(rows = newRows, previous = rows)

    fun edit(id: Int?, lines: List<String>, position: Int): RuleDraft {
        require(lines.isNotEmpty())
        var next = nextId
        val changes = lines.mapIndexed { i, raw ->
            RuleRow(if (i == 0 && id != null) id else next--, raw)
        }
        val remaining = rows.filterNot { it.id == id }.toMutableList()
        remaining.addAll(position.coerceIn(0, remaining.size), changes)
        return replace(remaining).copy(nextId = next)
    }

    fun move(ids: Set<Int>, destination: Int): RuleDraft {
        val (moving, rest) = rows.partition { it.id in ids }
        val index = destination.coerceIn(0, rest.size)
        return replace(rest.take(index) + moving + rest.drop(index))
    }

    fun undo() = previous?.let { copy(rows = it, previous = null) } ?: this

    fun preview(): List<String> {
        val newIds = rows.mapTo(hashSetOf()) { it.id }
        return buildList {
            document.original.filterNot { it.id in newIds }.forEach { add("删除  #${it.id + 1}  ${it.raw}") }
            rows.forEachIndexed { index, row ->
                val from = document.original.getOrNull(row.id)
                when {
                    from == null -> add("新增  #${index + 1}  ${row.raw}")
                    from.raw != row.raw -> add("修改  #${index + 1}  ${from.raw}\n→ ${row.raw}")
                    row.id != index -> add("顺序  #${row.id + 1} → #${index + 1}  ${row.raw}")
                }
            }
        }
    }

    // Ask the same compiler that generates runtime.yaml. Never send this preview to the daemon.
    fun executionOrder(): RuleOrder {
        val yaml = ConfigCompiler.compileForTproxy(document.render(rows), secret = "")
        val compiled = RuleDocument.parse(yaml).original
        check(compiled.takeLast(rows.size).map { it.raw } == rows.map { it.raw })
        return RuleOrder(compiled, compiled.size - rows.size)
    }

    fun needsWrite(actual: String, output: String): Boolean {
        if (actual == output) return false
        check(actual == (committed ?: document.source)) {
            "配置已被其他操作修改。请复制草稿后重新读取，未覆盖现有配置。"
        }
        return true
    }
}
