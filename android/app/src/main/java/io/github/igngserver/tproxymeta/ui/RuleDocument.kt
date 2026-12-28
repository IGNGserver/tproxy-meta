package io.github.igngserver.tproxymeta.ui

import org.yaml.snakeyaml.DumperOptions
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.nodes.MappingNode
import org.yaml.snakeyaml.nodes.Node
import org.yaml.snakeyaml.nodes.ScalarNode
import org.yaml.snakeyaml.nodes.SequenceNode
import org.yaml.snakeyaml.nodes.Tag
import java.io.StringReader

// IDs refer to the original YAML item, even when two rules have identical text.
data class RuleRow(val id: Int, val raw: String) {
    val fields = RuleFields.parse(raw)
}

private const val UNSUPPORTED = "此 YAML 结构无法无损编辑，请在「代理 → 订阅」中编辑配置原文"

private fun MappingNode.entriesNamed(key: String) =
    value.filter { (it.keyNode as? ScalarNode)?.value == key }

private fun Node?.names() = (this as? SequenceNode)?.value.orEmpty().mapNotNull { item ->
    val pair = (item as? MappingNode)?.entriesNamed("name")?.firstOrNull()
    (pair?.valueNode as? ScalarNode)?.value
}.distinct()

/**
 * Only splice the top-level rules sequence. Dumping a Map would also rewrite credentials,
 * comments, tags and provider options. Reparse the actual splice before handing it to ctl.
 */
class RuleDocument private constructor(
    val source: String,
    val original: List<RuleRow>,
    val groups: List<String>,
    val nodes: List<String>,
    val providers: List<String>,
    private val splice: (List<RuleRow>) -> String
) {
    fun render(rows: List<RuleRow>): String {
        if (rows == original) return source
        val output = splice(rows)
        check(parse(output).original.map { it.raw } == rows.map { it.raw }) { UNSUPPORTED }
        return output
    }

    companion object {
        fun parse(source: String): RuleDocument {
            val yaml = Yaml(LoaderOptions().apply {
                codePointLimit = 32 * 1024 * 1024
                maxAliasesForCollections = 1000
            })
            val root = yaml.compose(StringReader(source)) as? MappingNode ?: error(UNSUPPORTED)
            require(root.tag == Tag.MAP) { UNSUPPORTED }
            val keys = root.entriesNamed("rules")
            require(keys.size <= 1 && root.entriesNamed("<<").isEmpty()) { UNSUPPORTED }
            fun section(key: String) = root.entriesNamed(key).lastOrNull()?.valueNode
            val rules = section("rules")
            require(rules == null || rules is SequenceNode && rules.anchor == null && rules.tag == Tag.SEQ) { UNSUPPORTED }
            val sequence = rules as? SequenceNode
            val items = sequence?.value.orEmpty().map {
                require(it is ScalarNode && it.tag == Tag.STR && it.anchor == null &&
                    it.startMark.line == it.endMark.line) { UNSUPPORTED }
                it
            }
            val original = items.mapIndexed { i, item -> RuleRow(i, item.value) }
            val providers = (section("rule-providers") as? MappingNode)?.value.orEmpty()
                .mapNotNull { (it.keyNode as? ScalarNode)?.value }
            val newline = if ("\r\n" in source) "\r\n" else "\n"
            require('\r' !in source.replace("\r\n", "") && !source.startsWith('\uFEFF')) { UNSUPPORTED }
            val lines = source.split(newline)
            fun quote(raw: String): String {
                require(raw.none { it.isISOControl() || it == '\u2028' || it == '\u2029' }) { "规则中不能包含换行或控制字符" }
                return "'" + raw.replace("'", "''") + "'"
            }
            val splice: (List<RuleRow>) -> String
            if (sequence == null) {
                require(root.flowStyle == DumperOptions.FlowStyle.BLOCK && root.value.isNotEmpty()) { UNSUPPORTED }
                val first = root.value.first().keyNode.startMark
                require(first.column == 0) { UNSUPPORTED }
                splice = { rows ->
                    lines.toMutableList().apply {
                        add(first.line, "rules:" + newline + rows.joinToString(newline) { "  - " + quote(it.raw) })
                    }.joinToString(newline)
                }
            } else if (sequence.flowStyle == DumperOptions.FlowStyle.FLOW) {
                val start = sequence.startMark
                val end = sequence.endMark
                require(start.line == end.line) { UNSUPPORTED }
                val line = lines[start.line]
                val from = line.offsetByCodePoints(0, start.column)
                val until = line.offsetByCodePoints(0, end.column)
                require(line[from] == '[' && line[until - 1] == ']') { UNSUPPORTED }
                val tokens = items.map { item ->
                    require(item.startMark.line == start.line) { UNSUPPORTED }
                    line.substring(line.offsetByCodePoints(0, item.startMark.column),
                        line.offsetByCodePoints(0, item.endMark.column))
                }
                splice = { rows ->
                    val updated = rows.joinToString(", ", "[", "]") { row ->
                        if (original.getOrNull(row.id) == row) tokens[row.id] else quote(row.raw)
                    }
                    lines.toMutableList().apply {
                        this[start.line] = line.replaceRange(from, until, updated)
                    }.joinToString(newline)
                }
            } else {
                require(items.isNotEmpty()) { UNSUPPORTED }
                val first = items.first().startMark.line
                val last = items.last().endMark.line
                val indent = " ".repeat(sequence.startMark.column)
                var previous = first - 1
                val templates = items.map { item ->
                    val index = item.startMark.line
                    val line = lines[index]
                    val from = line.offsetByCodePoints(0, item.startMark.column)
                    val end = line.offsetByCodePoints(0, item.endMark.column)
                    require(index > previous && line.substring(0, from).trimEnd() == "$indent-" &&
                        line.substring(end).trimStart().let { it.isEmpty() || it.startsWith("#") }) { UNSUPPORTED }
                    val comments = lines.subList(previous + 1, index)
                    require(comments.all { it.isBlank() || it.trimStart().startsWith("#") }) { UNSUPPORTED }
                    previous = index
                    Template(comments, line, from, end)
                }
                splice = { rows ->
                    val retained = rows.mapTo(hashSetOf()) { it.id }
                    buildList {
                        addAll(lines.take(first))
                        templates.forEachIndexed { i, template ->
                            if (i !in retained) {
                                addAll(template.before)
                                val comment = template.line.substring(template.end).trimStart()
                                if (comment.isNotEmpty()) add(indent + comment)
                            }
                        }
                        if (rows.isEmpty()) add("  $indent[]")
                        rows.forEach { row ->
                            val template = templates.getOrNull(row.id)
                            if (template == null) add("$indent- " + quote(row.raw))
                            else {
                                addAll(template.before)
                                add(if (original[row.id].raw == row.raw) template.line else
                                    template.line.replaceRange(template.from, template.end, quote(row.raw)))
                            }
                        }
                        addAll(lines.subList(last + 1, lines.size))
                    }.joinToString(newline)
                }
            }
            return RuleDocument(source, original, section("proxy-groups").names(), section("proxies").names(), providers, splice)
        }
    }

    private data class Template(val before: List<String>, val line: String, val from: Int, val end: Int)
}
