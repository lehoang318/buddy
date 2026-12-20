# Buddy AI Assistant - Technical Limitations

This document outlines the current technical limitations and constraints of the Buddy application.

---

## Image Processing

### Current Implementation

| Aspect | Limitation |
|--------|------------|
| **Format Conversion** | All images are converted to JPEG format at 85% quality, regardless of original format |
| **Maximum Size** | Long edge capped at 1440px; aspect ratio is preserved |
| **Resampling Method** | Two-pass decoding: power-of-2 downsampling (`inSampleSize`) followed by `Bitmap.createScaledBitmap()` |
| **Quality Impact** | Minor quality loss may occur from the two-step resizing process |

### Known Issues

- **EXIF Orientation**: Orientation is normalized on import (all rotation and mirroring variants are applied), but the orientation tag itself is not preserved — the re-encoded JPEG is stored upright
- **Animated Images**: GIF and animated WebP are converted to static JPEG of the first frame only
- **Metadata Stripping**: All EXIF data, GPS coordinates, and camera information are removed during JPEG re-encoding

### Recommendations

- Use high-quality source images for best results
- Be aware that location data from photos is not preserved
- For animated content, consider using static images or alternative formats

---

## File Type Support

### Supported Text Files (Maximum 100KB)

| Category | Supported Extensions | Use Cases |
|----------|---------------------|-----------|
| **Plain Text** | `.txt`, `.log` | Raw text content, application/system logs |
| **Documentation** | `.md`, `.rst`, `.adoc`, `.asciidoc` | Markdown, reStructuredText, AsciiDoc documents |
| **Data/Structured** | `.json`, `.xml`, `.html` | Configuration files, data exchange, web documents |
| **Code** | `.py`, `.js` | Python and JavaScript source files |
| **Rich Text** | `.rtf` | Formatted text documents |

### Unsupported File Types

| Type | Examples | Reason | Workaround |
|------|----------|--------|------------|
| **PDF Documents** | `.pdf` | No built-in text extraction on Android | Convert to text first |
| **Binary Files** | Images, executables, archives | Only UTF-8 text encoding supported | Use text-based formats |
| **Spreadsheets** | `.csv`, `.xlsx`, `.ods` | Not in supported list | Export as `.txt` or `.json` |
| **Source Code** | `.java`, `.cpp`, `.ts`, `.go`, `.rs`, `.rb`, `.php`, `.swift`, `.kt`, `.scala` (other than `.py`/`.js`) | Not in supported list | Rename to `.txt` or `.md` |
| **Executable Scripts** | `.sh`, `.bat`, `.ps1` | Not in supported list | Rename to `.txt` |

### Important Notes

- **Extension-Based Validation**: File type validation is based on file extension, not content inspection or MIME type sniffing
- **Size Limit**: Files larger than 100KB are rejected with an inline error message
- **Memory Usage**: File content is read entirely into memory before being sent to the LLM
- **Encoding**: Only UTF-8 encoding is supported; other encodings may cause display issues

---

## Attachment Constraints

### Current Limitations

| Feature | Status | Details |
|---------|--------|---------|
| **Single Attachment** | ✅ Implemented | One image OR one text file per message |
| **Multiple Attachments** | ❌ Not Supported | Cannot attach multiple files at once |
| **Batch Upload** | ❌ Not Supported | No multi-file selection |
| **Attachment Replacement** | ✅ Implemented | New attachment replaces previous one |
| **Text File Preview** | ❌ Not Available | Only filename shown as chip |
| **Drag & Drop** | ❌ Not Supported | Not available on Android |
| **Clipboard Paste** | ❌ Not Supported | Cannot paste images/files from clipboard |

### Attachment Workflow

1. **Select Attachment**: Tap the `+` button and choose "Attach file" to pick from gallery or file browser
2. **Camera Capture**: Tap the `+` button and choose "Take photo" to capture an image (images only)
3. **Review**: Attachment appears as a chip with filename
4. **Replace**: Selecting a new attachment automatically removes the previous one
5. **Send**: Attachment is included with your message

### Known Limitations

- No visual preview for text files (only filename displayed)
- No ability to attach multiple files in a single message
- No ability to attach both an image and a text file simultaneously
- No drag-and-drop functionality
- No clipboard paste support for attachments

---

## LLM Provider Limitations

### Reasoning (Extended Thinking)

