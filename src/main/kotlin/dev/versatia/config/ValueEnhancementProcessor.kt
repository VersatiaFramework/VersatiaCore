package dev.versatia.config

import dev.versatia.EnhancementContext
import dev.versatia.EnhancementProcessor
import dev.versatia.LifecycleEvent
import dev.versatia.StateKey
import dev.versatia.classLoader
import dev.versatia.debug
import dev.versatia.failure
import dev.versatia.receiverOf
import dev.versatia.targetAs
import dev.versatia.di.BeanResolver
import dev.versatia.di.ExposedBeanRegistry
import dev.versatia.engine.descriptor.EnhancedElement
import dev.versatia.engine.descriptor.MemberOwner
import dev.versatia.engine.descriptor.PropertyTarget
import dev.versatia.engine.descriptor.SubclassInstances
import dev.versatia.engine.yaml.appendYaml
import dev.versatia.resources.ExtractResources
import dev.versatia.resources.PluginResources
import dev.versatia.util.config.ConfigurationValueException
import dev.versatia.util.config.loadYamlOrThrow
import java.io.IOException
import org.bukkit.configuration.ConfigurationSection
import org.bukkit.configuration.InvalidConfigurationException
import org.bukkit.configuration.file.YamlConfiguration

/**
 * Sets `@Value` properties from the YAML files of the plugin's data folder. It works in `process`
 * itself, so the values are in place before any completion action: before the plugin's
 * `Reloadable` beans are reloaded and before the `@AutoInvoke` functions run. The descriptor lists
 * the properties after the beans, so at start the beans are declared and the files extracted by
 * then. Every value is read before any property is set, so a broken file leaves the plugin as it
 * was. The values of the main class and of objects are set at once. Those of beans go to every
 * instance, the plugin's own and each one its prototypes make for other plugins: at start they
 * are kept and handed to the bean session, which supplies a constructor property, as a new filled
 * cell for a `PreviousValueTracking`, and sets the body properties right after the constructor,
 * so every instance, however late it is made, starts with the values current then; a bean
 * constructor sees the values of the main class, of objects and of the beans it takes. At a
 * reload the values replace the kept ones and are set on every live instance. A class a subclass
 * enhancement creates without being a bean, such as a plain Listener or BackgroundTask, is handled
 * like a bean with its single instance in `SubclassInstances`: made when the plugin has been
 * enhanced, so before the listener is registered or the task first runs, and set at a reload
 * before the tasks restart. The bean classes are
 * marked in the exposed-bean registry, so a reload of the plugin reloads the plugins holding them,
 * and only those. Every receiver is resolved before the first property is set, and a file path
 * that leaves the data folder is refused. At the plugin's start, once its resources were
 * extracted, a file is first completed with the required keys it lacks and its copy in the JAR
 * has (see [ConfigAdditions]); a reload never completes one, so a key an admin mistyped fails it.
 * See docs/runtime.md.
 */
class ValueEnhancementProcessor : EnhancementProcessor {
    override fun process(elements: List<EnhancedElement>, context: EnhancementContext) {
        val bindings = elements.map { element ->
            val target = element.targetAs<PropertyTarget>(this)
            val arguments = element.annotation.arguments
            Binding(target, arguments["file"] as String, arguments["key"] as String, (arguments["mapper"] as? String)?.takeIf { it != NO_MAPPER })
        }
        val starting = context.event == LifecycleEvent.START
        val completing = starting && context.state[PluginResources.EXTRACTED] != null
        val files = bindings.map { it.file }.distinct().associateWith { file ->
            val loaded = load(file, context)
            if (completing) complete(file, loaded, bindings.filter { it.file == file && it.required }.map { it.key }, context) ?: loaded else loaded
        }
        val reader = ValueReader(context.classLoader)
        val values = bindings.map { it to read(it, reader, files.getValue(it.file), context) }
        val (beanValues, rest) = values.partition { (binding, _) -> binding.target.owner == MemberOwner.INSTANCE }
        val (createdValues, otherValues) = rest.partition { (binding, _) -> binding.target.owner == MemberOwner.SUBCLASS_INSTANCE }
        val created = SubclassInstances.of(context)
        val assignments = otherValues.map { (binding, value) -> Assignment(binding, context.receiverOf(binding.target), value) } +
            if (starting) emptyList()
            else beanValues.flatMap { (binding, value) -> instancesOf(binding, context).map { Assignment(binding, it, value) } } +
                createdValues.mapNotNull { (binding, value) -> created.existing(binding.target.className)?.let { Assignment(binding, it, value) } }
        val current = context.state.getOrPut(CURRENT) { HashMap() }
        values.forEach { (binding, value) -> current[binding.description] = value }
        assignments.forEach { assign(it.binding, it.receiver, it.value, context) }
        if (starting) {
            prepare(beanValues.map { it.first }, current, context)
            prepare(createdValues.map { it.first }, current, created, context)
        }
        context.debug { "set ${values.size} values, ${bindings.groupBy({ it.file }, { it.key }).entries.joinToString("; ") { (file, keys) -> "$file: ${keys.joinToString()}" }}" }
    }

