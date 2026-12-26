package com.ahcrazy.video2.core.net

/** Which job a dub text request does. The meaning check is a judge: it is better asked of a model that did not write the line. */
enum class TextStage { WORDING, CHECK }

/** Which company's model family a model belongs to, so a judge can be picked from another family than the writer. */
object ModelFamily {
    fun of(providerId: String, model: String?): String {
        val m = model?.lowercase().orEmpty()
        return when {
            m.isEmpty() -> ofProvider(providerId)
            "gemini" in m || "gemma" in m || "helium" in m || "hydrogen" in m -> "google"
            "gpt" in m -> "openai"
            "qwen" in m -> "alibaba"
            "glm" in m -> "zhipu"
            "kimi" in m || "moonshot" in m -> "moonshot"
            "nemotron" in m -> "nvidia"
            "minimax" in m -> "minimax"
            "command" in m -> "cohere"
            "deepseek" in m -> "deepseek"
            "llama" in m -> "meta"
            "mistral" in m -> "mistral"
            else -> providerId
        }
    }

    /** The family of what the provider tries first (when only the provider, not the answering model, is known). */
    fun ofProvider(providerId: String): String =
        ModelChain.modelsFor(providerId, ChatClient.endpoints[providerId]?.defaultModel.orEmpty()).firstOrNull()
            ?.let { of(providerId, it) } ?: providerId
}

/**
 * The order in which the dub's text steps (wording, meaning check, acting notes, shortening) try the providers that have a key.
 * Cerebras and NVIDIA come before Groq: their free limits take a whole batch (Groq's 8,000 tokens a minute do not), and Cohere is
 * left out when any other provider has a key, to keep its 1,000 requests a month for what has no other way.
 */
object TextRouting {
    private val ORDER = listOf("gemini", "cerebras", "nvidia", "groq", "cloudflare", "sambanova", "zai", "openrouter", "cohere")

    fun order(keyed: Collection<String>, stage: TextStage, avoidFamily: String? = null,
              familyOf: (String) -> String = ModelFamily::ofProvider): List<String> {
        val all = ORDER.filter { it in keyed } + keyed.filter { it !in ORDER }.sorted()
        val list = all.filter { it != "cohere" }.ifEmpty { all }
        if (stage != TextStage.CHECK || avoidFamily == null) return list
        val (other, same) = list.partition { familyOf(it) != avoidFamily }
        return other + same
    }
}

/** What one provider answered to a text request: the text (null = no usable answer), the model that answered, the time and the reason when none. */
data class ProviderAnswer(val text: String?, val model: String?, val ms: Long, val failure: String? = null, val emptyReply: Boolean = false,
    /** Google's content filter refused this text: says nothing about the next request. */
    val refused: Boolean = false)