| Provider | Reasoning Support | API Parameter |
|----------|-------------------|---------------|
| **Fireworks AI** | ✅ Supported | `reasoning_effort`: `"low"` / `"high"` |
| **Together AI** | ✅ Supported | `reasoning_effort` (adjustable-effort models) or `reasoning: {enabled: ...}` (hybrid models), depending on model configuration |
| **Ollama Cloud** | ✅ Supported | `reasoning_effort`: `"low"` / `"high"` |
| **OpenRouter** | ✅ Supported | `reasoning: {effort: "low"/"high"}` |
| **SiliconFlow** | ✅ Supported | `thinking_budget` (reasoning models / high) or `enable_thinking` (hybrid low), depending on model configuration |
| **Custom providers** | ❌ Not sent | No reasoning parameter is added by the base OpenAI-compatible client |

### Notes

- The reasoning button sits in the chat input bar next to Send and cycles **Low** (`Counter0` icon), **High** (`Counter1` icon), and **Deep research** (`AllInclusive` icon). The selected level is runtime-only (not persisted).
- Agentic mode is **enabled by default** (`agentic.xml`); toggle it from the Buddy logo menu or the Parameters screen, or with `/agent` in the CLI.
- Deep research is reachable only when **web search and agentic mode are both on**; toggling either off demotes it to High. Providers send the same wire parameters for High and Deep research — only the agentic search-round cap differs (2 rounds standard, 5 rounds Deep research; CLI `/reasoning` cycles the levels).
- Providers that do not support reasoning will ignore the parameter.

### Agent Thoughts

In agentic mode the model's reasoning is shown in a collapsible **Thoughts** bubble on the assistant bubble (styled like the code-segment bubbles) rather than leaking into the answer. It renders as raw text while deltas stream in and switches to markdown once reasoning stops. It is captured from two sources: provider reasoning deltas (`delta.reasoning_content` / `delta.reasoning`, emitted as ADK thought parts) and inline `<think>...</think>` blocks in streamed text (split out by `ThinkTagSplitter`). Pre-tool prose is retracted into the same bubble by `AnswerReset`.

Known constraints (see [context-management.md](./context-management.md)):

| Aspect | Limitation |
|--------|------------|
| **Non-reasoning models show no bubble** | Thoughts appear only if the active model streams a reasoning field or inline `<think>` blocks; a model that thinks silently or not at all produces nothing to display |
| **Provider field names vary** | Only `reasoning_content` (DeepSeek, SiliconFlow, vLLM) and `reasoning` (OpenRouter) are read; a provider that emits reasoning under a different key would not be captured |
| **Reasoning is not replayed** | Thought parts are stripped when building the next model request, so the model does not see its previous turn's reasoning |

### Clarifying Questions

- **Multiple clarifications in one turn are not fully replayed**: on session restore, engine history is rebuilt from the single scalar `questionAnswer`, and `AgentTurn.formatRecentConversation` recognizes only one clarification answer between a USER and ASSISTANT pair — extra `ask_user` rounds in the same turn don't reach the model context (the UI timeline still shows all of them)

### Agentic Instruction Templating

ADK scans the agent instruction for `{variable}` placeholders and substitutes them from session state, throwing `Context variable not found: \`variable\`` when a placeholder is missing. Dynamic instruction content (system message, summaries, fetched page text, recent conversation) can contain arbitrary braces — for example `{style_block}` in fetched CSS/JS — so `BuddyAgentFactory` replaces `{`/`}` with fullwidth `｛`/`｝` before assembling the instruction. The model still reads the braces, but ADK no longer treats them as state placeholders. Static strings in `agentic.xml` are verified brace-free and are left untouched so literal braces remain usable there.

### Provider Architecture

- All built-in and custom providers use the **OpenAI-compatible API** format through the shared `OpenAIClient`
- Built-in providers use thin `OpenAIClient` subclasses only for provider-specific reasoning parameters and model filtering/display/multimodal detection
- Custom providers use the base client (no reasoning parameter is sent)
- Any endpoint supporting `/chat/completions` and `/models` works; reasoning and multimodal detection are provider-aware where the API exposes them

---

## Context Management

### Summarization-Based History

| Aspect | Detail |
|--------|--------|
| **Context Strategy** | Structured summarization — each exchange condensed into 2–3 points |
| **Raw History** | Only last 2 Q&A pairs sent as raw messages (configurable via `max_qa_pairs`) |
| **Max Summaries** | 20 before compression triggers |
| **Compression** | Oldest 10 summaries merged into 1; key decisions preserved mechanically |
| **Summary Points** | Each point has `text` + `key` boolean for critical decisions |

### Context Window Budget (Approximate)

| Component | Tokens |
|-----------|--------|
| System prompt | ~50 |
| Summaries (20 compressed) | ~800 |
| Web Data (URLs + search, up to `search_total_max_results` × `search_result_content_max_chars`) | ~600–5,000 (higher with multi-query fan-out) |
| Last 2 Q&A pairs | Variable |
| Current message | Variable |
| **Total base (before current turn)** | **~1,500–5,900** |

