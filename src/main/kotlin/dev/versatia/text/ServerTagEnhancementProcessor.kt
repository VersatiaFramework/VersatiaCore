package dev.versatia.text

import dev.versatia.EnhancementContext
import dev.versatia.EnhancementProcessor
import dev.versatia.StateKey
import dev.versatia.di.BeanResolver
import dev.versatia.di.isPrimary
import dev.versatia.engine.descriptor.ClassTarget
import dev.versatia.engine.descriptor.EnhancedElement
import dev.versatia.engine.descriptor.Parameter
import dev.versatia.failure
import dev.versatia.targetAs

/**
 * Offers the plugin's `@ServerTag` beans to the tags of the whole server once its beans exist,
 * before its start functions run, and withdraws them when the plugin stops: the offer is an entry
 * of the plugin's state, closed when that state goes, whether the plugin stops or its start fails.
 * The name comes from the annotation, checked here against MiniMessage's own tags, which KSP does
 * not know; the server's tags are reached through the plugin's own `Text`, which VersatiaCore makes
 * for every plugin. See docs/runtime.md.
 */
class ServerTagEnhancementProcessor : EnhancementProcessor {
    override fun process(elements: List<EnhancedElement>, context: EnhancementContext) = context.onPluginEnhanced { offer(elements, context) }

    private fun offer(elements: List<EnhancedElement>, context: EnhancementContext) {
        val beans = context.state[BeanResolver.KEY]
            ?: throw context.failure("${elements.first().target.className} is a server tag, but the plugin has no bean container; extend VersatiaPlugin")
        val text = beans.resolve("@ServerTag", listOf(Parameter(Text::class.java.name))).single()
        val server = (text as? TextImpl)?.serverTags
            ?: throw context.failure("the Text bean is ${text.javaClass.name}, not VersatiaCore's; server tags need VersatiaCore's")
        val offers = elements.map { offerOf(it, beans, context) }
        try {
            server.offer(offers)
        } catch (e: IllegalArgumentException) {
            throw context.failure(e.message ?: "its server tags conflict with others", e)
        }
        context.state.getOrPut(OFFERED) { Offered(server, context.plugin.name) }
    }

    private fun offerOf(element: EnhancedElement, beans: BeanResolver, context: EnhancementContext): ServerTags.Offer {
        val target = element.targetAs<ClassTarget>(this)
        val tag = beans.instanceOf(target.className) as? ArgumentTag ?: throw context.failure("${target.className} is a server tag but no ArgumentTag")
        val name = element.annotation.arguments["name"] as? String
            ?: throw context.failure("${target.className} names no server tag; write @ServerTag(\"name\") on the class itself")
        val key = TagNames.key(name)
        if (!TagNames.OWN.matches(name) || TagNames.STANDARD.has(key) || key.startsWith(TagNames.RESERVED))
            throw context.failure("@ServerTag(\"$name\") on ${target.className} cannot name a tag: it is a MiniMessage tag, starts with \"${TagNames.RESERVED}\" or is no tag name; choose another name")
        return ServerTags.Offer(context.plugin.name, target.className, key, target.annotations.isPrimary(), tag)
    }

    /** What a plugin offered, withdrawn when its state goes. */
    private class Offered(private val server: ServerTags, private val owner: String) : AutoCloseable {
        override fun close() = server.withdraw(owner)
    }

    private companion object {
        val OFFERED = StateKey<Offered>("serverTags")
    }
}
