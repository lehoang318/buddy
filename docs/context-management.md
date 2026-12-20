# Context Management

Two complementary mechanisms manage conversation context — **structured summarization** replaces full history with condensed points, and **Web Data system messages** (legacy mode) or **tool responses** (agentic mode) keep web content separate from user text.

## Problem

| Old Behavior | New Behavior |
|-------------|-------------|
| Full history sent every request (unbounded growth) | Only last 2 Q&A pairs as raw messages |
| Web search results baked into user message content | Separate `## Web Data` system message |
| Fetched URL content persisted in message history | URL content goes to Web Data block; summarized away |
| File attachments re-sent with every historical message | Recent raw Q&A pairs re-send their attachment text/images; older exchanges are summarized |
| Search query generated from isolated user message | Legacy search query gets summaries context for pronoun resolution |
| No guard against exceeding model context limits | Constant base of ~1.5K tokens + current turn, plus a character-based request cap in legacy mode |

## Summaries — Per-Turn Condensation

After each Q&A exchange completes, a dedicated summarization call generates a structured JSON summary. The call is streamed internally and accumulated by `SummarizerAgent`/`OpenAICompatibleModel` (with the direct `LlmClient` fallback using the same streaming accumulator); both paths use `summary_temperature` (0.2) and exact `summary_max_tokens` (512):

```
SummaryPoint(text: String, key: Boolean)
SummarySource(points: List<SummaryPoint>, tags: List<String>, turnIds: List<String>)
Summary(question: String, points: List<SummaryPoint>, tags: List<String>, turnIds: List<String>, sources: List<SummarySource>)
```

Each summary carries the `turnId`s of the exchange(s) it was produced from (see [sessions.md](./sessions.md)); compressed summaries keep a flat `sources` list (`SummarySource` entries tracing the merged group back to its source exchanges).

Rules:
- **2–3 points** per exchange, extracted by the LLM
- **Images**: if the user's message carried an image, the image is included in the summarizer call (as an `image_url` part when the model is multimodal) and key visual facts are captured as points — so visual context survives once the exchange leaves the recent-pairs window (`max_qa_pairs`).
- `key: true` — used sparingly for hard user decisions, absolute constraints, or strong preferences
- `key: false` — ordinary facts from the exchange
- Points are **sanitized** against a restrictive-patterns blacklist to prevent prompt over-generalization
- **Tags** — 1–3 categories chosen from a fixed 10-item list (`Politics`, `Business`, `World`, `Technology`, `Science`, `Health`, `Environment`, `Justice`, `Entertainment`, `Sports`, defined in the `session_tags` string-array in `res/values/conversation.xml`), parsed leniently (missing/wrong shape/unknown → ignored) and matched case-insensitively; aggregated into the owning session's tags (see [sessions.md](./sessions.md)). Small models that omit `"tags"` just produce an empty list.

Example JSON response from the LLM:

```json
{
  "points": [
    {"text": "User wants to deploy on Jetson Orin Nano 8GB", "key": true},
    {"text": "They are using OpenVINO IR format", "key": false}
  ],
  "tags": ["Technology"]
}
```

The summary is appended to `ConversationEngine.summaries`. If generation fails (network error, parse failure) or returns no points, the empty summary is skipped with a warning log — the conversation continues with older context.

During compression, the merged "Earlier conversation" summary also mechanically preserves the compressed group's tags (like key points), so old tags survive merging.

## Compression — Preventing Unbounded Growth

When `summaries.size > maxSummaries` (20), compression triggers:
1. Oldest `maxSummaries / 2` (10) summaries are selected
2. **Key points** (`key: true`) from those summaries are mechanically extracted and preserved
3. Non-key points are formatted and sent to the LLM with a merge prompt
4. The LLM returns a merged summary (2–3 points, all `key: false`)
5. Mechanically-preserved key points are appended to the LLM's output
6. The 10 oldest summaries are replaced by 1 compressed summary
7. Result: `summaries.size` drops from ~21 to ~12

Key decisions are never lost during compression — they are preserved programmatically, not subject to LLM summarization quality.

## Removing an Exchange

The Android chat screen allows removing one question-answer exchange at a time: long-press the padding/edge of a question bubble or a response bubble (holding the text itself still selects text) and confirm the "Remove exchange?" dialog. On confirm, that single pair is removed:

- The user question message and the assistant response message — including the thoughts/search/ask-user turn events in that response — disappear from the UI and from the saved session's raw history.
- Matching engine history entries are removed, so the pair is no longer replayed to the model.
- The exchange's own summary is removed from the context summaries used for future replies.