### Known Limitations

- **Summary quality depends on LLM**: if the LLM fails to generate a summary or returns no points, the empty summary is skipped and that exchange is not represented in future context
- **Key/non-key classification**: the LLM may misclassify points as key or non-key, affecting what is preserved during compression
- **Key points accumulate**: key points (user decisions, constraints) are never discarded — very long sessions with many key decisions may gradually grow the summary context
- **Summaries not independently persisted**: summaries are stored only as part of a saved session (see [sessions.md](./sessions.md)); resuming a saved session restores its summaries, but clearing a chat discards them entirely
- **Mutex serialization**: while one message is being summarized, the next message must wait behind the lock — fast follow-up messages may see slight processing delays
- **Approximate context limits**: prompts are not tokenized exactly. The legacy `MessageBuilder` uses a `chars / 4` prompt estimate to clamp `max_tokens` to the model's context window when `context_length` is known (parsed from `/models`, e.g. OpenRouter), and caps the assembled request at `request_max_chars` (65536) by trimming. Agentic instructions are not trimmed by `request_max_chars`, and models without a known `context_length` skip the clamp; unusually long file attachments or search results could still push past a model's context limit
- **Generation settings in both modes**: Temperature, Top-p, Top-k, Max tokens, and the System Message are applied in both legacy and agentic modes (agentic instructions use the effective max tokens; legacy messages use the configured system message). Summary/compression calls use `summary_temperature` and exact `summary_max_tokens` (512) without the chat response-limit multiplier

### Chat Sessions

Known constraints of session persistence (see [sessions.md](./sessions.md)):

| Aspect | Limitation |
|--------|------------|
| **Image attachments stored on disk** | Image bytes are written to app-private `filesDir/session_images/<sessionId>/` as JPEGs; only a filename (`imageRef`) lives in the DataStore JSON. New images use a stable content-hash filename and are written through a temp file, so re-saving the same turn does not rewrite or duplicate them. On resume only the last few exchanges are loaded back into memory as Base64; older images render lazily from disk. Images are small (max 1440px, JPEG q85) but clearing app data removes them, so restored sessions then show the message without its thumbnail |
| **File URI not persisted** | Only the file name and extracted text are saved; the original `Uri` cannot be restored after process death |
| **Session cap** | Oldest sessions beyond `MAX_SESSIONS` (100) are trimmed to bound storage growth, and their image directories are deleted at the same time. Startup also reconciles `session_images/` against the live session list and sweeps abandoned camera-capture files older than 24 hours |
| **Failed turns are saved** | A failed turn persists the user message plus an `Error: ...` assistant bubble, which then appears on resume |
| **Empty-session deferred cleanup** | Removing the last exchange leaves an empty session hidden from History; it is deleted when leaving the chat, starting a new chat, or resuming another session, plus a startup sweep (see [sessions.md](./sessions.md)) |

---

## Web Search

See [web-search.md](./web-search.md) for the full workflow. Known constraints:

| Aspect | Limitation |
|--------|------------|
| **Query quality in legacy mode** | In prompt-plan mode, small (~9B) models frequently deviate from the requested JSON shape. Parsing degrades by **skipping** the search (never by treating prose as a query): `search: false`, non-JSON prose, and answer-shaped query strings all skip, with a warning/info event logged. A short single-sentence answer smuggled inside `queries` can still slip past the length/structure gate; structured-output enforcement would close that gap. In agentic mode the model chooses its own queries directly |
| **Multi-query API cost (legacy)** | In legacy prompt-plan mode, a single message can trigger up to 3 parallel search-provider calls (comparisons, multi-part questions), multiplying web-search API usage for that message |
| **Multi-round API cost (agentic)** | In agentic mode, each `web_search` tool call is clamped to at most 3 queries, and the model may run up to 2 search rounds per turn (up to 5 in Deep research), so one message can consume multiple search API calls |
| **Tavily has no publish dates** | `published_date` is only populated by Tavily when `topic: "news"` is set, which the app doesn't send — Tavily results never carry a visible date, even though `time_range` still filters server-side |
| **Exa recency may exclude undated pages** | When a recency hint is present, Exa's `startPublishedDate` filter can exclude pages that don't have a detectable publish date |
| **No cross-query semantic dedup** | Deduplication is by `domain + title` string match; two queries returning the same underlying story from different URLs/titles won't be merged |

---

## Platform Limitations

### Android-Specific Constraints

