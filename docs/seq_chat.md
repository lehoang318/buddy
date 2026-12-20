# Buddy AI Assistant - Sequence Diagrams

## Chat Scenarios

The platform-independent `ConversationEngine` (`src/common`) owns turn processing: URL fetching, web search, message assembly, streaming, and summarization. `ChatViewModel` collects its `ConversationEvent` flow and renders it; the engine's `processingLock` mutex serializes turns.

Diagrams **1–11** describe the legacy (non-agentic) prompt-plan pipeline unless noted. Agentic mode (the app default) uses the ADK runner/tool loop; see the agentic turn diagram (13) and clarifying-question flow (12). Diagram 14 covers removing an exchange.

### 1. Basic Chat (No Web Search, No URL)

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Type message and send
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>ViewModel: Validate message, add to uiState
    ViewModel->>Engine: send(message, config) — collect events
    Engine->>Engine: processingLock.withLock
    Engine->>MessageBuilder: build(messages, summaries, outputLimit)
    Engine->>LLMClient: streamCompletionWithLogging(...)
    LLMClient->>LLMClient: Prepare API request and send to provider
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI streaming
    ChatScreen-->>User: Display partial response
    Engine->>LLMClient: generateSummary(question, response)
    LLMClient-->>Engine: Summary JSON (2-3 points)
    Engine->>Engine: Append to summaries list
    alt exceeds maxSummaries
        Engine->>LLMClient: compressSummaries(batch)
        LLMClient-->>Engine: Compressed summary
        Engine->>Engine: Replace oldest batch
    end
    Engine-->>ViewModel: Turn finished (mutex released)
    ViewModel->>ViewModel: saveCurrentSession() (auto-save)
    ChatScreen-->>User: Display final response
```

### 2. Chat with Web Search Enabled

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant Helper as WebSearchHelper
    participant LLMClient
    participant WebSearch

    User->>ChatScreen: Type message about current events
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>Engine: processingLock.withLock
    Engine->>Helper: search(message, summaries, imageBase64?)
    Helper->>LLMClient: generateSearchQuery(cleanInput, summaries)
    Note over Helper: Summaries injected as context
    LLMClient-->>Helper: Query plan (1-3 queries + recency) or null
    alt plan is null (search not needed or unusable)
        Helper-->>Engine: WebSearchOutcome(skipped = true)
    else plan parsed
        par one search per query
            Helper->>WebSearch: search(query1, recency)
            Helper->>WebSearch: search(query2, recency)
        end
        WebSearch-->>Helper: SearchResponse per query
        Helper->>Helper: Interleave, dedupe, cap results; compose answers
        Helper-->>Engine: Merged results + answer + query label
    end
    Engine->>MessageBuilder: build messages with ## Web Data system message
    Engine->>LLMClient: streamCompletionWithLogging(messages with ## Web Data)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI streaming
    ChatScreen-->>User: Display partial response
    Engine->>LLMClient: generateSummary(question, response)
    LLMClient-->>Engine: Summary JSON
    Engine->>Engine: Append to summaries; mutex released
    Engine-->>ViewModel: Turn finished
    ViewModel->>ViewModel: saveCurrentSession() (auto-save)
    ChatScreen-->>User: Display final response (with query pills for planned searches, or a skipped pill when no search ran)
```

See [web-search.md](./web-search.md) for the full query-plan parsing, fan-out, and merge details.

### 3. Chat with URL Context

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant UrlFetcher
    participant LLMClient

    User->>ChatScreen: Type message with URL
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>UrlFetcher: fetchAll(urls) — outside the mutex
    UrlFetcher-->>Engine: List<FetchedUrl>
    Engine->>Engine: processingLock.withLock
    Engine->>MessageBuilder: build messages with ## Web Data > Fetched URL
    Engine->>LLMClient: streamCompletionWithLogging(messages with Web Data)
    LLMClient->>LLMClient: Prepare API request and send to provider
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI streaming
    ChatScreen-->>User: Display partial response
    Engine->>LLMClient: generateSummary(question, response)
    LLMClient-->>Engine: Summary JSON
    Engine->>Engine: Append to summaries; mutex released
    Engine-->>ViewModel: Turn finished
    ViewModel->>ViewModel: saveCurrentSession() (auto-save)
    ChatScreen-->>User: Display response referencing URL