**Compressed summaries**: a compressed "Earlier conversation" summary retains a flat provenance list (`sources`) of its originating exchanges, so when a removed exchange's `turnId` appears in it, the compressed summary is rebuilt from the remaining sources. Legacy compressed summaries created before this feature carry no provenance and cannot be surgically filtered.

**Cross-turn references**: other summaries may still mention the removed exchange indirectly ("as discussed earlier") — only the removed exchange's own summary is dropped; surrounding summaries are left untouched.

Removal is disabled while a response is streaming, an image is processing, or a clarifying question is pending. Removing the last pair leaves an empty session — its lifecycle (hidden from History, deferred cleanup) is described in [sessions.md](./sessions.md).

**Cancelled/failed turns**: if a turn ended without a visible response segment (only search pills or thoughts), the exchange can still be removed from its question bubble — the response bubble may have no padding surface of its own.

## Context Assembly (`MessageBuilder` — Legacy Mode)

```
[0] SYSTEM  — one combined system message:
    ## Instructions
    {configured System Message or default}
    Current date: ...
    ## Memory (if summaries exist)
    ### {question}
      + [KEY] point text
      + point text
    ## Web Data (if fetched URLs/search results exist)
    web_data_instructions (legacy-only guidance)
    ### Search Engine Summary
    synthesized answer...
    ### Fetched URL
    #### https://example.com
    page content...
    ### Web Search
    #### Result Title
    Source: https://...
    result content...
    ## Output Limit
    Your response may not exceed N tokens.
[1..N]      — last maxQaPairs USER/ASSISTANT pairs (with their attachment text/images re-sent)
[N+1] USER  — current message (with file attachment text and image if any)
```

**Pair selection:** Messages are scanned for consecutive USER→ASSISTANT pairs. Unpaired messages (e.g. the greeting) are naturally excluded.

## Agentic Mode Context Assembly

In agentic mode (`AgentTurn` + `BuddyAgentFactory`), context is assembled into the ADK agent instruction instead of `MessageBuilder`:

- **System + output limit**: the configured System Message (or default) and effective max tokens from the generation config populate the base instruction with the current date.
- **Summaries**: formatted with the same `## Memory` header and injected into the instruction.
- **Fetched URLs**: URLs detected in the user message are pre-fetched by `ConversationEngine` and injected under `## Web Data` in the instruction.
- **Recent conversation**: the last `maxQaPairs` exchanges (including clarifying question/answer triples) are formatted under `## Recent Conversation` in the instruction.
- **Tool instructions**: `web_search`, `fetch_url`, and `ask_user` instructions/descriptions are appended based on available tools.
- **Tool results**: agent-initiated `web_search` and `fetch_url` results are returned as ADK function responses (OpenAI `tool` messages), not as a `## Web Data` system message. Clarifying answers become USER messages in engine history.
- **Generation settings**: temperature, top-p, top-k, max tokens, and reasoning effort are forwarded through `OpenAICompatibleModel` to the `LlmClient`.

`request_max_chars` trimming is applied only by `MessageBuilder` (legacy mode); agentic instruction assembly does not trim fetched URL content or recent conversation. Images are attached as inline data to the user content.

## Token & Request Size Limits

