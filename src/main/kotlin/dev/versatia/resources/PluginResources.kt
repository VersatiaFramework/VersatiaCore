package dev.versatia.resources

import dev.versatia.StateKey
import java.io.File
import java.io.InputStream
import java.util.jar.JarFile

/**
 * The files a plugin ships under the `resources` directory of its code source: its JAR on a server, a class directory
 * in tests. They are what [ExtractResources] copies into the data folder and what the files there are completed from.
 */
internal object PluginResources {
    /** Set in a plugin's state once its resources were extracted, so that the files may be completed from them. */
    val EXTRACTED = StateKey<Unit>("extracted-resources")

    /** The JAR or class directory holding [type], null for code without a location. */
    fun sourceOf(type: Class<*>) = type.protectionDomain.codeSource?.location?.let { File(it.toURI()) }

    /**
     * Calls [action] for every file under the resources directory of [source] whose path below it starts with [under],
     * in path order, with that path; false when [source] is neither a JAR nor a directory.
     */
    fun forEach(source: File, under: String = "", action: (String, InputStream) -> Unit): Boolean {
        val prefix = ExtractResources.DIRECTORY + "/"
        when {
            source.isDirectory -> source.resolve(ExtractResources.DIRECTORY).walk().filter { it.isFile }.sortedBy { it.path }
                .map { it to it.relativeTo(source).invariantSeparatorsPath.removePrefix(prefix) }
                .filter { (_, path) -> path.startsWith(under) }
                .forEach { (file, path) -> file.inputStream().use { action(path, it) } }
            source.isFile -> JarFile(source).use { jar ->
                jar.entries().asSequence().filter { !it.isDirectory && it.name.startsWith(prefix + under) }.sortedBy { it.name }
                    .forEach { entry -> jar.getInputStream(entry).use { action(entry.name.removePrefix(prefix), it) } }
            }
            else -> return false
        }
        return true
    }
}
