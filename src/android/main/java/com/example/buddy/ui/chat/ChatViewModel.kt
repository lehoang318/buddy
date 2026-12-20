package com.example.buddy.ui.chat

import android.app.Application
import android.net.Uri
import android.util.Base64
import androidx.core.content.FileProvider
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import com.example.buddy.data.EventLog
import com.example.buddy.data.SessionImageStore
import com.example.buddy.agent.ASK_USER_SKIP_ANSWER
import com.example.buddy.chat.ConversationEngine
import com.example.buddy.chat.ConversationEvent
import com.example.buddy.chat.ChatSessionManager
import com.example.buddy.chat.TextAttachment
import com.example.buddy.chat.TextAttachmentRules
import com.example.buddy.chat.ConversationMessage
import com.example.buddy.data.Role
import com.example.buddy.data.LlmSettings
import com.example.buddy.data.SavedSession
import com.example.buddy.data.SessionMessage
import com.example.buddy.data.SessionRepository
import com.example.buddy.data.SettingsRepository
import com.example.buddy.data.Summary
import com.example.buddy.data.TurnEvent
import com.example.buddy.data.TurnEventKind
import com.example.buddy.data.appendThoughtsEvent
import com.example.buddy.data.assignTurnIds
import com.example.buddy.data.linkSummariesToTurns
import com.example.buddy.data.reconstructTurnEvents
import com.example.buddy.fetch.UrlFetcher
import com.example.buddy.llm.LlmClient
import com.example.buddy.llm.LlmGenerationConfig
import com.example.buddy.llm.LlmModel
import com.example.buddy.llm.ReasoningEffort
import com.example.buddy.logging.Log
import com.example.buddy.search.WebSearch
import com.example.buddy.service.BuddyForegroundService
import com.example.buddy.service.ServiceHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import com.example.buddy.config.AppConfigProvider
import com.example.buddy.data.ChatMessage as UiChatMessage

private const val TAG = "Chat"
private const val KEY_PENDING_CAPTURE = "pending_camera_capture"

data class PendingQuestion(
    val question: String,
    val options: List<String>,
    val messageId: String
)

data class ChatUiState(
    val messages: List<UiChatMessage> = emptyList(),
    val inputText: String = "",
    val isLoading: Boolean = false,
    val webSearchEnabled: Boolean = true,
    val pendingImageBase64: String? = null,
    val pendingFileUri: Uri? = null,
    val pendingFileName: String? = null,
    val isAttachmentProcessing: Boolean = false,
    val agenticMode: Boolean = false,
    val availableModels: List<LlmModel> = emptyList(),
    val selectedModel: String = "",
    val isOffline: Boolean = false,
    val generationConfig: LlmGenerationConfig = LlmGenerationConfig(reasoningEffort = ReasoningEffort.HIGH),
    val webSearchError: String? = null,
    val webSearchCancelled: Boolean = false,
    val attachmentError: String? = null,
    val urlFetchInProgress: Boolean = false,
    val urlFetchWarnings: List<String> = emptyList(),
    val isStreaming: Boolean = false,
    val isCancelling: Boolean = false,
    val pendingQuestion: PendingQuestion? = null,
    val summaries: List<Summary> = emptyList(),
    val sessionId: String? = null,
    val scrollToLastPair: Boolean = false
)