- **Minimum SDK**: Android 10.0 (API level 29) or later
- **Recommended**: Android 10.0 or later (tested on Xperia 10 VII – Android 16)
- **Storage**: Limited by device storage capacity
- **Memory**: Large files may cause memory issues on devices with limited RAM
- **Background Restrictions**: Battery optimization may affect background tasks
- **HTML preview runs in the system browser**: tapping Preview on an `html`/`htm` code block has no in-app renderer — the code is written verbatim to `cacheDir` and opened via a FileProvider `content://` URI with `ACTION_VIEW` (`text/html`). That means a generated page runs with the browser's full privileges rather than a sandboxed WebView: JS and network requests work, and it sees the user's browsing context. The `content://` origin is opaque, so it cannot read another site's cookies or localStorage, but it can make network calls. The in-app WebView path was removed because it raced the Dialog window's intermediate layout passes and froze CSS viewport units (`100vh`/`100vmin`-locked decks with `overflow:hidden` rendered blank or clipped); a real browser sizes its viewport correctly at the first frame, so those decks render fine there. If no app handles the intent, a Toast is shown, a `Preview` error event is logged, and the copy button remains the fallback.
- **HTML preview prompt guidance**: standalone HTML can still target a small phone browser window. Depending on the target, prefer layouts that scroll the document rather than lock to the viewport. Suggested snippet: *"Mobile-safe HTML: use `min-height:100dvh`, eventually with `min-height:100vh` as fallback, `width:100%`, and let the document scroll — never lock the page to `height:100vh`/100vw with `overflow:hidden`, and never rely on `position:absolute` slide containers with fixed viewport heights."*
- **Code block save-to-file**: the per-block save button on code bubbles (shown once streaming finishes) writes the code verbatim as UTF-8 text to the shared system **Downloads** collection via `MediaStore.Downloads` — no permission needed (minSdk 29+) and no file picker, so the destination is fixed. Files are named `buddy_code_<yyyyMMdd_HHmmss>.<ext>` (extension derived from the block's language tag via `CodeFileNaming.kt`, `.txt` fallback for unknown/unlabeled blocks; the timestamp prevents collisions). There is no in-app "open saved file" follow-up and no custom-destination option; use the Files app or the share/downloads UI to move the file afterwards. Save success/failure are logged as `Save` events.

### Permission Requirements

| Permission | Purpose | Required For |
|------------|---------|--------------|
| **Internet** (`INTERNET`) | API calls and URL fetching | All AI, web search, and URL features |
| **Foreground service** (`FOREGROUND_SERVICE_CONNECTED_DEVICE`) | Keeps in-flight URL fetching, web search, or response streaming alive with an ongoing notification | Background-safe processing during a turn |
| **Notifications** (`POST_NOTIFICATIONS`) | Shows the ongoing foreground-service notification on Android 13+ | Processing status notification |
| **Network state** (`CHANGE_NETWORK_STATE`) | Declared for network-state handling/connectivity checks | Network state access |
| **Camera** | Not declared | Photo capture is delegated to the system camera app via a `FileProvider` URI, so Buddy does not request `CAMERA` |
| **Storage** | Not declared | File selection uses the Storage Access Framework (`OpenDocument`), which grants per-file access without a storage permission |

---

## Security Considerations

### API Key Storage

- **Encrypted at rest**: Keys are stored using `EncryptedSharedPreferences` with AES-256 GCM encryption, backed by Android Keystore
- **Not in DataStore**: Keys are kept separate from app settings — plaintext DataStore does not contain API keys
- **In-memory zeroing**: Key byte arrays are explicitly zeroed after use (`ByteArray.fill(0)`) to prevent memory scraping
- **Cache clearing**: In-memory key cache is cleared when the app enters background (`ON_STOP`)
- **Per-provider isolation**: Each provider's key is stored and retrieved independently
- **No cloud storage**: Keys never leave the device

### Data Privacy

- **Local Storage**: Conversations are stored locally on your device
- **API Transmission**: Messages are sent to your chosen AI provider
- **No Cloud Backup**: Chat sessions, session images, and API keys are explicitly excluded from Android cloud backup and device transfer (`backup_rules.xml` / `data_extraction_rules.xml`), so restores never produce chats with missing images or expose credentials

### Recommendations

- Do not share API keys publicly
- Use strong, unique API keys from providers
- Be cautious when sharing sensitive information with AI models
- Regularly review and rotate API keys if compromised

---

## Future Considerations

### Potential Enhancements

- [ ] PDF text extraction support
- [ ] Spreadsheet support (CSV, XLSX)
- [ ] Multi-file attachment support
- [ ] Text file preview functionality
- [ ] Drag-and-drop support
- [ ] Clipboard paste for images
- [ ] Animated image support
- [ ] Larger file size limits

---

**Last Updated**: v0.8.0

**Note**: These limitations are subject to change in future updates.