```

### 4. Chat with Image Attachment

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Take photo or select image
    ChatScreen->>ViewModel: onImageUri(imageUri)
    ViewModel->>ViewModel: Decode (two-pass, IO) → scale → base64
    ViewModel-->>ViewModel: pendingImageBase64
    User->>ChatScreen: Type message about image
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message, imageBase64)
    Engine->>MessageBuilder: build multimodal user message (image_url part)
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient->>LLMClient: Prepare multimodal API request and send to provider
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI with response
    ChatScreen-->>User: Display response about image
```

### 5. Chat with File Attachment

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Select text/code file
    ChatScreen->>ViewModel: onFilePicked(fileUri)
    ViewModel->>ViewModel: Validate extension and size (≤100KB)
    ViewModel-->>ViewModel: pending file (Uri + name)
    User->>ChatScreen: Type message about file
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>ViewModel: Extract UTF-8 text from file, save accepted message, then send
    ViewModel->>Engine: send(message, attachment)
    Engine->>MessageBuilder: build user message with file text appended
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI with response
    ChatScreen-->>User: Display response referencing file
```

### 6. Chat with Web Search + URL Context

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant UrlFetcher
    participant Helper as WebSearchHelper
    participant LLMClient
    participant WebSearch

    User->>ChatScreen: Type message with URL, enable web search
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>UrlFetcher: fetchAll(urls) — outside the mutex
    UrlFetcher-->>Engine: List<FetchedUrl>
    Engine->>Engine: processingLock.withLock
    Engine->>Helper: search(message, summaries)
    Helper->>LLMClient: generateSearchQuery(message, summaries)
    LLMClient-->>Helper: Query plan (1-3 queries + recency)
    Helper->>WebSearch: search(query, recency) — one call per query, in parallel
    WebSearch-->>Helper: Search results per query
    Helper->>Helper: Interleave, dedupe, cap; compose answers
    Helper-->>Engine: Merged search results
    Engine->>MessageBuilder: build messages with ## Web Data
    Note over Engine: Web Data includes ### Fetched URL + ### Search Engine Summary + ### Web Search
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI streaming
    ChatScreen-->>User: Display partial response
    Engine->>LLMClient: generateSummary(question, response)
    LLMClient-->>Engine: Summary JSON
    Engine->>Engine: Append to summaries; mutex released
    Engine-->>ViewModel: Turn finished
    ViewModel->>ViewModel: saveCurrentSession() (auto-save)
    ChatScreen-->>User: Display comprehensive response
```

### 7. Chat with Connection Error

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Type message and send
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>Engine: processingLock.withLock
    Engine->>MessageBuilder: build messages with summaries context
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient->>LLMClient: Prepare API request and send to provider
    Note over LLMClient: Connection timeout or error
    LLMClient-->>Engine: Throw exception
    Engine-->>ViewModel: ConversationEvent.Failed(exception)
    Engine->>Engine: Mutex released (no summary generated)
    ViewModel->>ViewModel: Show "Error: ..." assistant bubble
    ViewModel->>ViewModel: saveCurrentSession() (failed turn is persisted)
    ChatScreen-->>User: Display "Error: [exception message]" in chat
```

### 8. Chat with Web Search Error

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant Helper as WebSearchHelper
    participant LLMClient
    participant WebSearch

    User->>ChatScreen: Type message about current events
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>Engine: processingLock.withLock
    Engine->>Helper: search(message, summaries)
    Helper->>LLMClient: generateSearchQuery(message, summaries)
    LLMClient-->>Helper: Query plan (e.g. 2 queries)
    par one search per query
        Helper->>WebSearch: search(query1, recency)
        Helper->>WebSearch: search(query2, recency)
    end
    alt all queries fail (e.g. invalid API key)
        Note over WebSearch: Invalid API key or network error
        WebSearch-->>Helper: Error for every query
        Helper-->>Engine: Error message, no results
        Engine-->>ViewModel: SearchFinished outcome with error
        ViewModel->>ViewModel: Show web-search error pill
        Engine->>MessageBuilder: build messages without ## Web Search
    else some queries fail, others succeed
        WebSearch-->>Helper: Mixed results/errors
        Note over Helper: Warning logged; search proceeds with the successful subset
        Helper-->>Engine: Partial results (no error pill)
        Engine->>MessageBuilder: build messages with ## Web Data from partial results
    end
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Token events
    ViewModel->>ChatScreen: Update UI streaming
    ChatScreen-->>User: Display partial response
    Engine->>LLMClient: generateSummary(question, response)
    LLMClient-->>Engine: Summary JSON
    Engine->>Engine: Append to summaries; mutex released
    ViewModel->>ViewModel: saveCurrentSession() (auto-save)
    ChatScreen-->>User: Display response (+ error pill only if all queries failed)
```