class ChatViewModel(
    private val application: Application,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private var llmClient: LlmClient? = null

    private val sessionManager = ChatSessionManager(SessionRepository(application))
    private val sessionImageStore = SessionImageStore(application)
    private val settingsRepository = SettingsRepository(application)
    private val saveMutex = Mutex()
    private var attachmentJob: Job? = null
    private var attachmentGeneration = 0
    private var externalActivityInProgress = false
    private var startupResumeCompleted = false

    private val _uiState = MutableStateFlow(ChatUiState())
    val uiState: StateFlow<ChatUiState> = _uiState

    fun needsStartupResume(): Boolean = !startupResumeCompleted

    fun markStartupResumeCompleted() {
        startupResumeCompleted = true
    }

    private val conversationEngine = ConversationEngine()
    private var currentJob: Job? = null

    fun updateClient(client: LlmClient?, web: WebSearch?, fetcher: UrlFetcher?) {
        val clientChanged = llmClient !== client
        llmClient = client
        conversationEngine.updateDependencies(client, web, fetcher)
        val isOffline = client == null
        if (clientChanged && client != null) {
            client.activeModel = client.defaultModel
        }
        _uiState.update { state ->
            val messages = if (state.messages.isEmpty() && client != null) {
                listOf(
                    UiChatMessage(
                        role = Role.ASSISTANT,
                        content = "Hey! I'm Buddy. I can answer questions, write code, analyze images, and search the web. What can I help you with?",
                        isComplete = true
                    )
                )
            } else {
                state.messages
            }
            val model = when {
                client != null -> client.activeModel
                else -> ""
            }
            state.copy(
                messages = messages,
                selectedModel = model,
                isOffline = isOffline
            )
        }
        if (client != null) {
            loadAvailableModels()
        }
    }

    fun toggleReasoningEffort() {
        val state = _uiState.value
        val current = state.generationConfig.reasoningEffort
        val next = llmClient?.toggleReasoning(current, state.webSearchEnabled, state.agenticMode)
            ?: ReasoningEffort.HIGH
        _uiState.update {
            it.copy(generationConfig = it.generationConfig.copy(reasoningEffort = next))
        }
    }

    fun updateSettings(settings: LlmSettings) {
        conversationEngine.agenticMode = settings.agenticMode
        _uiState.update {
            it.copy(
                agenticMode = settings.agenticMode,
                generationConfig = LlmGenerationConfig(
                    temperature = settings.temperature.takeIf { v -> v > 0f },
                    topP = settings.topP.takeIf { v -> v > 0f },
                    topK = settings.topK.takeIf { v -> v > 0 },
                    maxTokens = settings.maxTokens.takeIf { v -> v > 0 },
                    reasoningEffort = it.generationConfig.reasoningEffort,
                    systemMessage = settings.systemMessage.takeIf { v -> v.isNotBlank() }
                )
            )
        }
    }

    fun toggleAgenticMode() {
        val next = !_uiState.value.agenticMode
        conversationEngine.agenticMode = next
        _uiState.update {
            val effort = if (!next && it.generationConfig.reasoningEffort == ReasoningEffort.DEEP) {
                ReasoningEffort.HIGH
            } else {
                it.generationConfig.reasoningEffort
            }
            it.copy(
                agenticMode = next,
                generationConfig = it.generationConfig.copy(reasoningEffort = effort)
            )
        }
        viewModelScope.launch { settingsRepository.updateAll(agenticMode = next) }
    }

    fun clearChat() {
        attachmentGeneration++
        attachmentJob?.cancel()
        attachmentJob = null
        conversationEngine.clear()
        _uiState.update { state ->
            val greeting = if (llmClient != null) {
                listOf(
                    UiChatMessage(
                        role = Role.ASSISTANT,
                        content = "Hey! I'm Buddy. I can answer questions, write code, analyze images, and search the web. What can I help you with?",
                        isComplete = true
                    )
                )
            } else {
                emptyList()
            }
            state.copy(
                messages = greeting,
                inputText = "",
                pendingImageBase64 = null,
                pendingFileUri = null,
                pendingFileName = null,
                isAttachmentProcessing = false,
                webSearchError = null,
                webSearchCancelled = false,
                attachmentError = null,
                urlFetchWarnings = emptyList(),
                isLoading = false,
                isStreaming = false,
                urlFetchInProgress = false,
                summaries = emptyList(),
                sessionId = null,
                scrollToLastPair = false
            )
        }
    }

    fun onScrolledToLastPair() {
        _uiState.update { it.copy(scrollToLastPair = false) }
    }

    private fun toSessionMessages(state: ChatUiState): List<SessionMessage> =
        state.messages.map { it.toSessionMessage() }

    private fun UiChatMessage.toSessionMessage(): SessionMessage =
        SessionMessage(
            role = role,
            content = content,
            imageBase64 = imageBase64,
            imageRef = imageRef,
            attachedFileName = attachedFileName,
            attachedFileText = attachedFileText,
            webSearchUsed = webSearchUsed,
            webSearchSkipped = webSearchSkipped,
            webSearchQueries = webSearchQueries,
            turnEvents = turnEvents,
            questionAsked = questionAsked,
            questionAnswer = questionAnswer,
            timestamp = timestamp,
            turnId = turnId
        )

    private suspend fun saveCurrentSession(allowEmpty: Boolean = false, deleteIfEmpty: Boolean = false) {
        saveMutex.withLock {
            if (deleteIfEmpty && _uiState.value.messages.none { it.role == Role.USER }) {
                deleteActiveSessionLocked()
                return
            }
            saveCurrentSessionLocked(allowEmpty)
        }
    }

    private suspend fun saveCurrentSessionLocked(allowEmpty: Boolean = false) {
        val state = _uiState.value
        val evicted = sessionManager.save(toSessionMessages(state), state.summaries, allowEmpty) { session ->
            session.copy(raw = sessionImageStore.detach(session.id, session.raw))
        }
        if (evicted.isNotEmpty()) sessionImageStore.delete(evicted)
    }

    private suspend fun deleteActiveSessionLocked() {
        val id = sessionManager.deleteActive() ?: return
        sessionImageStore.delete(setOf(id))
        _uiState.update { it.copy(sessionId = null, summaries = emptyList()) }
        EventLog.info(TAG, "Empty session removed", "sessionId=$id")
    }

    fun startNewChat() {
        viewModelScope.launch {
            currentJob?.cancelAndJoin()
            saveCurrentSession(deleteIfEmpty = true)
            sessionManager.reset()
            clearChat()
        }
    }

    fun resumeSession(session: SavedSession) {
        viewModelScope.launch {
            currentJob?.cancelAndJoin()
            if (session.id != sessionManager.activeSessionId) {
                saveCurrentSession(deleteIfEmpty = true)
            }
            val keepTrailing = AppConfigProvider.current.summaries.maxQaPairs * 2 + 2
            withRestoredSession(sessionImageStore.prepareForResume(session, keepTrailing))
        }
    }

    fun onAppStopped() {
        if (externalActivityInProgress) return
        viewModelScope.launch {
            saveMutex.withLock {
                if (_uiState.value.messages.none { it.role == Role.USER }) deleteActiveSessionLocked()
            }
        }
    }

    fun onAppResumed() {
        externalActivityInProgress = false
    }

    fun onExternalActivityLaunched() {
        externalActivityInProgress = true
    }

    fun onExternalActivityReturned() {
        externalActivityInProgress = false
    }

    fun deleteTurn(turnId: String) {
        if (turnId.isBlank()) return
        val state = _uiState.value
        if (state.isLoading || state.isStreaming || state.isAttachmentProcessing || state.pendingQuestion != null) return
        val removed = state.messages.filter { it.turnId == turnId }
        if (removed.none { it.role == Role.USER }) return
        val remaining = state.messages.filterNot { it.turnId == turnId }
        val summaries = conversationEngine.removeTurn(turnId)
        _uiState.update {
            it.copy(
                messages = remaining,
                summaries = summaries,
                webSearchError = null,
                webSearchCancelled = false,
                urlFetchWarnings = emptyList()
            )
        }
        sessionManager.markDirty()
        EventLog.info(TAG, "Exchange removed", "turnId=$turnId, messages=${removed.size}")
        viewModelScope.launch {
            saveMutex.withLock {
                sessionManager.activeSessionId?.let { sessionId ->
                    sessionImageStore.deleteRemovedImages(
                        sessionId,
                        removed.map { it.toSessionMessage() },
                        remaining.map { it.toSessionMessage() }
                    )
                }
                saveCurrentSessionLocked(allowEmpty = true)
            }
        }
    }

    private fun withRestoredSession(session: SavedSession) {
        val migrated = migrateLegacyQuestionAnswers(session.raw)
        val restored = assignTurnIds(migrated)
        val linkedSummaries = linkSummariesToTurns(restored, session.summaries)
        val raw = restored.map { m ->
            UiChatMessage(
                role = m.role,
                content = m.content,
                imageBase64 = m.imageBase64,
                imageRef = m.imageRef,
                attachedFileName = m.attachedFileName,
                attachedFileText = m.attachedFileText,
                webSearchUsed = m.webSearchUsed,
                webSearchSkipped = m.webSearchSkipped,
                webSearchQueries = m.webSearchQueries,
                turnEvents = m.turnEvents.ifEmpty {
                    reconstructTurnEvents(m.webSearchUsed, m.webSearchSkipped, m.webSearchQueries, m.questionAsked, m.questionAnswer)
                },
                questionAsked = m.questionAsked,
                questionAnswer = m.questionAnswer,
                timestamp = m.timestamp,
                isStreaming = false,
                isComplete = true,
                turnId = m.turnId
            )
        }
        val engineHistory = buildList {
            restored.forEach { m ->
                if (m.role == Role.ASSISTANT && !m.questionAsked.isNullOrBlank() && !m.questionAnswer.isNullOrBlank()) {
                    add(ConversationMessage(Role.USER, m.questionAnswer, turnId = m.turnId))
                }
                add(
                    ConversationMessage(
                        role = m.role,
                        content = m.content,
                        imageBase64 = m.imageBase64,
                        attachment = m.attachedFileText?.let { TextAttachment(m.attachedFileName ?: "attachment", it) },
                        questionAsked = m.questionAsked,
                        turnId = m.turnId
                    )
                )
            }
        }
        conversationEngine.restore(engineHistory, linkedSummaries)
        _uiState.update { state ->
            state.copy(
                messages = raw,
                inputText = "",
                pendingImageBase64 = null,
                pendingFileUri = null,
                pendingFileName = null,
                isAttachmentProcessing = false,
                webSearchError = null,
                webSearchCancelled = false,
                attachmentError = null,
                urlFetchWarnings = emptyList(),
                isLoading = false,
                isStreaming = false,
                urlFetchInProgress = false,
                pendingQuestion = null,
                summaries = linkedSummaries,
                scrollToLastPair = true,
                sessionId = session.id
            )
        }
        sessionManager.bind(session)
    }

    private fun migrateLegacyQuestionAnswers(messages: List<SessionMessage>): List<SessionMessage> {
        val result = mutableListOf<SessionMessage>()
        var index = 0
        while (index < messages.size) {
            val message = messages[index]
            val next = messages.getOrNull(index + 1)
            if (message.role == Role.ASSISTANT &&
                !message.questionAsked.isNullOrBlank() &&
                message.questionAnswer == null &&
                next?.role == Role.USER
            ) {
                val answer = if (next.content == "(skipped)") ASK_USER_SKIP_ANSWER else next.content
                result += message.copy(questionAnswer = answer)
                index += 2
            } else {
                result += message
                index++
            }
        }
        return result
    }

    private fun loadAvailableModels() {
        val client = llmClient ?: return
        viewModelScope.launch {
            val models = client.getModels()
            _uiState.update {
                it.copy(
                    availableModels = models.ifEmpty { it.availableModels },
                    selectedModel = if (models.isEmpty()) {
                        it.selectedModel
                    } else {
                        it.selectedModel.takeIf { s -> models.any { m -> m.id == s } }
                            ?: llmClient?.activeModel?.takeIf { m -> models.any { mod -> mod.id == m } }
                            ?: models.firstOrNull()?.id ?: it.selectedModel
                    }
                )
            }
        }
    }

    fun selectModel(modelId: String) {
        llmClient?.activeModel = modelId
        _uiState.update { it.copy(selectedModel = modelId) }
    }

    fun onInputChange(text: String) {
        _uiState.update { it.copy(inputText = text) }
    }

    fun onImageUri(uri: Uri?) {
        if (uri == null) return
        processAttachment {
            withContext(Dispatchers.IO) { ImageProcessor.fromUri(application.contentResolver, uri) }
        }
    }

    fun startCameraCapture(): Uri? {
        return try {
            discardPendingCapture()
            val file = File(application.cacheDir, "buddy_camera_${java.util.UUID.randomUUID()}.jpg")
            val uri = FileProvider.getUriForFile(
                application,
                "${application.packageName}.fileprovider",
                file
            )
            savedStateHandle[KEY_PENDING_CAPTURE] = file.absolutePath
            uri
        } catch (e: Exception) {
            Log.error(TAG, "Failed to create camera capture target", e.message)
            null
        }
    }

    fun onCameraLaunchFailed() {
        externalActivityInProgress = false
        discardPendingCapture()
        _uiState.update { it.copy(attachmentError = "Could not open camera") }
    }

    fun onCameraResult(success: Boolean) {
        val path = savedStateHandle.get<String>(KEY_PENDING_CAPTURE)
        savedStateHandle.remove<String>(KEY_PENDING_CAPTURE)
        if (path == null) return
        val file = File(path)
        if (!success) {
            file.delete()
            return
        }
        if (!file.exists() || file.length() == 0L) {
            file.delete()
            _uiState.update { it.copy(attachmentError = "Could not process image") }
            return
        }
        processAttachment {
            try {
                withContext(Dispatchers.IO) { ImageProcessor.fromFile(file) }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            }
        }
    }

    private fun discardPendingCapture() {
        savedStateHandle.get<String>(KEY_PENDING_CAPTURE)?.let { path ->
            runCatching { File(path).delete() }
        }
        savedStateHandle.remove<String>(KEY_PENDING_CAPTURE)
    }

    private fun processAttachment(decode: suspend () -> String?) {
        val generation = ++attachmentGeneration
        attachmentJob?.cancel()
        _uiState.update { it.copy(attachmentError = null, isAttachmentProcessing = true) }
        attachmentJob = viewModelScope.launch {
            val base64 = decode()
            if (generation != attachmentGeneration) return@launch
            _uiState.update { state ->
                if (base64 == null) {
                    state.copy(pendingImageBase64 = null, isAttachmentProcessing = false, attachmentError = "Could not process image")
                } else {
                    state.copy(
                        pendingImageBase64 = base64,
                        pendingFileUri = null,
                        pendingFileName = null,
                        isAttachmentProcessing = false,
                        attachmentError = null
                    )
                }
            }
        }
    }

    fun onClearImage() {
        attachmentGeneration++
        attachmentJob?.cancel()
        attachmentJob = null
        _uiState.update { it.copy(pendingImageBase64 = null, isAttachmentProcessing = false, attachmentError = null) }
    }

    fun onFilePicked(uri: Uri?) {
        if (uri == null) {
            _uiState.update { it.copy(pendingFileUri = null, pendingFileName = null, attachmentError = null) }
            return
        }
        attachmentGeneration++
        attachmentJob?.cancel()
        attachmentJob = null
        val fileName = getFileName(uri)
        val fileSize = getFileSize(uri)
        TextAttachmentRules.validate(fileName, fileSize)?.let { error ->
            _uiState.update { it.copy(pendingFileUri = null, pendingFileName = null, attachmentError = error) }
            return
        }
        _uiState.update { it.copy(pendingFileUri = uri, pendingFileName = fileName, pendingImageBase64 = null, isAttachmentProcessing = false, attachmentError = null) }
    }

    fun onClearFile() {
        _uiState.update { it.copy(pendingFileUri = null, pendingFileName = null, attachmentError = null) }
    }

    fun toggleWebSearch() {
        _uiState.update {
            val enabled = !it.webSearchEnabled
            val effort = if (!enabled && it.generationConfig.reasoningEffort == ReasoningEffort.DEEP) {
                ReasoningEffort.HIGH
            } else {
                it.generationConfig.reasoningEffort
            }
            it.copy(
                webSearchEnabled = enabled,
                generationConfig = it.generationConfig.copy(reasoningEffort = effort)
            )
        }
    }

    fun cancelRequest() {
        val job = currentJob ?: return
        _uiState.update { it.copy(isCancelling = true) }
        job.cancel()
    }

    fun skipPendingQuestion() {
        if (_uiState.value.pendingQuestion == null) return
        submitAnswer("")
    }

    fun answerQuestion(answer: String) {
        if (_uiState.value.pendingQuestion == null) return
        submitAnswer(answer)
    }

    private fun submitAnswer(rawAnswer: String) {
        val answer = rawAnswer.trim()
        val accepted = conversationEngine.answerPendingQuestion(answer)
        if (!accepted) {
            _uiState.update { it.copy(pendingQuestion = null) }
            return
        }
        EventLog.info(TAG, "Clarification answered", "${answer.length} chars")
        val answerText = answer.ifEmpty { ASK_USER_SKIP_ANSWER }
        _uiState.update { current ->
            val pendingId = current.pendingQuestion?.messageId
            current.copy(
                inputText = "",
                pendingQuestion = null,
                messages = if (pendingId == null) current.messages
                else current.messages.map { message ->
                    if (message.id == pendingId) message.copy(
                        questionAnswer = answerText,
                        turnEvents = message.turnEvents + TurnEvent(TurnEventKind.ANSWER, text = answerText)
                    ) else message
                }
            )
        }
    }

    fun sendMessage() {
        val state = _uiState.value
        if (state.pendingQuestion != null) {
            submitAnswer(state.inputText)
            return
        }
        val text = state.inputText.trim()
        if (text.isBlank()) return
        if (state.isAttachmentProcessing) {
            _uiState.update { it.copy(attachmentError = "Please wait for the image to finish processing") }
            return
        }
        sessionManager.markDirty()

        val correlationId = java.util.UUID.randomUUID().toString()
        EventLog.info(TAG, "User input: ${text.length} chars", correlationId = correlationId)
        val savedImageBase64 = state.pendingImageBase64
        val savedFileUri = state.pendingFileUri
        val savedFileName = state.pendingFileName

        if (savedImageBase64 != null) {
            EventLog.info(TAG, "Image attached", "Size: ${savedImageBase64.length} chars", correlationId = correlationId)
        }
        if (savedFileUri != null) {
            EventLog.info(TAG, "File attached", "Name: $savedFileName", correlationId = correlationId)
        }

        _uiState.update { it.copy(
            webSearchError = null,
            webSearchCancelled = false,
            attachmentError = null
        )}

        var fileText: String? = null
        if (savedFileUri != null) {
            val result = readTextFile(savedFileUri, savedFileName ?: "unknown")
            if (result.isFailure) {
                _uiState.update { it.copy(attachmentError = result.exceptionOrNull()?.message ?: "Could not read file") }
                return
            }
            fileText = result.getOrNull()
        }

        val userMessageId = java.util.UUID.randomUUID().toString()
        _uiState.update { it.copy(
            inputText = "",
            pendingImageBase64 = null,
            pendingFileUri = null,
            pendingFileName = null,
            isAttachmentProcessing = false,
            messages = it.messages + UiChatMessage(
                id = userMessageId,
                role = Role.USER,
                content = text,
                imageBase64 = savedImageBase64,
                attachedFileUri = savedFileUri,
                attachedFileName = savedFileName,
                attachedFileText = fileText,
                turnId = correlationId
            ),
            isLoading = true
        )}

        currentJob = viewModelScope.launch {
            var assistantId: String? = null
            var plannedSearchQueries: List<String> = emptyList()
            try {
                saveCurrentSession()
                sessionManager.markDirty()
                conversationEngine.webSearchEnabled = state.webSearchEnabled
                val attachment = fileText?.let { TextAttachment(savedFileName ?: "unknown", it) }
                conversationEngine.send(
                    userText = text,
                    attachment = attachment,
                    imageBase64 = savedImageBase64,
                    generationConfig = state.generationConfig,
                    correlationId = correlationId
                ).collect { event ->
                    when (event) {
                        ConversationEvent.UrlFetchStarted -> {
                            _uiState.update { it.copy(urlFetchInProgress = true, urlFetchWarnings = emptyList()) }
                            ServiceHelper.onOperationStart(application)
                            BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.URL_FETCHING, "Fetching URL content...")
                        }
                        is ConversationEvent.UrlFetchFinished -> {
                            _uiState.update { it.copy(urlFetchInProgress = false, urlFetchWarnings = event.result.warnings) }
                            ServiceHelper.onOperationEnd(application)
                        }
                        is ConversationEvent.UserMessageAccepted -> Unit
                        ConversationEvent.SearchStarted -> {
                            ServiceHelper.onOperationStart(application)
                            BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.WEB_SEARCHING, "Searching the web...")
                        }
                        is ConversationEvent.SearchQueriesPlanned -> {
                            plannedSearchQueries = event.queries
                            assistantId?.let { id ->
                                _uiState.update { current ->
                                    current.copy(messages = current.messages.map { message ->
                                        if (message.id == id) message.copy(
                                            webSearchUsed = true,
                                            webSearchQueries = message.webSearchQueries + event.queries,
                                            turnEvents = message.turnEvents + TurnEvent(TurnEventKind.SEARCH, queries = event.queries),
                                            thoughtsStreaming = false
                                        ) else message
                                    })
                                }
                            }
                        }
                        is ConversationEvent.SearchFinished -> {
                            event.outcome.errorMessage?.let { error ->
                                val errorMsg = when {
                                    error.contains("401") || error.contains("403") -> "Invalid web search API key"
                                    error.contains("429") -> "Web search usage limit exceeded"
                                    else -> error
                                }
                                _uiState.update { it.copy(webSearchError = errorMsg) }
                            }
                            ServiceHelper.onOperationEnd(application)
                        }
                        ConversationEvent.ClarificationAnswered -> {
                            _uiState.update { it.copy(pendingQuestion = null) }
                            BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.LLM_STREAMING, "Generating response...")
                        }
                        is ConversationEvent.QuestionAsked -> {
                            _uiState.update { current ->
                                current.copy(
                                    messages = current.messages.map { message ->
                                        if (message.id == assistantId) message.copy(
                                            questionAsked = event.question,
                                            turnEvents = message.turnEvents + TurnEvent(TurnEventKind.QUESTION, text = event.question),
                                            thoughtsStreaming = false
                                        ) else message
                                    },
                                    pendingQuestion = PendingQuestion(event.question, event.options, messageId = assistantId.orEmpty())
                                )
                            }
                            BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.LLM_STREAMING, "Waiting for your answer...")
                        }
                        is ConversationEvent.AssistantStarted -> {
                            assistantId = event.id
                            val searchUsed = event.searchOutcome?.rawResults?.isNotEmpty() == true || plannedSearchQueries.isNotEmpty()
                            val searchSkipped = event.searchOutcome?.skipped == true
                            val searchQueries = plannedSearchQueries.ifEmpty { event.searchOutcome?.queries.orEmpty() }
                            _uiState.update {
                                it.copy(
                                    messages = it.messages + UiChatMessage(
                                        id = event.id,
                                        role = Role.ASSISTANT,
                                        content = "",
                                        isStreaming = true,
                                        webSearchUsed = searchUsed,
                                        webSearchSkipped = searchSkipped,
                                        webSearchQueries = searchQueries,
                                        turnEvents = when {
                                            searchUsed -> listOf(TurnEvent(TurnEventKind.SEARCH, queries = searchQueries))
                                            searchSkipped -> listOf(TurnEvent(TurnEventKind.SEARCH, skipped = true))
                                            else -> emptyList()
                                        },
                                        turnId = correlationId
                                    ),
                                    isLoading = false,
                                    isStreaming = true
                                )
                            }
                            ServiceHelper.onOperationStart(application)
                            BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.LLM_STREAMING, "Generating response...")
                        }
                        is ConversationEvent.Token -> _uiState.update { current ->
                            current.copy(messages = current.messages.map { message ->
                                if (message.id == assistantId) message.copy(content = message.content + event.text, thoughtsStreaming = false) else message
                            })
                        }
                        is ConversationEvent.ThoughtsDelta -> _uiState.update { current ->
                            current.copy(messages = current.messages.map { message ->
                                if (message.id == assistantId) message.copy(
                                    turnEvents = appendThoughtsEvent(message.turnEvents, event.text),
                                    thoughtsStreaming = true
                                ) else message
                            })
                        }
                        is ConversationEvent.AnswerReset -> _uiState.update { current ->
                            current.copy(messages = current.messages.map { message ->
                                if (message.id == assistantId) message.copy(
                                    content = "",
                                    turnEvents = appendThoughtsEvent(message.turnEvents, event.retractedText, separator = "\n\n"),
                                    thoughtsStreaming = true
                                ) else message
                            })
                        }
                        is ConversationEvent.Completed -> {
                            _uiState.update { current ->
                                current.copy(
                                    messages = current.messages.map { message ->
                                        if (message.id == assistantId) message.copy(isStreaming = false, isComplete = true, thoughtsStreaming = false) else message
                                    },
                                    isStreaming = false,
                                    pendingQuestion = null,
                                    summaries = event.summaries
                                )
                            }
                            ServiceHelper.onOperationEnd(application)
                        }
                        is ConversationEvent.Failed -> {
                            _uiState.update { current ->
                                current.copy(
                                    messages = if (assistantId == null) current.messages else current.messages.map { message ->
                                        if (message.id == assistantId) message.copy(content = "Error: ${event.error.message}", isStreaming = false, isComplete = true, thoughtsStreaming = false) else message
                                    },
                                    isLoading = false,
                                    isStreaming = false,
                                    pendingQuestion = null
                                )
                            }
                            ServiceHelper.onOperationEnd(application)
                        }
                    }
                }
                saveCurrentSession()
            } catch (e: CancellationException) {
                _uiState.update { current ->
                    current.copy(
                        messages = current.messages.map { message ->
                            if (message.id == assistantId) message.copy(isStreaming = false, isComplete = true, thoughtsStreaming = false) else message
                        },
                        isStreaming = false,
                        isCancelling = false,
                        pendingQuestion = null
                    )
                }
                _uiState.update { it.copy(webSearchCancelled = true) }
                ServiceHelper.onOperationEnd(application)
                withContext(NonCancellable) { saveCurrentSession() }
                throw e
            } finally {
                currentJob = null
                _uiState.update {
                    it.copy(
                        isCancelling = false,
                        isLoading = false,
                        isStreaming = false,
                        urlFetchInProgress = false,
                        pendingQuestion = null
                    )
                }
                BuddyForegroundService.updateStatus(BuddyForegroundService.OperationStatus.IDLE, "")
            }
        }
    }

    private fun readTextFile(uri: Uri, fileName: String): Result<String> {
        return try {
            val inputStream = application.contentResolver.openInputStream(uri) ?: return Result.failure(Exception("Could not open file"))
            val bytes = inputStream.readBytes()
            inputStream.close()
            TextAttachmentRules.fromBytes(fileName, bytes).map { it.text }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun getFileName(uri: Uri): String {
        val cursor = application.contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0) return it.getString(nameIndex)
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "unknown"
    }

    private fun getFileSize(uri: Uri): Long {
        val cursor = application.contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val sizeIndex = it.getColumnIndex(android.provider.OpenableColumns.SIZE)
                if (sizeIndex >= 0) return it.getLong(sizeIndex)
            }
        }
        return 0
    }

}

class ChatViewModelFactory(
    private val application: Application,
) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T {
        return ChatViewModel(application, extras.createSavedStateHandle()) as T
    }
}
