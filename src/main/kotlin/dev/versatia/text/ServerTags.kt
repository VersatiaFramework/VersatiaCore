package dev.versatia.text

import dev.versatia.di.LocalBean

/**
 * The tags of the whole server: what the `@ServerTag` beans of the running plugins add, which the
 * `Text` of every plugin consults after its own tags. A name has one tag in use: the only one, or
 * the `@Primary` one among several. An offer that would leave a name with several and no single
 * `@Primary` among them is refused, so the plugin making it fails its start; when the `@Primary`
 * one is withdrawn and several remain, the one offered first is used. Offered and withdrawn on the
 * main thread, read on any. See docs/messages.md.
 */
@LocalBean
internal class ServerTags {
    /** A tag [owner] offers under [name], in lower case, made by its bean [className]. */
    class Offer(val owner: String, val className: String, val name: String, val primary: Boolean, val tag: ArgumentTag) {
        override fun toString() = "$className of $owner"
    }

    @Volatile
    private var offers = emptyList<Offer>()

    /** The tags in use by name, in lower case: a new map whenever they change, so a text can tell by identity what it kept is stale. */
    @Volatile
    var inUse = emptyMap<String, ArgumentTag>()
        private set

    /** Adds [added], all or none: throws an [IllegalArgumentException] naming the competitors when one would be ambiguous. */
    @Synchronized
    fun offer(added: List<Offer>) {
        val next = offers + added
        for (name in added.map { it.name }.distinct()) {
            val competing = next.filter { it.name == name }
            val primaries = competing.filter { it.primary }
            if (competing.size == 1 || primaries.size == 1) continue
            val prefix = "The server tag \"$name\" would be added by several beans: ${competing.joinToString()}"
            throw IllegalArgumentException(
                if (primaries.isEmpty()) "$prefix; mark the one to use @Primary, or remove the others"
                else "$prefix, and several are @Primary: ${primaries.joinToString()}; keep @Primary on one",
            )
        }
        update(next)
    }

    /** Removes what [owner] offered. */
    @Synchronized
    fun withdraw(owner: String) = update(offers.filter { it.owner != owner })

    private fun update(next: List<Offer>) {
        offers = next
        inUse = next.groupBy { it.name }.mapValues { (_, competing) -> (competing.singleOrNull { it.primary } ?: competing.first()).tag }
    }
}
