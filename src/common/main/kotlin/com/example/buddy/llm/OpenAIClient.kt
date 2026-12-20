package com.example.buddy.llm

import com.example.buddy.config.AppConfigProvider
import com.example.buddy.data.Summary
import com.example.buddy.data.Role
import com.example.buddy.data.SummaryPoint
import com.example.buddy.data.SessionTags
import com.example.buddy.logging.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSource
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val TAG = "LLM"

private fun currentDateString(): String =
    LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", Locale.US))

private val REASONING_DELTA_KEYS = listOf("reasoning_content", "reasoning")

internal fun reasoningTextFromDelta(delta: JsonObject): String? {
    for (key in REASONING_DELTA_KEYS) {
        val value = delta.get(key) ?: continue
        if (value.isJsonNull || !value.isJsonPrimitive || !value.asJsonPrimitive.isString) continue
        val text = value.asString
        if (!text.isNullOrEmpty()) return text
    }
    return null
}

open class OpenAIClient internal constructor(
    protected val baseUrl: String,
    override val defaultModel: String,
    protected val httpClient: OkHttpClient
) : LlmClient {
    override var activeModel: String = defaultModel
    override val isReasoningSupported: Boolean = true

    protected val gson = Gson()

    private val contextLengths = java.util.concurrent.ConcurrentHashMap<String, Int>()

    internal fun setModelContextLength(modelId: String, length: Int?) {
        if (length != null && length > 0) contextLengths[modelId] = length else contextLengths.remove(modelId)
    }

    internal open fun buildChatRequestBody(
        messages: List<LlmMessage>,
        model: String,
        config: LlmGenerationConfig,
        tools: List<LlmTool>? = null
    ): JsonObject {
        val llmConfig = AppConfigProvider.current.llm
        val statedMaxTokens = config.maxTokens ?: llmConfig.maxTokens
        val requestedMaxTokens = if (config.applyResponseLimitMultiplier) {
            statedMaxTokens * llmConfig.responseLimitMultiplier
        } else {
            statedMaxTokens
        }
        val hardMaxTokens = clampToContextWindow(
            messages = messages,
            model = model,
            maxTokens = requestedMaxTokens,
            minTokens = llmConfig.minResponseTokens
        )
        val apiMessages = messages.map { msg -> buildApiMessage(msg) }
        return JsonObject().apply {
            addProperty("model", model)
            add("messages", JsonArray().apply { apiMessages.forEach { add(it) } })
            addProperty("max_tokens", hardMaxTokens)
            addProperty("temperature", config.temperature ?: llmConfig.temperature)
            addProperty("top_p", config.topP ?: llmConfig.topP)
            addProperty("top_k", config.topK ?: llmConfig.topK)
            addReasoningParameter(this, config.reasoningEffort, forSearchQuery = false)
            addProperty("stream", true)
            if (!tools.isNullOrEmpty()) {
                add("tools", JsonArray().apply {
                    tools.forEach { tool ->
                        add(JsonObject().apply {
                            addProperty("type", "function")
                            add("function", JsonObject().apply {
                                addProperty("name", tool.name)
                                addProperty("description", tool.description)
                                add("parameters", tool.parameters)
                            })
                        })
                    }
                })
                addProperty("tool_choice", "auto")
            }
        }
    }

    private fun buildApiMessage(msg: LlmMessage): JsonObject = JsonObject().apply {
        addProperty("role", msg.role.toApiRole())
        when {
            msg.role == Role.TOOL -> {
                addProperty("content", msg.content)
                msg.toolCallId?.let { addProperty("tool_call_id", it) }
            }
            !msg.toolCalls.isNullOrEmpty() -> {
                if (msg.content.isNotBlank()) addProperty("content", msg.content) else add("content", null)
                add("tool_calls", JsonArray().apply {
                    msg.toolCalls.forEach { call ->
                        add(JsonObject().apply {
                            addProperty("id", call.id)
                            addProperty("type", "function")
                            add("function", JsonObject().apply {
                                addProperty("name", call.name)
                                addProperty("arguments", call.arguments)
                            })
                        })
                    }
                })
            }
            msg.imageBase64 != null && msg.content.isNotBlank() ->
                add("content", buildMessageContent(msg.content, msg.imageBase64))
            else -> addProperty("content", msg.content)
        }
    }

    private fun clampToContextWindow(messages: List<LlmMessage>, model: String, maxTokens: Int, minTokens: Int): Int {
        val contextLength = contextLengths[model] ?: return maxTokens
        val promptTokens = messages.sumOf { it.content.length } / 4
        if (promptTokens + maxTokens > contextLength) {
            val clamped = maxOf(contextLength - promptTokens, minTokens)
            Log.warning(TAG, "Response budget clamped to context window",
                "model=$model, window=$contextLength, promptEstimate=$promptTokens, requested=$maxTokens, clamped=$clamped")
            return clamped
        }
        return maxTokens
    }

    private val normalizedBaseUrl: String
        get() = baseUrl.trimEnd('/')

    private fun executeStreamingRequest(requestBody: JsonObject, cancellationJob: Job? = null): String? {
        requestBody.addProperty("stream", true)

        val request = Request.Builder()
            .url("$normalizedBaseUrl/chat/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(gson.toJson(requestBody).toRequestBody("application/json".toMediaType()))
            .build()

        val call = httpClient.newCall(request)
        cancellationJob?.invokeOnCompletion { call.cancel() }

        return call.execute().use { response ->
            if (!response.isSuccessful) return@use null
            val source: BufferedSource = response.body!!.source()
            val content = StringBuilder()
            while (!source.exhausted()) {
                val line = source.readUtf8Line()?.trim() ?: break
                if (line.isEmpty() || !line.startsWith("data:")) continue
                val data = line.removePrefix("data:").trim()
                if (data == "[DONE]") break
                try {
                    val json = gson.fromJson(data, JsonObject::class.java)
                    val choices = json.getAsJsonArray("choices")
                    if (choices != null && choices.size() > 0) {
                        val delta = choices[0].asJsonObject.getAsJsonObject("delta")
                        if (delta != null && delta.has("content") && !delta.get("content").isJsonNull) {
                            val chunk = delta.get("content").asString
                            if (!chunk.isNullOrEmpty()) content.append(chunk)
                        }
                    }
                } catch (_: Exception) { }
            }
            content.toString().takeIf { it.isNotBlank() }
        }
    }

    // Non-streaming request used for tiny, structured calls (query generation) whose whole
    // output is needed before the turn can proceed. Unlike executeStreamingRequest, it
    // surfaces the HTTP status/body on failure (so a 400 is distinguishable from a network
    // error) and returns finish_reason (so truncation is detectable via `finish_reason=length`).
    private fun executeNonStreamingRequest(requestBody: JsonObject, correlationId: String?, cancellationJob: Job?): RawSearchResponse? {
        val request = Request.Builder()
            .url("$normalizedBaseUrl/chat/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .post(gson.toJson(requestBody).toRequestBody("application/json".toMediaType()))
            .build()

        val call = httpClient.newCall(request)
        cancellationJob?.invokeOnCompletion { call.cancel() }

        return call.execute().use { response ->
            if (!response.isSuccessful) {
                val body = response.body?.string().orEmpty()
                Log.warning(TAG, "Search query request failed",
                    "HTTP ${response.code}: ${body.take(AppConfigProvider.current.search.logPreviewMaxChars)}", correlationId = correlationId)
                return@use null
            }
            val body = response.body?.string().orEmpty()
            try {
                val json = gson.fromJson(body, JsonObject::class.java)
                val choice = json.getAsJsonArray("choices").firstOrNull()?.asJsonObject
                val message = choice?.getAsJsonObject("message")
                val content = message?.get("content")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
                    ?.trim()
                val finishReason = choice?.get("finish_reason")
                    ?.takeIf { !it.isJsonNull }
                    ?.asString
                RawSearchResponse(content = content?.ifBlank { null }, finishReason = finishReason)
            } catch (e: Exception) {
                Log.error(TAG, "Failed to parse search query response", e.message, correlationId = correlationId)
                null
            }
        }
    }

    override fun streamCompletion(messages: List<LlmMessage>, model: String, config: LlmGenerationConfig): Flow<String> =
        streamEvents(messages, model, config, tools = null).transform { event ->
            if (event is LlmStreamEvent.TextDelta) emit(event.text)
        }

    override fun streamEvents(
        messages: List<LlmMessage>,
        model: String,
        config: LlmGenerationConfig,
        tools: List<LlmTool>?
    ): Flow<LlmStreamEvent> = flow {
        val requestBody = buildChatRequestBody(messages, model, config, tools)

        val request = Request.Builder()
            .url("$normalizedBaseUrl/chat/completions")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(gson.toJson(requestBody).toRequestBody("application/json".toMediaType()))
            .build()

        var retryCount = 0
        var currentCall: Call? = null
        currentCoroutineContext()[Job]?.invokeOnCompletion { currentCall?.cancel() }

        while (true) {
            try {
                currentCall = httpClient.newCall(request)
                currentCall!!.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw Exception("API error ${response.code}: ${response.body?.string()}")
                    }
                    val source: BufferedSource = response.body!!.source()
                    val toolCalls = sortedMapOf<Int, ToolCallAccumulator>()
                    var finishReason: String? = null
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line()?.trim() ?: break
                        if (line.isEmpty() || !line.startsWith("data:")) continue
                        val data = line.removePrefix("data:").trim()
                        if (data == "[DONE]") break
                        try {
                            val json = gson.fromJson(data, JsonObject::class.java)
                            val choices = json.getAsJsonArray("choices")
                            if (choices != null && choices.size() > 0) {
                                val choice = choices[0].asJsonObject
                                choice.get("finish_reason")?.takeIf { !it.isJsonNull }?.asString?.let { finishReason = it }
                                val delta = choice.getAsJsonObject("delta") ?: continue
                                if (delta.has("content") && !delta.get("content").isJsonNull) {
                                    val content = delta.get("content").asString
                                    if (!content.isNullOrEmpty()) emit(LlmStreamEvent.TextDelta(content))
                                }
                                reasoningTextFromDelta(delta)?.let { emit(LlmStreamEvent.ReasoningDelta(it)) }
                                delta.getAsJsonArray("tool_calls")?.forEach { element ->
                                    val obj = element.asJsonObject
                                    val index = obj.get("index")?.takeIf { it.isJsonPrimitive }?.asInt ?: toolCalls.size
                                    val accumulator = toolCalls.getOrPut(index) { ToolCallAccumulator() }
                                    obj.get("id")?.takeIf { !it.isJsonNull }?.asString?.let { accumulator.id = it }
                                    obj.getAsJsonObject("function")?.let { fn ->
                                        fn.get("name")?.takeIf { !it.isJsonNull }?.asString?.let { accumulator.name = it }
                                        fn.get("arguments")?.takeIf { !it.isJsonNull }?.asString?.let { accumulator.arguments.append(it) }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            Log.warning(TAG, "SSE parse failed", e.message)
                        }
                    }
                    if (toolCalls.isNotEmpty()) {
                        emit(LlmStreamEvent.ToolCalls(toolCalls.values.map { it.toToolCall() }))
                    }
                    emit(LlmStreamEvent.Finished(finishReason))
                }
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                retryCount++
                Log.warning(TAG, "Stream error (attempt $retryCount)", e.message)
                if (retryCount <= 2) {
                    delay(1000L * retryCount)
                } else {
                    throw e
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private class ToolCallAccumulator {
        var id: String = ""
        var name: String = ""
        val arguments = StringBuilder()

        fun toToolCall(): LlmToolCall = LlmToolCall(
            id = id.ifBlank { "call_${java.util.UUID.randomUUID()}" },
            name = name,
            arguments = arguments.toString().ifBlank { "{}" }
        )
    }

    protected open fun addReasoningParameter(requestBody: JsonObject, effort: ReasoningEffort?, forSearchQuery: Boolean = false) {
    }

    protected open fun shouldIncludeModel(modelJson: JsonObject): Boolean {
        return true
    }

    protected open fun getModelDisplayName(modelId: String): String = modelId

    protected open fun detectMultimodalFromApi(modelObj: JsonObject): Boolean {
        try {
            val architecture = modelObj.getAsJsonObject("architecture")
            if (architecture != null) {
                val modalityElement = architecture.get("modality")
                if (modalityElement != null && modalityElement.isJsonArray) {
                    val modality = modalityElement.asJsonArray
                    modality.forEach { element ->
                        if (element.isJsonPrimitive) {
                            val mod = element.asString.lowercase()
                            if (mod == "image" || mod == "vision" || mod == "audio" || mod == "video") {
                                return true
                            }
                        }
                    }
                }
            }
            val modalityElement = modelObj.get("modality")
            if (modalityElement != null && modalityElement.isJsonArray) {
                val modalityArray = modalityElement.asJsonArray
                modalityArray.forEach { element ->
                    if (element.isJsonPrimitive) {
                        val mod = element.asString.lowercase()
                        if (mod == "image" || mod == "vision" || mod == "audio" || mod == "video") {
                            return true
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.warning(TAG, "Error parsing modality from API", e.message)
        }
        return false
    }

    open fun isModelMultimodal(modelId: String): Boolean {
        val id = modelId.lowercase()
        val shortId = id.substringAfterLast('/')

        val multimodalPatterns = listOf(
            "gpt-4o", "gpt-4-turbo", "gpt-4-vision", "o1", "o3", "o4",
            "claude-3", "claude-4", "gemini", "vision", "-vl", "-vlm",
            "multimodal", "llava", "qwen-vl", "yi-vl", "internvl",
            "deepseek-vl", "minicpm-v", "cogvlm", "pixtral", "idefics",
            "phi-3-vision", "phi-4", "lucy"
        )

        multimodalPatterns.forEach { pattern ->
            if (shortId.contains(pattern)) return true
        }

        return false
    }

    override suspend fun getModels(): List<LlmModel> {
        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url("$normalizedBaseUrl/models")
                    .header("Content-Type", "application/json")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext emptyList()
                    val bodyString = response.body?.string() ?: ""
                    val element = gson.fromJson(bodyString, JsonElement::class.java)
                    val data = when {
                        element.isJsonArray -> element.asJsonArray
                        element.isJsonObject && element.asJsonObject.has("data") ->
                            element.asJsonObject.getAsJsonArray("data")
                        else -> {
                            Log.warning(TAG, "Unexpected /models response format")
                            return@withContext emptyList()
                        }
                    }
                    data.mapNotNull { modelObj ->
                        val modelJson = modelObj.asJsonObject
                        if (!shouldIncludeModel(modelJson)) return@mapNotNull null
                        val id = modelJson.get("id").asString
                        val contextLength = (modelJson.get("context_length") ?: modelJson.get("context_window"))
                            ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
                            ?.asInt
                        setModelContextLength(id, contextLength)
                        val isMultimodal = detectMultimodalFromApi(modelJson) || isModelMultimodal(id)
                        LlmModel(
                            id = id,
                            name = getModelDisplayName(id),
                            isMultimodal = isMultimodal,
                            contextLength = contextLength
                        )
                    }.sortedWith(
                        compareByDescending<LlmModel> { it.isMultimodal }
                            .thenBy { it.name }
                    )
                }
            } catch (e: Exception) {
                Log.error(TAG, "Failed to acquire model list", e.message)
                emptyList()
            }
        }
    }

    override suspend fun testConnection(): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = "$normalizedBaseUrl/models"
                Log.info(TAG, "Connection check", data = url)
                val request = Request.Builder()
                    .url(url)
                    .header("Content-Type", "application/json")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val code = response.code
                    Log.info(TAG, "Connection check completed (code: $code)")
                    response.isSuccessful
                }
            } catch (e: Exception) {
                Log.error(TAG, "Connection check failed", e.message)
                false
            }
        }
    }

    override suspend fun generateSearchQueryRaw(userMessage: String, summaries: List<Summary>, correlationId: String?, imageBase64: String?): RawSearchResponse {
        return withContext(Dispatchers.IO) {
            try {
                val includeImage = imageBase64 != null && isModelMultimodal(activeModel)
                val userMsg = JsonObject().apply {
                    addProperty("role", "user")
                    add("content", buildMessageContent(userMessage, imageBase64, includeImage))
                }

                val requestBody = JsonObject().apply {
                    addProperty("model", activeModel)
                    add("messages", JsonArray().apply {
                        val dateNote = "Current date: ${currentDateString()}.\n\n"
                        val limitNote = "\n\nEach query must be under ${AppConfigProvider.current.search.queryMaxChars} characters."
                        val systemContent = if (summaries.isNotEmpty()) {
                            dateNote + AppConfigProvider.current.search.queryPrompt + limitNote + "\n\n" + AppConfigProvider.current.summaries.formatSummariesContext(summaries)
                        } else {
                            dateNote + AppConfigProvider.current.search.queryPrompt + limitNote
                        }
                        add(JsonObject().apply {
                            addProperty("role", "system")
                            addProperty("content", systemContent)
                        })
                        add(userMsg)
                    })
                    addProperty("max_tokens", AppConfigProvider.current.search.queryMaxTokens)
                    addProperty("temperature", AppConfigProvider.current.search.queryTemperature)
                    addReasoningParameter(this, ReasoningEffort.LOW, forSearchQuery = true)
                }

                Log.debug(TAG, "Search query request", gson.toJson(requestBody), correlationId = correlationId)

                val content = executeNonStreamingRequest(requestBody, correlationId, coroutineContext[Job])
                if (content == null) {
                    Log.warning(TAG, "Failed to generate search query", correlationId = correlationId)
                }
                return@withContext content ?: RawSearchResponse(null, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.error(TAG, "Failed to generate search query", e.message, correlationId = correlationId)
                RawSearchResponse(null, null)
            }
        }
    }

    override suspend fun generateSummary(userQuestion: String, assistantResponse: String, model: String?, imageBase64: String?): Summary {
        return withContext(Dispatchers.IO) {
            try {
                val userContent = AppConfigProvider.current.prompts.summarizerUserTemplate
                    .format(userQuestion, assistantResponse)

                val systemMsg = JsonObject().apply {
                    addProperty("role", "system")
                    addProperty("content", AppConfigProvider.current.prompts.summarizerSystem.format(AppConfigProvider.current.summaries.minPoints, AppConfigProvider.current.summaries.maxPoints, AppConfigProvider.current.summaries.maxSessionTags, SessionTags.CATEGORIES.joinToString(", ")) +
                        "\n\nYour response must fit within ${AppConfigProvider.current.summaries.maxTokens} tokens maximum.")
                }
                val includeImage = imageBase64 != null && isModelMultimodal(model ?: activeModel)
                val userMsg = JsonObject().apply {
                    addProperty("role", "user")
                    add("content", buildMessageContent(userContent, imageBase64, includeImage))
                }

                val requestBody = JsonObject().apply {
                    addProperty("model", model ?: activeModel)
                    add("messages", JsonArray().apply {
                        add(systemMsg)
                        add(userMsg)
                    })
                    addProperty("temperature", AppConfigProvider.current.summaries.temperature)
                    addProperty("max_tokens", AppConfigProvider.current.summaries.maxTokens)
                    add("response_format", JsonObject().apply {
                        addProperty("type", "json_object")
                    })
                    addReasoningParameter(this, null, forSearchQuery = false)
                }

                Log.debug(TAG, "Summary generation request", correlationId = null)

                val content = executeStreamingRequest(requestBody, coroutineContext[Job])
                if (content == null) {
                    Log.warning(TAG, "Failed to generate summary")
                    return@withContext Summary(question = userQuestion, points = emptyList())
                }

                val cleanContent = content.trim()
                    .removePrefix("```json\n")
                    .removePrefix("```json")
                    .removePrefix("```\n")
                    .removePrefix("```")
                    .removeSuffix("\n```")
                    .removeSuffix("```")
                    .trim()
                    .let { if (it.startsWith("\"") && it.endsWith("\"")) it.removeSurrounding("\"") else it }

                try {
                    val parsed = try {
                        gson.fromJson(cleanContent, JsonObject::class.java)
                    } catch (_: Exception) {
                        try {
                            val array = gson.fromJson(cleanContent, JsonArray::class.java)
                            JsonObject().apply { add("points", array) }
                        } catch (_: Exception) {
                            val text = try {
                                gson.fromJson(cleanContent, String::class.java)
                            } catch (_: Exception) {
                                cleanContent.takeIf { it.isNotBlank() }
                            }
                            if (text != null && text.isNotBlank()) {
                                JsonObject().apply {
                                    add("points", JsonArray().apply {
                                        add(JsonObject().apply {
                                            addProperty("text", text)
                                            addProperty("key", false)
                                        })
                                    })
                                }
                            } else {
                                null
                            }
                        }
                    }
                    val pointsArray = parsed?.getAsJsonArray("points") ?: throw Exception("Missing points array")
                    val points = pointsArray.mapNotNull { elem ->
                        if (elem.isJsonObject) {
                            val obj = elem.asJsonObject
                            val text = obj.get("text")?.asString
                            if (text.isNullOrBlank()) return@mapNotNull null
                            SummaryPoint(text = text, key = obj.get("key")?.asBoolean ?: false)
                        } else if (elem.isJsonPrimitive) {
                            val text = elem.asString
                            if (text.isBlank()) return@mapNotNull null
                            SummaryPoint(text = text, key = false)
                        } else {
                            null
                        }
                    }
                    val sanitized = AppConfigProvider.current.summaries.sanitizeSummaryPoints(points)
                    val tags = parseTags(parsed, AppConfigProvider.current.summaries.maxSessionTags)
                    Log.debug(TAG, "Summary generated",
                        "Question: ${userQuestion.take(200)}\nPoints: ${sanitized.size}\n" +
                        sanitized.joinToString("\n") { "${if (it.key) "[KEY] " else ""}${it.text}" })
                    return@withContext Summary(question = userQuestion, points = sanitized, tags = tags)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.warning(TAG, "Failed to parse summary JSON", e.message)
                    return@withContext Summary(question = userQuestion, points = emptyList())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.error(TAG, "Failed to generate summary", e.message)
                Summary(question = userQuestion, points = emptyList())
            }
        }
    }

    override suspend fun compressSummaries(summariesToCompress: List<Summary>, model: String?): Summary {
        return withContext(Dispatchers.IO) {
            try {
                val keyPoints = mutableListOf<SummaryPoint>()
                val formattedParts = mutableListOf<String>()

                for (s in summariesToCompress) {
                    val keys = s.points.filter { it.key }
                    val nonKeys = s.points.filter { !it.key }
                    keyPoints.addAll(keys)

                    formattedParts.add("- ${s.question}")
                    if (nonKeys.isNotEmpty()) {
                        for (p in nonKeys) {
                            formattedParts.add("  + ${p.text}")
                        }
                    } else {
                        formattedParts.add("  (key points retained separately)")
                    }
                }

                val summariesText = formattedParts.joinToString("\n")
                val prompt = AppConfigProvider.current.prompts.compressSummaries.format(AppConfigProvider.current.summaries.minPoints, AppConfigProvider.current.summaries.maxPoints, summariesText)

                val systemMsg = JsonObject().apply {
                    addProperty("role", "system")
                    addProperty("content", prompt + "\n\nYour response must fit within ${AppConfigProvider.current.summaries.maxTokens} tokens maximum.")
                }

                val requestBody = JsonObject().apply {
                    addProperty("model", model ?: activeModel)
                    add("messages", JsonArray().apply {
                        add(systemMsg)
                    })
                    addProperty("temperature", AppConfigProvider.current.summaries.temperature)
                    addProperty("max_tokens", AppConfigProvider.current.summaries.maxTokens)
                    add("response_format", JsonObject().apply {
                        addProperty("type", "json_object")
                    })
                    addReasoningParameter(this, null, forSearchQuery = false)
                }

                Log.debug(TAG, "Summary compression request", "Compressing ${summariesToCompress.size} summaries")

                val content = executeStreamingRequest(requestBody, coroutineContext[Job])
                if (content == null) {
                    Log.warning(TAG, "Failed to compress summaries")
                    return@withContext Summary(question = "Earlier conversation", points = keyPoints)
                }

                val cleanContent = content.trim()
                    .removePrefix("```json\n")
                    .removePrefix("```json")
                    .removePrefix("```\n")
                    .removePrefix("```")
                    .removeSuffix("\n```")
                    .removeSuffix("```")
                    .trim()
                    .let { if (it.startsWith("\"") && it.endsWith("\"")) it.removeSurrounding("\"") else it }

                try {
                    val parsed = try {
                        gson.fromJson(cleanContent, JsonObject::class.java)
                    } catch (_: Exception) {
                        try {
                            val array = gson.fromJson(cleanContent, JsonArray::class.java)
                            JsonObject().apply { add("points", array) }
                        } catch (_: Exception) {
                            val text = try {
                                gson.fromJson(cleanContent, String::class.java)
                            } catch (_: Exception) {
                                cleanContent.takeIf { it.isNotBlank() }
                            }
                            if (text != null && text.isNotBlank()) {
                                JsonObject().apply {
                                    add("points", JsonArray().apply {
                                        add(JsonObject().apply {
                                            addProperty("text", text)
                                            addProperty("key", false)
                                        })
                                    })
                                }
                            } else {
                                null
                            }
                        }
                    }
                    val pointsArray = parsed?.getAsJsonArray("points") ?: throw Exception("Missing points array")
                    val llmPoints = pointsArray.mapNotNull { elem ->
                        if (elem.isJsonObject) {
                            val obj = elem.asJsonObject
                            val text = obj.get("text")?.asString
                            if (text.isNullOrBlank()) return@mapNotNull null
                            SummaryPoint(text = text, key = false)
                        } else if (elem.isJsonPrimitive) {
                            val text = elem.asString
                            if (text.isBlank()) return@mapNotNull null
                            SummaryPoint(text = text, key = false)
                        } else {
                            null
                        }
                    }
                    val combined = llmPoints + keyPoints
                    val sanitized = AppConfigProvider.current.summaries.sanitizeSummaryPoints(combined)
                    Log.debug(TAG, "Summary compression completed",
                        "LLM points: ${llmPoints.size}, Key points retained: ${keyPoints.size}, Combined: ${combined.size}")
                    return@withContext Summary(question = "Earlier conversation", points = sanitized)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.warning(TAG, "Failed to parse compressed summary JSON", e.message)
                    return@withContext Summary(question = "Earlier conversation", points = keyPoints)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.error(TAG, "Failed to compress summaries", e.message)
                Summary(question = "Earlier conversation", points = emptyList())
            }
        }
    }

    private fun Role.toApiRole(): String {
        return when (this) {
            Role.USER -> "user"
            Role.ASSISTANT -> "assistant"
            Role.SYSTEM -> "system"
            Role.TOOL -> "tool"
        }
    }

    private fun buildMessageContent(text: String, imageBase64: String?, includeImage: Boolean = true): JsonElement {
        if (!includeImage || imageBase64 == null) {
            return JsonPrimitive(text)
        }
        val contentArray = JsonArray()
        contentArray.add(JsonObject().apply {
            addProperty("type", "text")
            addProperty("text", text)
        })
        contentArray.add(JsonObject().apply {
            addProperty("type", "image_url")
            add("image_url", JsonObject().apply { addProperty("url", imageBase64) })
        })
        return contentArray
    }

    private fun parseTags(parsed: JsonObject?, maxTags: Int): List<String> {
        if (parsed == null) return emptyList()
        val tagsArray = parsed.get("tags")
        if (tagsArray == null || !tagsArray.isJsonArray) return emptyList()
        val tags = tagsArray.asJsonArray.mapNotNull { elem ->
            if (elem.isJsonPrimitive && elem.asJsonPrimitive.isString) {
                elem.asString.takeIf { it.isNotBlank() }
            } else {
                null
            }
        }
        return SessionTags.normalize(tags).take(maxTags)
    }
}