    private class Binding(val target: PropertyTarget, val file: String, val key: String, val mapper: String?) {
        val description get() = target.description

        /** Whether the key must be in the file: a missing one is an error, as for [ValueReader.read]. */
        val required get() = !(target.type.nullable || target.type.name == TRACKING && target.type.arguments.single().nullable)
    }

    private class Assignment(val binding: Binding, val receiver: Any, val value: Any?)

    private fun load(file: String, context: EnhancementContext): ConfigurationSection {
        val dataFolder = context.plugin.dataFolder.toPath().toAbsolutePath().normalize()
        val path = dataFolder.resolve(file).normalize().toFile()
        if (!path.toPath().startsWith(dataFolder) || path.toPath() == dataFolder)
            throw context.failure("the @Value file \"$file\" lies outside the data folder; name a path relative to it, such as config.yml")
        if (!path.isFile) missingFileMessage(file, context).let { throw context.failure(it, ConfigurationValueException(it)) }
        return try {
            loadYamlOrThrow(path, context.plugin)
        } catch (e: Exception) {
            throw context.failure("$file could not be read", e)
        }
    }

    /**
     * Appends to [file] those of [keys] that [loaded], its content, lacks and its copy in the plugin JAR has, so that a
     * new version of the plugin brings its new settings to an existing file; the file read again, or null when nothing
     * was added.
     */
    private fun complete(file: String, loaded: ConfigurationSection, keys: List<String>, context: EnhancementContext): ConfigurationSection? {
        if (keys.all(loaded::contains)) return null
        val shipped = context.plugin.getResource("${ExtractResources.DIRECTORY}/$file")?.use { stream ->
            try {
                YamlConfiguration().apply { loadFromString(stream.readAllBytes().toString(Charsets.UTF_8)) }
            } catch (e: InvalidConfigurationException) {
                throw context.failure("the copy of $file in the plugin JAR is not valid YAML: ${e.message}", e)
            }
        } ?: return null
        val addition = ConfigAdditions.of(loaded, shipped, keys, context.plugin.name) ?: return null
        val shown = listOfNotNull(context.plugin.dataFolder.absoluteFile.parentFile?.name, context.plugin.dataFolder.name, file).joinToString("/")
        try {
            appendYaml(context.plugin.dataFolder.resolve(file), addition.text)
        } catch (e: IOException) {
            throw context.failure("$shown lacks ${addition.keys.joinToString { "\"$it\"" }}, which could not be added to it: ${e.message}", e)
        }
        context.plugin.logger.info("Added the new settings ${addition.keys.joinToString { "\"$it\"" }} to $shown")
        return load(file, context)
    }

    /** A hint for the server admin when the JAR carries a default copy, for the plugin's developer otherwise. */
    private fun missingFileMessage(file: String, context: EnhancementContext) =
        if (context.classLoader.getResource("${ExtractResources.DIRECTORY}/$file") != null) {
            "$file is missing from the data folder; put it back, or reload the plugin to restore the default copy from the plugin JAR"
        } else {
            "$file is missing from the data folder and the plugin JAR has no default copy; create it, or, as the plugin's developer, " +
                "ship it as ${ExtractResources.DIRECTORY}/$file in the JAR, which is extracted at start and reload unless @DisableVersatiaFeatures(extractResources = true) is set"
        }

    private fun read(binding: Binding, reader: ValueReader, file: ConfigurationSection, context: EnhancementContext) = try {
        reader.read(file, binding.key, binding.target.type, binding.mapper)
    } catch (e: Exception) {
        throw context.failure("${binding.description} could not be read from ${binding.file}: ${reasonOf(e)}", e)
    } catch (e: LinkageError) {
        throw context.failure("${binding.description} could not be read from ${binding.file}: ${reasonOf(e)}", e)
    }

    /**
     * Hands the bean values to the session for every instance it makes from now on: constructor
     * properties as supplied arguments, body properties set right after the constructor. Both read
     * [current], so an instance made after a reload starts with the values of that reload.
     */
    private fun prepare(bindings: List<Binding>, current: Map<String, Any?>, context: EnhancementContext) {
        if (bindings.isEmpty()) return
        val beans = context.state[BeanResolver.KEY] ?: throw noBean(bindings.first(), context)
        val exposed = ExposedBeanRegistry.of(context)
        bindings.map { it.target.className }.distinct().forEach { exposed.followOwnerReloads(context.plugin.name, it) }
        val (passed, assigned) = bindings.partition { it.target.constructorParameter != null }
        for (binding in passed) beans.supply(binding.target.className, binding.target.constructorParameter!!) { argumentOf(binding, current) }
        for ((className, properties) in assigned.groupBy { it.target.className }) {
            val prepared = beans.onInstanceCreated(className) { instance -> properties.forEach { assign(it, instance, current[it.description], context) } }
            if (!prepared) throw noBean(properties.first(), context)
        }
    }

    /** The same for the classes a subclass enhancement creates, whose single instance is made when the plugin has been enhanced. */
    private fun prepare(bindings: List<Binding>, current: Map<String, Any?>, created: SubclassInstances, context: EnhancementContext) {
        val (passed, assigned) = bindings.partition { it.target.constructorParameter != null }
        for (binding in passed) if (!created.supply(binding.target.className, binding.target.constructorParameter!!) { argumentOf(binding, current) })
            throw context.failure("${binding.target.className} was created before its @Value constructor property ${binding.description} was read; a processor creating it must wait for onPluginEnhanced")
        for ((className, properties) in assigned.groupBy { it.target.className })
            created.onInstanceCreated(className) { instance -> properties.forEach { assign(it, instance, current[it.description], context) } }
    }

    /** The argument of a constructor property: its current value, or a new cell holding it for a `PreviousValueTracking`. */
    private fun argumentOf(binding: Binding, current: Map<String, Any?>): Any? {
        val value = current[binding.description]
        return if (binding.target.type.name == TRACKING) PreviousValueTracking<Any?>().also { it.value = value } else value
    }

    private fun instancesOf(binding: Binding, context: EnhancementContext) =
        context.state[BeanResolver.KEY]?.instancesOf(binding.target.className).orEmpty()
            .ifEmpty { throw noBean(binding, context) }

    private fun noBean(binding: Binding, context: EnhancementContext) = context.failure("no bean ${binding.target.className} exists to set ${binding.description} on")

    private fun assign(binding: Binding, instance: Any, value: Any?, context: EnhancementContext) {
        try {
            binding.target.setter.set(context.classLoader, instance, value)
        } catch (e: Exception) {
            throw context.failure("${binding.description} could not be set: ${reasonOf(e)}", e)
        } catch (e: LinkageError) {
            throw context.failure("${binding.description} could not be set: ${reasonOf(e)}", e)
        }
    }

    private fun reasonOf(e: Throwable) = e.message ?: e.javaClass.name

    private companion object {
        val NO_MAPPER: String = NoMapper::class.java.name
        val TRACKING = PreviousValueTracking::class.qualifiedName

        /** The values last read, by property: what an instance made later starts with. */
        val CURRENT = StateKey<MutableMap<String, Any?>>("Value.current")
    }
}