### 9. Chat with Invalid API Key

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Type message and send
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message) — collect events
    Engine->>LLMClient: streamCompletionWithLogging(messages)
    LLMClient->>LLMClient: Prepare API request (ApiKeyInterceptor injects key)
    LLMClient->>LLMClient: Send to provider
    Note over LLMClient: Provider rejects invalid key (HTTP 401)
    LLMClient-->>Engine: Throw exception with error details
    Engine-->>ViewModel: ConversationEvent.Failed(exception)
    ViewModel->>ViewModel: Show error assistant bubble
    ViewModel->>ViewModel: saveCurrentSession() (failed turn is persisted)
    ChatScreen-->>User: Display "Error: API error 401: ..." in chat
```

### 10. Chat with Model Switch During Session

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant LLMClient

    User->>ChatScreen: Send message
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message)
    Engine->>LLMClient: streamCompletionWithLogging(messages, currentModel)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Turn finished
    ChatScreen-->>User: Display response

    User->>ChatScreen: Tap model name in top bar
    ChatScreen->>ChatScreen: Show ModelSelectionDialog
    User->>ChatScreen: Select new model from dialog
    ChatScreen->>ViewModel: selectModel(newModel)
    ViewModel->>ViewModel: Update selected model in uiState
    ViewModel->>ChatScreen: Update UI to show new model
    ChatScreen-->>User: Display new model in UI

    User->>ChatScreen: Send new message
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>Engine: send(message)
    Engine->>LLMClient: streamCompletionWithLogging(messages, newModel)
    LLMClient-->>Engine: Stream response tokens
    Engine-->>ViewModel: Turn finished
    ChatScreen-->>User: Display response from new model
```

### 11. Start New Chat / Resume While Streaming

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant SessionRepository

    User->>ChatScreen: New Chat / resume a saved session (while a response is streaming)
    ChatScreen->>ViewModel: startNewChat() / resumeSession(session)
    ViewModel->>ViewModel: currentJob?.cancelAndJoin()
    ViewModel->>ViewModel: In-flight stream stops; cleanup (webSearchCancelled, etc.) completes
    ViewModel->>ViewModel: saveCurrentSession()  (save the outgoing chat)
    ViewModel->>SessionRepository: addSession(current)
    alt New Chat
        ViewModel->>Engine: clear()
        ViewModel->>ViewModel: Clear UI messages and pending attachments
    else Resume
        ViewModel->>Engine: restore(history, summaries)
        ViewModel->>ViewModel: Restore UI messages (hydrated images, turnEvents / legacy search flags)
    end
    ViewModel->>ChatScreen: Fresh / restored UI
    ChatScreen-->>User: Clean, non-polluted chat
```

- Cancelling and joining before saving ensures the captured outgoing chat is consistent and the old stream's cleanup cannot leak into the new one.
- See [sessions.md](./sessions.md) for the full save/resume and auto-delete behavior.

---

### 12. Agentic Clarification (ask_user)

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant Tool as AskUserTool
    participant Runner as ADK Runner

    Note over Runner: Agentic mode; turn already streaming
    Runner->>Engine: functionCall ask_user(question, options)
    Engine-->>ViewModel: ConversationEvent.QuestionAsked
    ViewModel-->>ChatScreen: pendingQuestion (chips + Skip)
    Runner->>Tool: execute(args)
    Tool->>Tool: bridge.receive() suspends (runner awaits inline)
    ChatScreen-->>User: Question card on the assistant bubble
    User->>ChatScreen: taps a chip / types an answer / Skip
    ChatScreen->>ViewModel: answerQuestion(text) / skipPendingQuestion()
    ViewModel->>ViewModel: append the answer as a user bubble
    ViewModel->>Engine: answerPendingQuestion(text)
    Engine->>Tool: bridge.send(answer)
    Tool-->>Runner: { answer }
    Engine-->>ViewModel: ClarificationAnswered
    Runner->>Runner: model resumes; final answer streams into the same assistant bubble
```

