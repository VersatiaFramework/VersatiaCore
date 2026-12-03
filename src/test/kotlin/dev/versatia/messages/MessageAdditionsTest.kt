package dev.versatia.messages

import java.io.File
import java.util.logging.Logger
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.jupiter.api.io.TempDir

/** What a start adds to a message file from its copy in the plugin JAR, and how the messages read afterwards. */
class MessageAdditionsTest {
    @TempDir
    lateinit var dataFolder: File

    private fun load() = MessageLoader("Shop", dataFolder, CountingText(), Logger.getLogger("test.MessageAdditionsTest")).load()

    @Test
    fun `a new message comes with its comments and its exact text, and the file then reads it`() {
        val file = dataFolder.resolve("messages/shop.yml").apply { parentFile.mkdirs(); writeText("greeting: \"Hi\"\n") }
        val shipped = """
            greeting: "Hello"
            # {skill} is the name of the skill
            sneak-to-use: "<neutral>Hold \"Shift\" to use {skill}."
            shop:
              # One line per rule
              rules:
                - "one"
                - 'two: \ yes'
        """.trimIndent()
        val addition = MessageAdditions.of(shipped, "messages/shop.yml", setOf("greeting"), "Shop")!!
        assertEquals(listOf("sneak-to-use", "shop.rules"), addition.keys)
        assertContains(addition.text, "# Added by Shop: messages of its new version\n# {skill} is the name of the skill\nsneak-to-use: ")
        assertContains(addition.text, "# One line per rule\nshop.rules:\n")
        file.appendText("\n${addition.text}")
        val messages = load()
        assertEquals("Hi", messages.getValue("greeting").raw, "the server's own text stays")
        assertEquals("<neutral>Hold \"Shift\" to use {skill}.", messages.getValue("sneak-to-use").raw)
        assertEquals("one\ntwo: \\ yes", messages.getValue("shop.rules").raw)
    }

    @Test
    fun `a key that is a group of the server's messages, or lies inside one of them, is left alone`() =
        assertNull(MessageAdditions.of("shop: \"A message\"\nvault:\n  owner: \"Bob\"\n", "messages/shop.yml", setOf("shop.title", "vault"), "Shop"))
}
