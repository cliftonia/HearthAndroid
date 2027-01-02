package app.hearth.domain

/**
 * How hard OpenAI's and Gemini's own models are asked to think. Neither's list of models says which of them think or
 * what each may be told, and a model refuses a request that names a level it does not have, so what their documents
 * say of each family is kept here.
 */
internal object CloudEffort {
    private val openAiThinkers = Regex("""^(gpt-([5-9]|[1-9]\d)|o\d).*""")
    private val geminiThinkers = Regex("""^gemini-(2\.5|[3-9]|[1-9]\d|flash|pro|helium).*""")
    private val openAiStoppers = Regex("""^gpt-(5\.[1-6]|6-sol).*""")

    /** Whether a model is known, by its name, to think before it replies. */
    fun isKnownToThink(name: String, provider: CloudProviderKind): Boolean = when (provider) {
        CloudProviderKind.OPENAI -> openAiThinkers.matches(name) && "chat" !in name
        CloudProviderKind.GEMINI -> geminiThinkers.matches(name)
        CloudProviderKind.OPENROUTER, CloudProviderKind.ANTHROPIC, CloudProviderKind.CUSTOM -> false
    }

    /** The level as the model takes it. With thinking off, a model that cannot stop is asked for the least it has. */
    fun word(level: ThinkingLevel, name: String, provider: CloudProviderKind): String {
        val isPro = provider == CloudProviderKind.OPENAI && "pro" in name.split('-')
        val least = if (isPro) "medium" else "low"
        return when (level) {
            ThinkingLevel.OFF -> if (!isPro && canStop(name, provider)) "none" else least
            ThinkingLevel.LOW -> least
            ThinkingLevel.MEDIUM -> "medium"
            ThinkingLevel.HIGH -> "high"
        }
    }

    private fun canStop(name: String, provider: CloudProviderKind): Boolean = when (provider) {
        CloudProviderKind.OPENAI -> openAiStoppers.matches(name)
        CloudProviderKind.GEMINI -> name.startsWith("gemini-2.5-flash")
        CloudProviderKind.OPENROUTER, CloudProviderKind.ANTHROPIC, CloudProviderKind.CUSTOM -> false
    }
}
