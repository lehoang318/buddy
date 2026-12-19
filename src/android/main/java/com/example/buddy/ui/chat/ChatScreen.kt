package com.example.buddy.ui.chat

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import com.example.buddy.LocalLlmClient
import com.example.buddy.LocalUrlFetcher
import com.example.buddy.LocalWebSearch
import com.example.buddy.data.Role
import com.example.buddy.data.SessionImageStore
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(
    onNavigateToProviders: () -> Unit,
    onNavigateToParameters: () -> Unit = {},
    onNavigateToEvents: () -> Unit = {},
    onNavigateToAbout: () -> Unit = {},
    onNavigateToHistory: () -> Unit = {}
) {
    val llmClient = LocalLlmClient.current
    val webSearch = LocalWebSearch.current
    val urlFetcher = LocalUrlFetcher.current
    val vm: ChatViewModel = viewModel(
        factory = ChatViewModelFactory(
            LocalContext.current.applicationContext as android.app.Application
        )
    )

    LaunchedEffect(llmClient, webSearch, urlFetcher) {
        vm.updateClient(llmClient, webSearch, urlFetcher)
    }
    val state by vm.uiState.collectAsState()
    val listState = rememberLazyListState()
    val keyboard = LocalSoftwareKeyboardController.current

    val userMessageIndices by remember(state.messages) {
        derivedStateOf {
            state.messages.mapIndexedNotNull { index, msg ->
                if (msg.role == Role.USER) index + 1 else null
            }
        }
    }

    val isScrollable by remember {
        derivedStateOf {
            listState.canScrollForward || listState.canScrollBackward
        }
    }

    val scope = rememberCoroutineScope()

    LaunchedEffect(state.scrollToLastPair, state.messages) {
        if (!state.scrollToLastPair) return@LaunchedEffect
        val lastUserIndex = state.messages.indexOfLast { it.role == Role.USER }
        if (lastUserIndex >= 0) {
            listState.scrollToItem(lastUserIndex + 1)
        }
        vm.onScrolledToLastPair()
    }

    val haptics = LocalHapticFeedback.current
    var pendingDeleteTurnId by rememberSaveable { mutableStateOf<String?>(null) }
    val canDeleteMessages = !state.isLoading && !state.isStreaming &&
        !state.isAttachmentProcessing && state.pendingQuestion == null

    val context = LocalContext.current
    val imageStore = remember { SessionImageStore(context.applicationContext) }
    val attachmentPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        vm.onExternalActivityReturned()
        if (uri != null) {
            val mimeType = context.contentResolver.getType(uri)
            if (mimeType?.startsWith("image/") == true) {
                vm.onImageUri(uri)
            } else {
                vm.onFilePicked(uri)
            }
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        vm.onExternalActivityReturned()
        vm.onCameraResult(success)
    }

    val onTakePhoto = remember(vm) {
        {
            vm.onExternalActivityLaunched()
            val uri = vm.startCameraCapture()
            if (uri == null) {
                vm.onCameraLaunchFailed()
            } else {
                try {
                    takePictureLauncher.launch(uri)
                } catch (e: Exception) {
                    vm.onCameraLaunchFailed()
                }
            }
        }
    }

    val imageFileFor: (String) -> File? = remember(state.sessionId, imageStore) {
        val sessionId = state.sessionId
        { ref -> sessionId?.let { imageStore.fileFor(it, ref) } }
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            BuddyChatTopBar(
                selectedModel = state.selectedModel,
                availableModels = state.availableModels,
                isOffline = state.isOffline,
                agenticMode = state.agenticMode,
                onModelSelect = vm::selectModel,
                onToggleAgentic = vm::toggleAgenticMode,
                onProviders = onNavigateToProviders,
                onParameters = onNavigateToParameters,
                onEvents = onNavigateToEvents,
                onAbout = onNavigateToAbout,
                onHistory = onNavigateToHistory,
                onClearChat = vm::startNewChat
            )
        },
        bottomBar = {
            InputBar(
                text = state.inputText,
                pendingImage = state.pendingImageBase64,
                pendingFile = state.pendingFileUri,
                pendingFileName = state.pendingFileName,
                attachmentError = state.attachmentError,
                isAttachmentProcessing = state.isAttachmentProcessing,
                isOffline = state.isOffline,
                isProcessing = state.isLoading || state.isStreaming || state.urlFetchInProgress,
                isCancelling = state.isCancelling,
                answeringQuestion = state.pendingQuestion != null,
                reasoningEffort = state.generationConfig.reasoningEffort,
                onToggleReasoning = vm::toggleReasoningEffort,
                webSearchEnabled = state.webSearchEnabled,
                webSearchAvailable = webSearch != null,
                onToggleWebSearch = vm::toggleWebSearch,
                onTextChange = vm::onInputChange,
                onClearImage = vm::onClearImage,
                onClearFile = vm::onClearFile,
                onPickAttachment = {
                    vm.onExternalActivityLaunched()
                    runCatching {
                        attachmentPickerLauncher.launch(
                            arrayOf("image/*", "text/*", "application/json", "application/xml", "text/plain", "text/markdown", "text/html")
                        )
                    }.onFailure {
                        vm.onExternalActivityReturned()
                    }
                },
                onTakePhoto = onTakePhoto,
                onSend = {
                    keyboard?.hide()
                    vm.sendMessage()
                },
                onCancel = { vm.cancelRequest() },
                showPairNavigation = isScrollable && userMessageIndices.isNotEmpty(),
                canGoBack = userMessageIndices.firstOrNull()?.let { it < listState.firstVisibleItemIndex } ?: false,
                canGoForward = listState.canScrollForward &&
                    (userMessageIndices.lastOrNull()?.let { it > listState.firstVisibleItemIndex } ?: false),
                onGoBack = {
                    val topIdx = listState.firstVisibleItemIndex
                    val pos = userMessageIndices.indexOfFirst { it >= topIdx }.let { if (it >= 0) it else userMessageIndices.lastIndex }
                    if (pos > 0) {
                        scope.launch { listState.animateScrollToItem(userMessageIndices[pos - 1]) }
                    } else if (userMessageIndices.isNotEmpty() && userMessageIndices[0] < topIdx) {
                        scope.launch { listState.animateScrollToItem(userMessageIndices[0]) }
                    }
                },
                onGoForward = {
                    val topIdx = listState.firstVisibleItemIndex
                    val pos = userMessageIndices.indexOfLast { it <= topIdx }
                    if (pos >= 0 && pos < userMessageIndices.lastIndex) {
                        scope.launch { listState.animateScrollToItem(userMessageIndices[pos + 1]) }
                    } else if (pos < 0 && userMessageIndices.isNotEmpty()) {
                        scope.launch { listState.animateScrollToItem(userMessageIndices.first()) }
                    }
                },
                onGoFirst = {
                    userMessageIndices.firstOrNull()?.let { first ->
                        scope.launch { listState.animateScrollToItem(first) }
                    }
                },
                onGoLast = {
                    userMessageIndices.lastOrNull()?.let { last ->
                        scope.launch { listState.animateScrollToItem(last) }
                    }
                }
            )
        }
    ) { padding ->
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp)
        ) {
            val imagePreviewMaxHeight = maxHeight * 0.4f
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 12.dp)
            ) {
                item {
                    DayLabel("Today")
                }
                items(state.messages, key = { it.id }) { msg ->
                    val isAsking = msg.role == Role.ASSISTANT && state.pendingQuestion?.messageId == msg.id
                    val turnId = msg.turnId
                    MessageRow(
                        message = msg,
                        pendingOptions = if (isAsking) state.pendingQuestion?.options.orEmpty() else emptyList(),
                        onAnswerOption = { option ->
                            keyboard?.hide()
                            vm.answerQuestion(option)
                        },
                        onSkipAnswer = {
                            keyboard?.hide()
                            vm.skipPendingQuestion()
                        },
                        imagePreviewMaxHeight = imagePreviewMaxHeight,
                        imageFileFor = imageFileFor,
                        onDeleteRequest = if (canDeleteMessages && turnId != null) {
                            {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                pendingDeleteTurnId = turnId
                            }
                        } else null
                    )
                }
                if (state.isLoading) {
                    item { TypingIndicator() }
                }
                state.urlFetchWarnings.forEach { warning ->
                    item {
                        UrlFetchWarningPill(warning = warning)
                    }
                }
                state.webSearchError?.let { error ->
                    item {
                        WebSearchErrorPill(error = error)
                    }
                }
                if (state.webSearchCancelled) {
                    item {
                        WebSearchCancelledPill()
                    }
                }
            }
        }
    }

    val deleteTurnId = pendingDeleteTurnId
    if (deleteTurnId != null) {
        AlertDialog(
            onDismissRequest = { pendingDeleteTurnId = null },
            title = { Text("Remove exchange?", color = MaterialTheme.colorScheme.onSurface) },
            text = {
                Text(
                    "Remove this question and response from the chat? Its summary will also be removed from the context used for future replies.",
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteTurnId = null
                        vm.deleteTurn(deleteTurnId)
                    }
                ) {
                    Text("Remove", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteTurnId = null }) {
                    Text("Cancel", color = MaterialTheme.colorScheme.onSurface)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurface
        )
    }
}