- The runner awaits tool execution inside the turn flow, so the turn is paused — not ended — and no resume protocol or second runner invocation is needed.
- A blank answer (Skip) yields a sentinel to the model; cancelling the turn cancels the suspended tool.

---

### 13. Agentic Turn (Tools, Thoughts, Answer Reset)

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant Runner as ADK Runner
    participant Tools as web_search / fetch_url / ask_user
    participant LLM as LlmClient

    User->>ChatScreen: Send message
    ChatScreen->>ViewModel: sendMessage()
    ViewModel->>ViewModel: save accepted message (pre-turn)
    ViewModel->>Engine: send(message, generationConfig)
    Engine->>Engine: processingLock.withLock; pre-fetch URLs in message
    Engine->>Engine: AgentTurn builds instruction (system message, output limit, summaries, fetched URLs, recent conversation, tool instructions)
    Engine->>Runner: runAsync(user message + image, tools, generation config)
    Runner->>LLM: streamEvents(messages, tools, config incl. temperature/top-p/top-k/max tokens/reasoning)
    LLM-->>Runner: reasoning deltas / text deltas / tool calls
    Runner-->>Engine: thoughts deltas / partial text
    Engine-->>ViewModel: ThoughtsDelta / Token events
    alt pre-tool prose emitted
        Runner-->>Engine: function call
        Engine-->>ViewModel: AnswerReset(retracted text) then ToolCallStarted
    end
    Engine->>Tools: execute tool call
    alt web_search
        Tools->>Tools: clamp queries (max 3), apply recency, fan out + merge
        Tools-->>Engine: results + answer + queries
        Engine-->>ViewModel: SearchQueriesPlanned / SearchFinished
    else fetch_url
        Tools->>Tools: fetch URL and extract text
        Tools-->>Engine: url + content
        Engine-->>ViewModel: UrlFetchStarted / UrlFetchFinished
    else ask_user
        Tools->>Tools: suspend on QuestionBridge
        Engine-->>ViewModel: QuestionAsked
        User->>ChatScreen: Answer or Skip
        ChatScreen->>ViewModel: submitAnswer()
        ViewModel->>Engine: answerPendingQuestion()
        Engine->>Tools: bridge.send(answer)
        Engine-->>ViewModel: ClarificationAnswered
    end
    Tools-->>Runner: function response
    Runner->>LLM: next model step with tool result (enforces round cap / final-step callbacks)
    LLM-->>Runner: final answer
    Runner-->>Engine: final text
    Engine->>Engine: updateSummaries (skip empty), emit Completed
    Engine-->>ViewModel: Completed
    ViewModel->>ViewModel: saveCurrentSession() (post-turn)
    ChatScreen-->>User: Final answer with timeline (thoughts, query pills, Q&A)
```

### 14. Remove an Exchange

```mermaid
sequenceDiagram
    participant User
    participant ChatScreen
    participant ViewModel
    participant Engine as ConversationEngine
    participant SessionManager
    participant ImageStore as SessionImageStore

    User->>ChatScreen: Long-press question/response bubble padding
    ChatScreen-->>User: Show "Remove exchange?" confirmation
    User->>ChatScreen: Confirm
    ChatScreen->>ViewModel: deleteTurn(turnId)
    ViewModel->>Engine: removeTurn(turnId)
    Engine->>Engine: remove history entries and matching summary (rebuild compressed sources)
    Engine-->>ViewModel: updated summaries
    ViewModel->>ViewModel: remove messages/thoughts/search pills/clarifying Q&A for turnId
    ViewModel->>ImageStore: deleteRemovedImages(sessionId, removed, remaining)
    ViewModel->>SessionManager: saveCurrentSessionLocked(allowEmpty = true) (empty shell if last pair removed)
    SessionManager-->>ViewModel: hidden from History; deferred deletion when leaving/new chat/resume
    ChatScreen-->>User: Updated conversation
```

---

**Note**: These diagrams represent high-level happy path scenarios with alternative branches for common cases. Detailed error handling, retry logic, and edge cases are not shown for clarity.
