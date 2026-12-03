package dev.versatia.messages

import dev.versatia.engine.yaml.TextYaml
import dev.versatia.engine.yaml.appendYaml
import dev.versatia.engine.yaml.doubleQuoted
import dev.versatia.resources.PluginResources
import dev.versatia.util.config.YAML_EXTENSIONS
import java.io.IOException
import org.bukkit.configuration.file.YamlConfiguration
import org.bukkit.plugin.Plugin

/**
 * The messages a plugin ships under `resources/messages/` of its JAR that none of its message files on the server has,
 * appended at the plugin's start to the server's file of the same name, so that a new version of the plugin brings its
 * new messages to existing files: each under its key in dots, in the text it is shipped with, double-quoted, with the
 * comments it is shipped with, under a comment naming the plugin. A message the server has, a key that is a group of
 * its messages or lies inside one of them, and a file the server does not have are never touched.
 */
internal object MessageAdditions {
    /** Completes the message files of [plugin], which hold the keys [present], from its JAR; what it adds is logged. */
    fun complete(plugin: Plugin, present: Set<String>) {
        val source = PluginResources.sourceOf(plugin.javaClass) ?: return
        val known = present.toMutableSet()
        PluginResources.forEach(source, "${MessageLoader.DIRECTORY}/") { relative, content ->
            val name = relative.substringAfterLast('/')
            if (name.startsWith('.') || name.substringAfterLast('.', "").lowercase() !in YAML_EXTENSIONS) return@forEach
            val file = plugin.dataFolder.resolve(relative).takeIf { it.isFile } ?: return@forEach
            val shipped = runCatching { TextYaml.decode(content.readAllBytes(), relative, ::IllegalArgumentException) }.getOrNull() ?: return@forEach
            val addition = of(shipped, relative, known, plugin.name) ?: return@forEach
            val shown = listOfNotNull(plugin.dataFolder.absoluteFile.parentFile?.name, plugin.dataFolder.name, relative).joinToString("/")
            try {
                appendYaml(file, addition.text)
            } catch (e: IOException) {
                plugin.logger.warning("$shown lacks the messages ${addition.keys.joinToString { "\"$it\"" }}, which could not be added to it: ${e.message}")
                return@forEach
            }
            known += addition.keys
            plugin.logger.info("Added the new messages ${addition.keys.joinToString { "\"$it\"" }} to $shown")
        }
    }

    /** The messages of [shipped], the text of the JAR's file [name], that [present] lacks, with the text adding them; null for none. */
    fun of(shipped: String, name: String, present: Set<String>, plugin: String): MessageAddition? {
        val document = runCatching { TextYaml.parse(shipped, name, ::IllegalArgumentException) }.getOrNull() as? Map<*, *> ?: return null
        val groups = present.flatMapTo(HashSet(), ::groupsOf)
        val missing = flatten(document, "").filter { (key, _) -> key !in present && key !in groups && groupsOf(key).none { it in present } }
        if (missing.isEmpty()) return null
        val comments = runCatching { YamlConfiguration().apply { loadFromString(shipped) } }.getOrNull()
        val text = buildString {
            appendLine("# Added by $plugin: messages of its new version")
            // Bukkit reads a comment without the space after its #, and writes it back with one
            for ((key, value) in missing) {
                comments?.getComments(key)?.forEach { appendLine(if (it == null) "" else "# $it".trimEnd()) }
                val inline = comments?.getInlineComments(key).orEmpty().filterNotNull().joinToString("") { " # $it".trimEnd() }
                if (value is List<*>) {
                    appendLine("$key:$inline")
                    value.forEach { appendLine("  - ${doubleQuoted(it.toString())}") }
                } else {
                    appendLine("$key: ${doubleQuoted(value.toString())}$inline")
                }
            }
        }
        return MessageAddition(missing.map { it.first }, text)
    }

    /** Every message of [section], under its key in dots: a text, or a list of lines. */
    private fun flatten(section: Map<*, *>, prefix: String): List<Pair<String, Any>> = section.flatMap { (name, value) ->
        val key = "$prefix$name"
        when (value) {
            is Map<*, *> -> flatten(value, "$key.")
            is String, is List<*> -> listOf(key to value)
            else -> emptyList()
        }
    }

    /** `a.b.c` lies in the groups `a` and `a.b`. */
    private fun groupsOf(key: String) = key.indices.filter { key[it] == '.' }.map { key.substring(0, it) }
}

/** What [MessageAdditions] adds to a file: [keys], and the [text] to append. */
internal class MessageAddition(val keys: List<String>, val text: String)
