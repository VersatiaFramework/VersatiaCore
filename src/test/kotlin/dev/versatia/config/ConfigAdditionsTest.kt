package dev.versatia.config

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.bukkit.configuration.file.YamlConfiguration

/** What a start adds to a file from its copy in the plugin JAR, and how the file reads afterwards. */
class ConfigAdditionsTest {
    private fun yaml(text: String) = YamlConfiguration().apply { loadFromString(text) }

    /** [server] after [addition] was appended to it, read as the plugin reads it then. */
    private fun completed(server: String, addition: ConfigAddition) = yaml("$server\n${addition.text}")

    @Test
    fun `a missing key comes with its comments, and the values the file has stay`() {
        val server = "duration: 10s\n"
        val shipped = "# How many slots the bar takes\nbar-size: 6\n\n# Shift or not\nout-of-combat: sneak # sneak or always\nduration: 5s\n"
        val addition = ConfigAdditions.of(yaml(server), yaml(shipped), listOf("bar-size", "out-of-combat", "duration"), "Skills")!!
        assertEquals(listOf("bar-size", "out-of-combat"), addition.keys)
        assertTrue(addition.text.startsWith("# Added by Skills: settings of its new version\n"), addition.text)
        assertContains(addition.text, "# How many slots the bar takes\nbar-size: 6\n")
        assertContains(addition.text, "# sneak or always")
        val read = completed(server, addition)
        assertEquals(6, read.getInt("bar-size"))
        assertEquals("sneak", read.getString("out-of-combat"))
        assertEquals("10s", read.getString("duration"))
    }

    @Test
    fun `a key of a section the file has is added in dots, which extends the section`() {
        val server = "lore:\n  order: [name, stats]\n"
        val shipped = "lore:\n  order: [name]\n  # How an item shows what a player misses\n  unusable: requirements\n"
        val addition = ConfigAdditions.of(yaml(server), yaml(shipped), listOf("lore.order", "lore.unusable"), "Items")!!
        assertEquals(listOf("lore.unusable"), addition.keys)
        assertContains(addition.text, "# How an item shows what a player misses\nlore.unusable: requirements\n")
        val read = completed(server, addition)
        assertEquals(listOf("name", "stats"), read.getStringList("lore.order"))
        assertEquals("requirements", read.getString("lore.unusable"))
    }

    @Test
    fun `a missing section comes whole, with the comments inside it`() {
        val server = "bar-size: 6\n"
        val shipped = "# The icon of a skill that cools down\ncooldown-icon:\n  material: gray_dye\n  # A model of the resource pack\n  model: rpg:cooldown\n"
        val addition = ConfigAdditions.of(yaml(server), yaml(shipped), listOf("cooldown-icon"), "Skills")!!
        assertContains(addition.text, "# The icon of a skill that cools down\ncooldown-icon:\n")
        assertContains(addition.text, "# A model of the resource pack\n")
        val read = completed(server, addition)
        assertEquals("gray_dye", read.getString("cooldown-icon.material"))
        assertEquals("rpg:cooldown", read.getString("cooldown-icon.model"))
        assertEquals(6, read.getInt("bar-size"))
    }

    @Test
    fun `nothing is added for keys the file has or its copy in the JAR lacks`() =
        assertNull(ConfigAdditions.of(yaml("a: 1\n"), yaml("a: 2\n"), listOf("a", "b"), "Shop"))
}
