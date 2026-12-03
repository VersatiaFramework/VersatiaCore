package dev.versatia.config

import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.file.YamlConfiguration

/**
 * The required `@Value` keys a server's copy of a file lacks and the copy in the plugin JAR has, as lines to append to
 * the server's copy at the plugin's start, so that a new version of the plugin brings its new settings to an existing
 * file. Each key comes with the comments it is shipped with, inside a section too, and its path is written as one
 * dotted key, so that a section the file has already is extended rather than opened twice: Bukkit reads a dotted key
 * as a path. The values the server's copy has are never touched.
 */
internal object ConfigAdditions {
    /** The keys of [keys] that [server] lacks and [shipped] has, with the text adding them under a comment naming [plugin]; null for none. */
    fun of(server: ConfigurationSection, shipped: ConfigurationSection, keys: Collection<String>, plugin: String): ConfigAddition? {
        val missing = keys.distinct().filter { !server.contains(it) && shipped.contains(it) }
        if (missing.isEmpty()) return null
        val added = YamlConfiguration().apply { options().pathSeparator(LITERAL) }
        for (key in missing) copy(shipped, key, added, key)
        return ConfigAddition(missing, "# Added by $plugin: settings of its new version\n${added.saveToString()}")
    }

    /** Copies the value at [path] of [shipped], with its comments and those of what it holds, to [key] of [target]. */
    private fun copy(shipped: ConfigurationSection, path: String, target: ConfigurationSection, key: String) {
        val value = shipped.get(path)
        if (value is ConfigurationSection) {
            val section = target.createSection(key)
            for (child in value.getKeys(false)) copy(shipped, "$path.$child", section, child)
        } else {
            target.set(key, value)
        }
        target.setComments(key, shipped.getComments(path))
        target.setInlineComments(key, shipped.getInlineComments(path))
    }

    /** A path separator no key holds, so that a dotted path is written as one key. */
    private const val LITERAL = '\u0001'
}

/** What [ConfigAdditions] adds to a file: [keys], and the [text] to append. */
internal class ConfigAddition(val keys: List<String>, val text: String)
