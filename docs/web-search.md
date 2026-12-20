# Web Search Workflow

How Buddy decides whether to search, generates queries, fans them out across providers, and merges results back into the conversation.

The prompt-plan pipeline described below is used in **legacy (non-agentic) mode**. In **agentic mode** (enabled by default), the model calls the `web_search` tool with its own query list; see [Agentic Search-Round Caps](#agentic-search-round-caps).

## Pipeline Overview (Legacy Prompt-Plan Path)

```mermaid
sequenceDiagram
    participant Engine as ConversationEngine
    participant Helper as WebSearchHelper
    participant LLM as LlmClient
    participant Search as WebSearch (provider)

    Engine->>Helper: search(userMessage, summaries, imageBase64?)
    Helper->>LLM: generateSearchQuery(cleanInput, summaries)
    LLM->>LLM: strip <think> blocks, parse query plan
    alt Plan rejected (search not needed or unusable)
        LLM-->>Helper: null
        Helper-->>Engine: WebSearchOutcome(skipped = true)
    else Plan parsed (1-3 queries + recency)
        LLM-->>Helper: SearchQueryPlan(queries, recency)
        par one search per query
            Helper->>Search: search(query1, recency)
            Helper->>Search: search(query2, recency)
        end
        Search-->>Helper: SearchResponse per query (or failure)
        Helper->>Helper: interleave results, dedupe, cap at totalMaxResults
        Helper->>Helper: compose per-query answers into one string
        Helper-->>Engine: WebSearchOutcome(results, answer, query label)
    end
    Engine->>Engine: MessageBuilder injects ## Web Data
```

Entry point (legacy mode): `WebSearchHelper.search()` (`src/common/main/kotlin/com/example/buddy/search/WebSearchHelper.kt`). Called from `ConversationEngine` before `MessageBuilder`, inside the same mutex-guarded turn described in [context-management.md](./context-management.md). In agentic mode, `WebSearchTool` calls the shared `WebSearchHelper.searchQueries()` for the model-supplied query list. Android and CLI consumers render the resulting engine events.

Two execution modes feed the same display: the legacy prompt-plan path above, and agentic mode where the model calls the `web_search` tool with its own query list. Both surface planned queries through `ConversationEvent.SearchQueriesPlanned` — the legacy path via the optional `onQueriesPlanned` callback (invoked before fan-out), the agentic path from the `web_search` tool-call arguments. Both paths clamp a query list to at most 3 queries (after trimming and case-insensitive deduplication).

## Step 1 — Query Plan Generation (Legacy Mode)

`LlmClient.generateSearchQuery()` (`src/common/main/kotlin/com/example/buddy/llm/LlmClient.kt`) asks the active model to convert the user's message into a plan:

```json
{"search": true, "queries": ["query 1", "query 2"], "recency": "day|week|month|any"}
```

`search` is a first-class boolean field: `false` (with an empty `queries` list) means the message doesn't need a search (greetings, casual conversation, questions about the assistant itself). Making "should we search?" an explicit field instead of a magic `NO_QUERY` token lets the parser treat any `false` value as a skip unconditionally. The prompt (`search_query_prompt` in `res/values/llm_prompts.xml`) opens by declaring the model a query planner that must never answer the user, and includes a wrong-output example. It asks for 1 query in the common case, and 2–3 only when the question has genuinely independent parts (comparisons, multiple unrelated topics). `recency` defaults to `any` when the model doesn't specify it.

The query-gen call is **non-streaming** (`executeNonStreamingRequest` in `OpenAIClient.kt`): the plan is tiny, nothing renders incrementally, and a non-streaming response exposes `finish_reason` (truncation) and the HTTP error body (a 400 is distinguishable from a network failure).

Conversation summaries are included in the prompt so pronouns/references in follow-ups ("what about there?") resolve correctly — see [context-management.md](./context-management.md).

### Image-Aware Query Generation (Legacy Mode)

When the user attaches an image, `ConversationEngine` forwards `imageBase64` through `WebSearchHelper.search()` to `generateSearchQuery()` (`src/common/main/kotlin/com/example/buddy/llm/LlmClient.kt`). If the active model is multimodal (`isModelMultimodal(activeModel)`), the user message is sent as a content array with a `text` part plus an `image_url` data-URI part; otherwise the image is dropped and only the text is used. The `search_query_prompt` instructs the model to ground queries in what is visible in the image (object, species, landmark, error text) instead of vague words like "this".

Images are only sent to query generation when the underlying model supports it, so a text-only model never receives an `image_url` part in the query-gen call. For the main `/chat/completions` call, images are always attached to the user message regardless of model. In agentic mode there is no separate query-generation call: the image is included directly in the agent's user message and the model chooses queries from it.

## Step 2 — Lenient Parsing (Legacy Mode, small-model tolerant)

Query generation may run on small (~9B parameter) models, whose output frequently deviates from the requested JSON shape. `parseQueryPlan()` (`src/common/main/kotlin/com/example/buddy/llm/LlmClient.kt`) never treats unparseable output as a searchable query: the worst outcome is a **skipped search**, never a garbage search. Only a null/blank raw response (network failure/HTTP error) still surfaces as a hard failure (`"Unable to generate search query"` error pill); `finish_reason=length` truncation is skipped and logged as "Search skipped (output truncated)".

Parsing ladder, in order:

| Input shape | Handling |
|---|---|
| ` ```json {...} ``` ` code-fenced | Fences stripped, then parsed normally |
| `<think>...</think>` leakage | Stripped before parsing (hybrid-reasoning models) |
| `{"search": true, "queries": [...], "recency": "..."}` | Canonical shape |
| `{"search": false, "queries": [...]}` | Skip search unconditionally (`search` field wins) — logs "Search skipped (search field false)" |
| Bare JSON boolean (`false`) | Skip search |
| `{"queries": [...], "recency": "..."}` (legacy, no `search` field) | Accepted |
| `{"query": "..."}` (singular key) | Accepted as a 1-query plan |
| `{"queries": "a single string"}` | Accepted as a 1-query plan |
| Bare JSON array `["q1", "q2"]` | Accepted |
| Bare JSON string `"q1"` | Accepted |
| JSON wrapped in prose ("Here is the query: {...}") | First `{...}` block regex-extracted, then parsed |
| **No JSON found anywhere** | **Skip search** — the response is treated as the model answering directly, never as a query. Logs "Search skipped (no JSON plan)" as a warning with a raw preview, visible in the Events screen |
| **Answer-shaped query strings** (per extracted query, after parsing) | A query that exceeds `search_query_reject_chars` (256), contains a newline/code fence, starts a line with `- `/`* `/`#`, or contains ≥2 sentence boundaries followed by an uppercase is dropped as prose. If all queries drop, the search is skipped — logs "Dropped answer-shaped queries" (warning) and "Search skipped (query rejected as answer-shaped)" (info) |
| `finish_reason=length` | Skip search — a truncated plan must not be brace-repaired into plausible-looking half-queries — logs "Search skipped (output truncated)" |
| `>3` queries, duplicates, blank entries | Clamped to 3, deduped case-insensitively (again after truncation), blanks dropped |
| Overlong query (≤ reject threshold) | Word-boundary-truncated to `search_query_max_chars` |
| Bad/missing `recency` value | Maps to `ANY` — never fails |
| Everything drops out (empty after validation) | Treated as skip — logs "Search skipped (empty plan)" when the parsed list is blank before validation |

Query validation deliberately stays narrow (length + line structure + multi-sentence) so realistic queries with dots, operators, hashes, or CJK text ("Node.js 22 LTS", `site:github.com -android`, "C# generics", "St. Louis weather") are never rejected.

## Step 3 — Parallel Fan-Out

`WebSearchHelper.search()` (legacy) and `WebSearchHelper.searchQueries()` (shared with the agentic `web_search` tool) run one `webSearch.search(query, recency)` call per query concurrently (`async`/`awaitAll` inside `coroutineScope`). Each call is wrapped so a `CancellationException` still propagates immediately (cooperative cancellation isn't broken by the fan-out), while any other exception is captured as a per-query failure instead of aborting the whole search.

- **Partial failure tolerated**: if 1 of 3 queries fails, the search still completes using the other 2 results, with a warning logged. Only when **all** queries fail does the error surface as the existing "Web search failed" error pill.

## Step 4 — Merge

1. **Interleave**: per-query result lists are merged round-robin (query1[0], query2[0], query1[1], query2[1], ...) so every subtopic stays represented near the top of the merged list instead of one query's results exhausting the list before the next query's results appear.
2. **Dedupe + clean**: the existing `cleanResults()` drops blank results and dedupes by `domain + title`, trims each result's content to `search_result_content_max_chars` (2000).
3. **Cap**: the merged list is capped at `search_total_max_results` (10) — bounds the worst case (3 queries × 6 results = 18) down to a manageable prompt size.
4. **Answer composition**: each provider that returns a native synthesized answer (see capability table below) contributes one. A single query's answer passes through unchanged; multiple queries' answers are joined as `**query text:** answer` paragraphs so the `### Search Engine Summary` section and the UI pill need no format-specific handling.
5. **Query display**: `ConversationEngine` emits `ConversationEvent.SearchQueriesPlanned` as soon as the plan is known — before fan-out in the legacy prompt-plan path (`onQueriesPlanned`) and at `web_search` tool-call start in agentic mode. Android renders one pill per planned query on the assistant bubble (live during an agentic search), and the CLI prints `Queries: a | b`. Pills show the **planned** set (including queries that later fail or return nothing), falling back to the succeeded subset when no plan was emitted. A skipped search renders a skipped pill in legacy mode. EventLog still logs the full list joined with " · " for quick scanning.

## Agentic Search-Round Caps

In agentic mode the model drives search itself through the `web_search` tool and may call it across several LLM steps. Each `web_search` tool call clamps its `queries` list to at most 3 entries (trimmed, non-blank, case-insensitively deduplicated). The maximum number of search rounds per turn depends on the reasoning level (chat bar toggle / CLI `/reasoning`):

| Level | Reasoning effort | Web-search rounds |
|---|---|---|
| Low (disabled) | `LOW` | 2 |
| High (enabled) | `HIGH` | 2 |
| Deep research | `HIGH` | 5 |

Round counts come from `agentic.xml` (`agent_standard_search_rounds` = 2, `agent_deep_research_search_rounds` = 5) and are enforced per turn by a counter inside `WebSearchTool`: once the cap is reached, a `BeforeModelCallback` removes the `web_search` declaration from subsequent model requests and appends an answer-now system instruction; an already-issued over-cap call returns a non-error `round_cap_reached` status rather than a search failure. On the final permitted model step the same callback removes all tool declarations to reserve that step for synthesis. If the runner stops normally after emitting non-empty text but before a formal final response (for example, at `agent_max_steps`), the collected text is returned as a best-effort answer; if it stops with no text, the turn fails explicitly instead of completing with an empty assistant message. Deep research is selectable only when web search **and** agentic mode are both on; toggling either off demotes the level to high. The prompt-plan path (legacy mode) performs a single fan-out, so caps do not apply there and deep research behaves as plain high effort.

## Recency → Provider Parameter Mapping

`SearchRecency` (`src/common/main/kotlin/com/example/buddy/search/WebSearch.kt`) is `DAY | WEEK | MONTH | ANY`. For `ANY`, no recency parameter is sent at all — a single-query, no-recency search produces a byte-identical request to the pre-multi-query implementation.

| Provider | Parameter | Format | Notes |
|---|---|---|---|
| Tavily | `time_range` | `"day" \| "week" \| "month"` | Omitted for `any`. Confirmed live: changes the returned result set even though `published_date` isn't populated (see capability table). |
| LinkUp | `fromDate` | ISO date `YYYY-MM-DD`, `today − {1,7,31} days` | Omitted for `any`. |
| Exa | `startPublishedDate` | ISO date `YYYY-MM-DD` | Omitted for `any`. Live-verified: Exa accepts the date-only format (no need for a full timestamp) and correctly filters results to that window. May exclude undated pages. |

Date math: `SearchRecency.sinceDateOrNull()` in `src/common/main/kotlin/com/example/buddy/search/WebSearch.kt`, using `java.time.LocalDate`.

## Provider Capability Table

| Provider | Native answer | Publish dates | Recency filter |
|---|---|---|---|
| Tavily | ✅ `include_answer: advanced` → `answer` field | ❌ `published_date` is always `null` at the default `topic: "general"` (only populated when `topic: "news"` is set, which the app doesn't send) | ✅ confirmed — filters server-side even without visible dates |
| LinkUp | ✅ `outputType: sourcedAnswer` → `answer` field | — (not extracted) | ✅ (via `fromDate`) |
| Exa | ❌ no answer field; always `null` | ✅ `publishedDate` populated | ✅ confirmed live — date-only `startPublishedDate` accepted |

## Error Handling Summary

| Scenario | Outcome |
|---|---|
| Legacy model returns `search: false`, prose with no JSON, only answer-shaped queries, or `finish_reason=length` | `WebSearchOutcome(skipped = true)` — skipped search pill, no Web Data section. Logs a descriptive "Search skipped (...)" message for the specific path (no JSON plan / search field false / query rejected as answer-shaped / output truncated / empty plan) |
| Legacy query-gen call fails at the HTTP layer (network error, non-2xx) | Throws `"Unable to generate search query"` → error pill; the non-streaming call logs `HTTP <code>: <body>` so a rejected request is diagnosable |
| Some (not all) queries fail | Search completes with the successful subset; warning logged |
| All queries fail | Last failure's exception surfaces as the error pill; response still streams without Web Data (or the tool returns an error to the agent) |
| Search returns zero results after merge/dedupe | `WebSearchOutcome(errorMessage = "Web search returned no results")` |

## Resource Configuration

| Resource | File | Default | Purpose |
|---|---|---|---|
| `search_query_prompt` | `res/values/llm_prompts.xml` | — | Legacy query-plan generation prompt (`search` boolean + JSON shape + few-shot and wrong-output examples); not used in agentic mode |
| `web_data_instructions` | `res/values/llm_prompts.xml` | — | Legacy-only guidance injected after the `## Web Data` header, before the Search Engine Summary/Fetched URL/Web Search sections: prefer fresh results for time-sensitive claims, cite URLs, flag conflicts, treat Search Engine Summary as a starting point not ground truth. Agentic mode passes search/fetch results as tool responses instead |
| `search_query_temperature` | `res/values/llm_defaults.xml` | `0.2` | Temperature for the legacy query-gen call |
| `search_query_max_chars` | `res/values/llm_defaults.xml` | `128` | Per-query truncation limit (word-boundary) |
| `search_query_max_tokens` | `res/values/llm_defaults.xml` | `512` | Output budget for the legacy query-gen call (was 4096 — bounded so a model cannot ramble into an essay) |
| `search_query_reject_chars` | `res/values/llm_defaults.xml` | `256` | Length above which an extracted query is rejected as answer-shaped rather than truncated |
| `search_max_results` | `res/values/llm_defaults.xml` | `6` | Results requested per individual provider call |
| `search_total_max_results` | `res/values/llm_defaults.xml` | `10` | Cap on the merged/deduped result list across all queries |
| `search_result_content_max_chars` | `res/values/llm_defaults.xml` | `2000` | Per-result content truncation before injection |
| `agent_max_steps` | `res/values/agentic.xml` | `6` | Outer ADK step bound for an agentic turn |
| `agent_standard_search_rounds` | `res/values/agentic.xml` | `2` | Max `web_search` rounds per turn at low/high reasoning |
| `agent_deep_research_search_rounds` | `res/values/agentic.xml` | `5` | Max `web_search` rounds per turn at deep research |
| Agent tool/instruction strings | `res/values/agentic.xml` | — | Base instruction, `web_search`/`fetch_url`/`ask_user` instructions and tool descriptions, plus `agentic_enabled_default` (`true`) |

Search and legacy query-gen values are accessed via `AppConfigProvider.current.search.*` (`config/AppConfig.kt`); agentic values are accessed via `AppConfigProvider.current.agentic.*`. Both are backed by `res/values` XML on Android and the bundled `values/` resources on desktop.

## Related

- [context-management.md](./context-management.md) — how search results are injected as a `## Web Data` system message (legacy) or returned as tool responses (agentic) alongside summaries
- [seq_chat.md](./seq_chat.md) — end-to-end chat sequence diagrams including web search and agentic scenarios
- [limitations.md](./limitations.md) — known constraints (query quality in legacy mode, API cost of multi-query fan-out and multi-round agentic search, provider date-field gaps)