All limit values live in `res/values/llm_defaults.xml` and are exposed through `AppConfig` (`AndroidAppConfig` reads them via `R` on device; `ResourceAppConfig` reads the same XML from the desktop jar's classpath).

**Response limits (chat):**
- The legacy system prompt and agentic instruction state a soft limit: `## Output Limit — "Your response may not exceed N tokens"`, where `N` is the effective value of `llm.maxTokens` (`default_max_tokens`, 4096; overridden by the persisted Android setting and generation config).
- For chat requests the API request sends `max_tokens = N * responseLimitMultiplier` (2), so the provider enforces a hard cap of 2N. This gives the model headroom (formatting, reasoning overhead) while the prompt keeps the visible answer tight. The prompt/instruction and the API parameter always derive from the same `N`, so they stay consistent.
- If the selected model's `context_length` is known (parsed from `/models`; OpenRouter exposes it, others may not), the prompt is estimated at `Σ content chars / 4` tokens. When `prompt + hard limit` exceeds the window, `max_tokens` is clamped to the remaining budget, never below `min_response_tokens` (256). A warning is logged to the Events screen. The guard is best-effort — it only applies when a context length is known.
- Summary/compression calls send exact `max_tokens == summary_max_tokens` (512) with `summary_temperature` (0.2), skipping the chat response-limit multiplier and matching their prompt statement. Search-query generation uses its own `search_query_max_tokens`.

**Request size cap (legacy mode only):**
- The assembled request (system prompt + memory + Web Data + pairs + current message) is capped at `llm.maxRequestChars` (65536 characters). Image base64 is excluded from the count (it would blow the budget on every image request). Agentic instruction assembly does not apply this cap.
- When the cap is exceeded, content is trimmed in priority order (lowest value first), with a warning logged:
  1. Search result contents (dropped from the tail)
  2. Fetched URL contents (dropped from the tail)
  3. Search engine summary
  4. Summaries (oldest first)
  5. Raw Q&A pairs (oldest first)
  6. Current user message (truncated at a word boundary, last resort)
- If the whole Web Data section empties, `## Web Data` is omitted entirely.

## Web Data

In legacy mode, fetched URLs and web search results share a single `## Web Data` system message, ordered as:

1. `## Web Data` header (`web_data_header`)
2. `web_data_instructions` guidance (legacy-only)
3. `### Search Engine Summary` (when a provider returns a native synthesized answer)
4. `### Fetched URL` (only when URLs were detected and successfully fetched)
5. `### Web Search` (only when web search is enabled and found results)

- The sections are independently optional — you can have search results without fetched URLs and vice versa
- Both sections are omitted entirely when neither has data
- In agentic mode, search/fetch tool results are sent as tool messages; pre-fetched user URLs appear in the instruction under `## Web Data`

Search query generation (legacy mode) receives summaries context so the LLM can resolve pronouns and references in follow-up questions. Query generation returns a plan of 1-3 queries plus a recency hint (`day`/`week`/`month`/`any`), fanned out in parallel and merged before injection — see [web-search.md](./web-search.md) for the full workflow, including how small (~9B) models' malformed responses degrade gracefully instead of failing.

When a provider returns a native synthesized answer (Tavily, LinkUp), it's injected as a `### Search Engine Summary` section above the raw `### Web Search` results, guided by the `web_data_instructions` resource (prefer fresh results for time-sensitive claims, cite URLs, flag conflicting sources, treat the summary as a starting point rather than ground truth). Each raw result also carries its source URL and publish date (when the provider supplies one) alongside its content. The current date is injected into both the system prompt/instruction and the legacy query-generation prompt so "latest"/"current" questions aren't reasoned about purely from training-data assumptions.

## Mutex Queue

A `Mutex` in `ConversationEngine` serializes message processing. If the user sends a follow-up message before summary generation completes for the previous turn, the new request waits:

```
ConversationEngine.send()
  └── coroutine {
        fetch URLs              ← outside lock, parallelizable
        mutex.withLock {
          web search (with summaries context)
          stream response
          generate summary     ← blocks next message, not the UI
          compress if needed
        }
      }
```

The user message is accepted after URL fetching, while actual LLM processing waits behind the lock. Android renders the resulting engine events; the CLI prints them.

## Resource Configuration

| File | Purpose |
|------|---------|
| `res/values/llm_prompts.xml` | Prompts: `search_query_prompt` (legacy), `web_data_instructions` (legacy), `summarizer_system_prompt`, `summarizer_user_template`, `compress_summaries_prompt` |
| `res/values/conversation.xml` | Parameters: `max_summaries` (20), `max_qa_pairs` (2), `max_session_tags` (3), formatting strings (`key_prefix`, `point_indent`, `context_header` = `## Memory`, `web_data_header` = `## Web Data`), `restrictive_patterns` |
| `res/values/llm_defaults.xml` | LLM defaults: temperature, top_p, top_k, max_tokens, `response_hard_limit_multiplier`, `request_max_chars`, `min_response_tokens`, `default_system_message`, `summary_temperature`, `summary_max_tokens`, search tuning (see [web-search.md](./web-search.md)) |
| `res/values/agentic.xml` | Agentic mode defaults/instructions: `agentic_enabled_default` (true), `agent_max_steps`, search-round caps, base/tool instructions and tool descriptions |
| `src/common/.../data/Summary.kt` | `SummaryPoint(text, key)`, `SummarySource(points, tags, turnIds)`, `Summary(question, points, tags, turnIds, sources)`; compressed summaries carry a flat `sources` provenance list |
| `src/common/.../chat/ConversationEngine.kt` | Turn queue, URL/search orchestration, streaming, summary generation, compression, and the legacy `MessageBuilder` assembler |
| `src/common/.../agent/AgentTurn.kt` + `BuddyAgentFactory.kt` | Agentic turn loop and instruction assembly (summaries, fetched URLs, recent conversation, tool instructions) |
| `src/common/.../config/AppConfig.kt` | Accessors: `llm.*`, `summaries.maxSummaries`, `summaries.maxQaPairs`, `summaries.formatSummariesContext()`, `summaries.sanitizeSummaryPoints()`, `search.*`, `agentic.*`, etc. |
