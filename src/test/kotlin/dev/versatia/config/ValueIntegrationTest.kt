package dev.versatia.config

import dev.versatia.EnhancementException
import dev.versatia.LifecycleEvent
import dev.versatia.PluginEnhancer
import dev.versatia.PluginStates
import dev.versatia.ProcessorLoader
import dev.versatia.engine.descriptor.DescriptorLoader
import dev.versatia.ksp.VersatiaSymbolProcessorProvider
import dev.versatia.testsupport.FakeCore
import dev.versatia.testsupport.Recorder
import dev.versatia.testsupport.fakePlugin
import dev.versatia.testsupport.testContext
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import java.io.File
import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi
import org.junit.jupiter.api.io.TempDir

/** End to end: a plugin with `@Value` properties is compiled with the real KSP processor and run through the runtime. */
@OptIn(ExperimentalCompilerApi::class)
class ValueIntegrationTest {
    @TempDir
    lateinit var tempDir: File

    private val source = """
        package com.example.values

        import dev.versatia.Phase
        import dev.versatia.VersatiaPlugin
        import dev.versatia.config.PreviousValueTracking
        import dev.versatia.config.Value
        import dev.versatia.di.LocalBean
        import dev.versatia.lifecycle.AutoInvoke
        import dev.versatia.testsupport.Recorder
        import dev.versatia.util.type.Percent

        class ValuesPlugin : VersatiaPlugin()

        enum class Mode { EASY, HARD }

        object Limits {
            @Value("limits.max")
            private var max = 0

            @Value("limits.mode", file = "rules.yml")
            var mode = Mode.EASY

            @AutoInvoke(Phase.PLUGIN_RELOAD_OR_START)
            fun report() = Recorder.record("Limits.report", max to mode)
        }

        @LocalBean
        class Shop {
            @Value("shop.hours")
            var hours: List<Int> = emptyList()

            @Value("shop.tax")
            var tax: Percent? = null

            @Value("shop.slots")
            val slots = PreviousValueTracking<Int>()

            @Value("shop.zone")
            private val zone = PreviousValueTracking<String?>()

            @AutoInvoke(Phase.PLUGIN_RELOAD_OR_START)
            fun report() = Recorder.record("Shop.report", hours to tax)

            @AutoInvoke(Phase.PLUGIN_RELOAD_OR_START)
            fun track() = Recorder.record("Shop.track", listOf(slots.previous, slots.value, slots.changed, zone.value))
        }
    """.trimIndent()

    /** The sample plugin compiled with the real KSP processor, in a class loader of its own. */
    private fun compile(): URLClassLoader {
        val pluginYml = File(tempDir, "plugin.yml").apply { writeText("name: Values\nmain: com.example.values.ValuesPlugin\n") }
        val result = KotlinCompilation().apply {
            sources = listOf(SourceFile.kotlin("Values.kt", source))
            inheritClassPath = true
            jvmTarget = "25"
            messageOutputStream = System.out
            configureKsp {
                symbolProcessorProviders += VersatiaSymbolProcessorProvider()
                withCompilation = true
                processorOptions["versatia.pluginYml"] = pluginYml.path
            }
        }.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        return URLClassLoader(arrayOf(result.outputDirectory.toURI().toURL()), Recorder::class.java.classLoader)
    }

    @Test
    fun `values flow from the generated descriptor through the runtime`() {
        Recorder.reset()
        val loader = compile()
        val dataFolder = tempDir.resolve("plugins/Values").apply { mkdirs() }
        dataFolder.resolve("config.yml").writeText("limits:\n  max: 4\nshop:\n  hours: [8, 20]\n  slots: 3\n")
        dataFolder.resolve("rules.yml").writeText("limits:\n  mode: hard\n")
        val states = PluginStates().also(::FakeCore)
        val enhancer = PluginEnhancer(ProcessorLoader())
        fun enhance(event: LifecycleEvent) {
            val context = testContext("Values", states, loader, event, fakePlugin("Values", loader, dataFolder))
            enhancer.enhance(DescriptorLoader.load("com.example.values.ValuesPlugin", context), context)
        }

        enhance(LifecycleEvent.START)
        assertEquals(listOf("Limits.report", "Shop.report", "Shop.track"), Recorder.names())
        assertEquals(4 to loader.enumConstant("HARD"), Recorder.instanceOf("Limits.report"))
        assertEquals(listOf(8, 20) to null, Recorder.instanceOf("Shop.report"))
        assertEquals(listOf(null, 3, true, null), Recorder.instanceOf("Shop.track"))

        Recorder.reset()
        dataFolder.resolve("config.yml").writeText("limits:\n  max: 5\nshop:\n  hours: [9]\n  tax: 2.5%\n  slots: 4\n  zone: UTC\n")
        enhance(LifecycleEvent.RELOAD)
        assertEquals(5 to loader.enumConstant("HARD"), Recorder.instanceOf("Limits.report"))
        assertEquals("([9], 2.5%)", Recorder.instanceOf("Shop.report").toString())
        assertEquals(listOf(3, 4, true, "UTC"), Recorder.instanceOf("Shop.track"), "the tracked value keeps the one it replaced")
    }

    @Test
    fun `a start adds to a file the required keys its copy in the JAR has, a reload never`() {
        Recorder.reset()
        val loader = compile()
        val dataFolder = tempDir.resolve("plugins/Values").apply { mkdirs() }
        val config = dataFolder.resolve("config.yml").apply { writeText("limits:\n  note: kept\nshop:\n  hours: [8, 20]\n") }
        dataFolder.resolve("rules.yml").writeText("limits:\n  mode: hard\n")
        val shipped = "limits:\n  # The most there may be\n  max: 7\nshop:\n  hours: [9]\n  tax: 5%\n  slots: 2\n  zone: UTC\n"
        val states = PluginStates().also(::FakeCore)
        fun enhance(event: LifecycleEvent) {
            val plugin = fakePlugin("Values", loader, dataFolder, resources = mapOf("resources/config.yml" to shipped))
            val context = testContext("Values", states, loader, event, plugin)
            PluginEnhancer(ProcessorLoader()).enhance(DescriptorLoader.load("com.example.values.ValuesPlugin", context), context)
        }

        enhance(LifecycleEvent.START)
        assertEquals(7 to loader.enumConstant("HARD"), Recorder.instanceOf("Limits.report"))
        assertEquals(listOf(8, 20) to null, Recorder.instanceOf("Shop.report"), "the hours stay the file's, and the optional tax is not added")
        assertEquals(listOf(null, 2, true, null), Recorder.instanceOf("Shop.track"))
        val completed = config.readText()
        assertContains(completed, "# The most there may be\nlimits.max: 7\n")
        assertContains(completed, "shop.slots: 2\n")
        assertFalse("tax" in completed || "zone" in completed, completed)
        assertContains(completed, "note: kept")

        config.writeText(completed.replace("limits.max: 7\n", ""))
        val failure = assertFailsWith<EnhancementException> { enhance(LifecycleEvent.RELOAD) }
        assertContains(failure.message.orEmpty(), "No value present at \"limits.max\"")
    }

    private fun ClassLoader.enumConstant(name: String) = loadClass("com.example.values.Mode").enumConstants.single { (it as Enum<*>).name == name }
}
