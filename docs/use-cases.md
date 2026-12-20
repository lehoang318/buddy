# Buddy AI Assistant - Use Cases Guide

## Table of Contents

- [1. Providers Configuration](#1-providers-configuration)
- [2. Adding a Custom LLM Provider](#2-adding-a-custom-llm-provider)
- [3. Changing AI Models](#3-changing-ai-models)
  - [3.1 Switch to Another Model from Same Provider](#31-switch-to-another-model-from-same-provider)
  - [3.2 Switch to Model from Different Provider](#32-switch-to-model-from-different-provider)
- [4. Web Search Configuration](#4-web-search-configuration)
  - [4.1 Change Web Search Provider](#41-change-web-search-provider)
  - [4.2 Enable/Disable Web Search](#42-enabledisable-web-search)
- [5. First Time Startup](#5-first-time-startup)
- [6. Chat History & Sessions](#6-chat-history--sessions)
- [7. Working with the Conversation Area](#7-working-with-the-conversation-area)
- [8. Agentic Mode, Reasoning, Thoughts & Clarifying Questions](#8-agentic-mode-reasoning-thoughts--clarifying-questions)

---

## 1. Providers Configuration

<details>
  <summary>1. Providers Configuration</summary>

### Overview
Configure your AI provider, API keys, and model settings to get started with Buddy.

### Steps

#### Step 1: Access Providers
1. Open Buddy app
2. Tap the Buddy logo in the top bar to open the menu
3. Select "Providers" from the dropdown menu

![Providers menu screenshot placeholder]

#### Step 2: Choose Your AI Provider
1. In the "LLM Provider" section, tap the dropdown field
2. Select your preferred AI provider from the built-in list:
   - Fireworks AI
   - Ollama Cloud
   - OpenRouter
   - SiliconFlow
   - Together AI
3. Or tap "Add Provider..." to add a custom OpenAI-compatible provider

![Provider selection screenshot placeholder]

#### Step 3: Enter Your API Key
1. Tap the connect button (🔄 swap icon) next to the provider dropdown
2. In the dialog that opens, enter your API key
3. API keys typically look like: `sk-123abc456def789ghi`
4. Tap the eye icon to show/hide your key for verification
5. Tap "Connect" to test the connection and fetch available models

![API key entry screenshot placeholder]

#### Step 4: Select Your Model
1. Once connected, available models will appear in the "Default Model" dropdown
2. Choose your preferred model
3. Models with image icons support image processing (multimodal)

![Model selection screenshot placeholder]

#### Step 5: Configure AI Parameters (Optional)
AI parameters are configured in the **Parameters** screen (accessible from the Buddy logo menu). From Providers, tap back to return to chat, then open the menu and select "Parameters" to adjust:

1. Adjust the sliders for:
   - **Temperature**: Controls creativity (0.0 = factual, 1.0 = creative)
   - **Top-p**: Controls response diversity (0.1 = focused, 1.0 = diverse)
   - **Top-k**: Controls word variety (1 = very focused, 100 = more variety)

2. Use the info icon (i) for tooltips explaining each parameter

3. In the **System Message** field, customize the instructions sent to the assistant in both legacy and agentic modes (saved when you leave the field or tap back)

4. Toggle **Agentic mode** to let the model choose tools (`web_search`, `fetch_url`, `ask_user`); this switch saves immediately

5. Tap the reset (refresh) icon in the top bar to restore Temperature, Top-p, and Top-k to defaults

6. Parameters are saved automatically when you tap back

![AI parameters screenshot placeholder]

#### Step 6: Configure Web Search (Optional)
1. In the "Web Search Provider" section, select your provider:
   - **Exa** — Semantic search, content filtering
   - **LinkUp** — Agentic search, precise content retrieval
   - **Tavily** — AI-optimized, fast results
2. Tap the connect button (🔄 swap icon) next to the provider dropdown
3. In the dialog, enter your web search API key and tap "Connect"
4. Web search enables current information queries

![Web search configuration screenshot placeholder]

#### Step 7: Save Settings
1. Tap the back button to return to chat — model selection and web search settings are saved automatically
2. Buddy will use your chosen provider and model
3. You're now ready to start chatting!

![Save settings screenshot placeholder]

</details>

## 2. Adding a Custom LLM Provider

<details>
  <summary>2. Adding a Custom LLM Provider</summary>

### Overview
Add any OpenAI-compatible LLM provider that is not in the built-in list.

### When to Use This
- You have a self-hosted model (e.g., via Ollama, vLLM, LM Studio)
- Your provider is not in the built-in list
- You want to use a private or corporate endpoint

### Steps

#### Step 1: Open Providers
1. Tap the Buddy logo in the top bar
2. Select "Providers" from the menu

#### Step 2: Add Custom Provider
1. In the "LLM Provider" section, tap the dropdown
2. Scroll to the bottom and tap "Add Provider..."

#### Step 3: Enter Provider Details
1. **Name**: Enter a display name (e.g., "My Ollama Server")
2. **Base URL**: Enter the API endpoint (must be OpenAI-compatible, e.g., `https://my-server.com/v1`)
3. **API Key** (optional): Enter if your endpoint requires authentication

#### Step 4: Save and Connect
1. Tap "Add" — the provider appears in the dropdown
2. Select your new provider
3. Enter the API key if you didn't already
4. Tap the sync button (🔄) to fetch models and test the connection

#### Step 5: Select Model
1. Once connected, choose a model from the "Default Model" dropdown
2. Tap back to save

### Requirements
- The endpoint must support OpenAI-compatible `/chat/completions` and `/models` endpoints
- The endpoint must accept `Authorization: Bearer <api_key>` headers
- Streaming responses via Server-Sent Events (SSE) are supported

</details>

## 3. Changing AI Models

### Tips
- **Multimodal Models**: Image icons next to models' names indicate multimodal capability. A gray icon means the model does not support images.
- **Model Capabilities**: Some models are better at specific tasks (writing, coding, analysis)
- **Response Quality**: Try different models to find your preferred response style

### 3.1 Switch to Another Model from Same Provider

<details>
  <summary>3.1 Switch to Another Model from Same Provider</summary>

### Overview
Change to a different AI model while keeping the same AI provider.

### When to Use This
- You want to try a different model from the same provider
- You need a model with different capabilities (e.g., switch from text-only to image-capable)
- You want to compare responses from different models

### Steps

#### Method 1: Using Chat Screen Top Bar (Quick Switch)

1. **Open Chat Screen**
   - If not already on the chat screen, tap back button from any other screen to return to chat screen

2. **Access Model Selector**
   - Tap the current model name in the top bar
   - This shows all available models from your current provider

3. **Select New Model**
   - Scroll through the list of available models
   - Tap the model you want to switch to

4. **Confirmation**
   - The model name in the top bar updates immediately
   - A brief loading indicator may appear
   - You're now using the new model for all subsequent messages

![Chat screen model switch screenshot placeholder]

#### Method 2: Using Providers (For Provider-Specific Settings)

1. **Go to Providers**
   - Tap the Buddy logo → "Providers"

2. **Change Model**
   - In the "Default Model" dropdown, select a different model
   - This may show different parameter options depending on the model

3. **Adjust Parameters (Optional)**
   - Different models may have different optimal settings
   - Adjust temperature, top-p, and top-k as needed

4. **Save and Test**
   - Tap back to save
   - Send a test message to verify the new model works

![Providers model change screenshot placeholder]

</details>

### 3.2 Switch to Model from Different Provider

<details>
  <summary>3.2 Switch to Model from Different Provider</summary>

### Overview
Change to a completely different AI provider and model.

### When to Use This
- Your current provider isn't meeting your needs
- You want to try a different AI service entirely
- You have access to multiple providers and want to compare them

### Steps

#### Step 1: Go to Providers
1. Tap the Buddy logo in the top bar
2. Select "Providers" from the menu

#### Step 2: Change AI Provider
1. In the "LLM Provider" section, tap the dropdown
2. Select a different provider from the list
3. The available models will update based on the new provider

#### Step 3: Enter New API Key
1. If the new provider requires a different API key, tap the connect button (🔄 swap icon)
2. In the dialog, enter the new provider's API key
3. Tap "Connect" to test the connection and fetch models
4. Wait for the connection to be verified

#### Step 4: Select New Model
1. Once connected, choose a model from the "Default Model" dropdown
2. Note that different providers have different model names and capabilities

#### Step 5: Configure New Provider Settings
1. Adjust AI parameters as needed (they may work differently with different providers)
2. Some providers may have specific recommendations for optimal settings

#### Step 6: Test the New Provider
1. Tap back to save your settings
2. Send a test message to verify everything works
3. Compare responses with your previous provider if desired

### Provider Comparison Tips

#### OpenRouter
- **Strengths**: 400+ models from 60+ providers, great for experimentation
- **Best for**: Model experimentation, accessing niche models

#### Ollama Cloud
- **Strengths**: Privacy-focused, no data retention
- **Best for**: Privacy-conscious users, local model deployment

#### Fireworks AI / Together AI / SiliconFlow
- **Strengths**: Fast inference, open-source models, research-focused
- **Best for**: Coding, development, cost-effective inference

#### Custom Providers
- **Strengths**: Any OpenAI-compatible endpoint
- **Requirements**: Name, base URL, and optional API key
- **Best for**: Self-hosted models, private endpoints, specialized services

### Troubleshooting Provider Switches

#### Connection Issues
- Double-check your API key for the new provider
- Verify you have internet connection
- Some providers may have rate limits or maintenance periods
- For custom providers, ensure the base URL ends with `/v1` and supports `/chat/completions`

#### Model Not Available
- Not all models are available in all regions
- Some models may require specific API key permissions
- Try a different model or contact provider support

#### Parameter Differences
- Different providers may interpret parameters differently
- Start with default settings and adjust based on results
- Some providers may have recommended settings

</details>

## 4. Web Search Configuration

### 4.1 Change Web Search Provider

<details>
  <summary>Change Web Search Provider</summary>

### Overview
Switch between different web search services to find current information.

### When to Use This
- Your current web search provider isn't giving good results
- You want to try a different web search service
- You have access to multiple web search providers

### Steps

#### Step 1: Access Providers
1. Tap the Buddy logo in the top bar
2. Select "Providers" from the menu

#### Step 2: Navigate to Web Search Section
1. Scroll down to the "Web Search Provider" section
2. This section may be collapsed initially

#### Step 3: Select New Provider
1. Tap the dropdown in the "Web Search Provider" field
2. Choose from available providers:
   - **Exa** — Semantic search, content filtering
   - **LinkUp** — Agentic search, precise content retrieval
   - **Tavily** — AI-optimized, fast results

#### Step 4: Enter New API Key (if needed)
1. If the new provider requires an API key, tap the connect button (🔄 swap icon)
2. In the dialog, enter the API key (e.g., `tvly-...` for Tavily)
3. Tap "Connect" to save and verify the key

#### Step 5: Test Web Search
1. Go back to the chat screen
2. Enable web search with the globe icon in the bottom input bar (next to `+`)
3. Ask a current events question to test the new provider
4. Verify you're getting up-to-date information

### Provider Comparison

#### Exa
- **Strengths**: Powerful semantic search, content filtering
- **Best for**: Research, finding specific content
- **Cost**: Competitive pricing

#### LinkUp
- **Strengths**: Agentic search, precise content retrieval
- **Best for**: Privacy-focused users, targeted searches
- **Cost**: Competitive pricing

#### Tavily
- **Strengths**: Fast, reliable, good coverage, optimized for AI
- **Best for**: General web search needs
- **Cost**: Competitive pricing

### Web Search Best Practices

#### When to Use Web Search
- Questions about current events
- Weather queries
- Recent news or information
- Factual questions that may have changed

#### When Not to Use Web Search
- General knowledge questions (AI models already know these)
- Creative writing tasks
- Personal advice or opinions
- Questions about the past (AI models have historical knowledge)

</details>

### 4.2 Enable/Disable Web Search

<details>
  <summary>Enable/Disable Web Search</summary>

### Overview
Toggle web search on or off to control whether Buddy searches the internet for answers.

### When to Use This
- You want current information (enable web search)
- You want to save API costs (disable web search)
- You're asking about historical information (disable web search)
- You want faster responses (disable web search)

### Steps

#### Method 1: Using the Globe Icon (Quick Switch)

1. **Find the Toggle**
   - Look for the globe icon button in the bottom input bar next to the `+` button

2. **Toggle Web Search**
   - Tap the globe icon
   - **On**: The globe icon is highlighted
   - **Off**: The globe icon is gray
   - With no web search provider configured, the button is disabled

3. **Test the Setting**
   - Ask a question that benefits from web search
   - If enabled, Buddy will search the web for current information
   - If disabled, Buddy will use only its existing knowledge

![Web search toggle screenshot placeholder]

#### Method 2: Using Providers (Permanent Configuration)

1. **Go to Providers**
   - Tap the Buddy logo → "Providers"

2. **Configure Web Search**
   - In the "Web Search Provider" section, select your provider
   - Enter API key if required
   - This sets up web search capability

3. **Enable/Disable with the Globe Icon**
   - Use the globe icon in the input bar for temporary changes
   - Providers provide the underlying capability

### Understanding Web Search Behavior

#### When Web Search is Enabled
- **Current Information**: Buddy can answer questions about recent events
- **Weather**: Can provide current weather information
- **News**: Can access latest news and updates
- **Verification**: Can verify facts against current sources

#### When Web Search is Disabled
- **Existing Knowledge**: Buddy uses its training data (up to 2024 or earlier)
- **Faster Responses**: No internet lookup needed
- **No Current Info**: Cannot answer questions about very recent events
- **Lower Cost**: No web search API usage

### Cost Considerations

#### Web Search Costs
- **API Usage**: Each web search uses your web search API quota
- **Per Request**: Typically charged per search or per result
- **Legacy (non-agentic) mode**: Comparisons or multi-topic messages can trigger up to 3 parallel search API calls at once instead of 1
- **Agentic mode (default)**: Each `web_search` round can issue up to 3 provider queries, and the model may run up to 2 rounds per turn (up to 5 rounds in Deep research) — one message can consume multiple search API calls
- **Monthly Limits**: Some providers have monthly usage limits

#### When to Disable Web Search
- **Cost Saving**: If you're on a tight budget
- **Simple Questions**: For questions that don't need current info
- **Testing**: When testing AI capabilities without web influence
- **Offline Mode**: When you don't need current information

#### When to Enable Web Search
- **Current Events**: For questions about recent news or developments
- **Weather**: For current weather information
- **Verification**: To verify facts against current sources
- **Research**: For comprehensive research tasks

</details>

## 5. First Time Startup

<details>
  <summary>5. First Time Startup</summary>

### Overview
What to expect and how to proceed when opening Buddy for the first time.

### First Time Experience

#### Initial Screen
When you first open Buddy, you'll see:

1. **Welcome Message**: Brief introduction to Buddy
2. **Chat Interface**: Basic chat screen ready for use
3. **Limited Functionality**: Some features may be disabled
4. **Prompt to Configure**: Visual cues to guide you to settings

![First time startup screenshot placeholder]

#### Initial Limitations
When no providers are configured:

1. **Offline Mode**: The input field and send/attachment controls are disabled until you configure an LLM provider
2. **No Model Selection**: No model is available to chat with
3. **Web Search Disabled**: Cannot perform web searches
4. **File Attachments**: Attachment controls are disabled while offline; History is still available for viewing saved chats

#### What You'll See
- "Buddy is offline" indicator in the top bar
- Limited model options (if any)
- Disabled web search icon
- Providers prompt or icon

### Step-by-Step First Time Setup

#### Step 1: Recognize the Need for Configuration
- Look for "Buddy is offline" message
- Notice disabled features
- Find the settings prompt

#### Step 2: Access Providers
- Tap the Buddy logo in the top bar
- Select "Providers" from the menu
- This is your first configuration step

#### Step 3: Configure Your First Provider
- Choose an AI provider (OpenRouter recommended for beginners)
- Enter your API key
- Select your first model

#### Step 4: Test Basic Functionality
- Go back to chat screen
- Send a simple test message
- Verify Buddy responds correctly

#### Step 5: Optional Web Search Setup
- If you want current information capability
- Configure web search provider
- Enter web search API key

#### Step 6: Explore Features
- Try file attachments
- Test image capabilities (if available)
- Experiment with different questions

### Troubleshooting First Time Issues

#### Common Problems

##### "Buddy is offline" Persists
- **Check API Key**: Verify you entered it correctly
- **Internet Connection**: Ensure you have working internet
- **Provider Status**: The provider's servers might be down
- **API Key Validity**: Your key might be expired or invalid

##### No Models Available
- **Provider Connection**: Verify the provider is connected
- **API Key Permissions**: Your key might not have model access
- **Provider Issues**: The provider's API might be experiencing issues
- **Try Different Provider**: Some providers work better than others

##### Web Search Not Working
- **API Key**: Verify your web search API key
- **Provider Selection**: Ensure you selected a valid provider
- **Internet Connection**: Web search requires internet
- **Provider Limits**: You might have reached usage limits

##### App Crashes or Freezes
- **Restart App**: Close and reopen Buddy
- **Check Connection and Settings**: Verify internet access, API key, and provider configuration
- **Update App**: Make sure you have the latest version
- **Device Compatibility**: Verify your device meets requirements

#### Solutions

##### Verify API Key
1. Go to your provider's website
2. Check your API key in account settings
3. Copy and paste carefully (avoid extra spaces)
4. Test with a simple key first

##### Test Internet Connection
1. Open a web browser
2. Visit any website to verify connectivity
3. Check if other apps can access the internet
4. Try connecting to different networks if needed

##### Try Alternative Providers
1. Start with OpenRouter (most model variety)
2. If issues persist, try Ollama Cloud or SiliconFlow
3. Consider custom providers if you have a private endpoint
4. Contact provider support if problems continue

##### Contact Support
1. Use the "About" screen to find contact information
2. Check the GitHub repository for issues and solutions
3. Look for community forums or discussion groups
4. Provide detailed information about your issue

### First Time Tips

#### Start Simple
- Begin with basic questions to test functionality
- Gradually try more complex queries
- Test different features one at a time

#### Keep Notes
- Record which providers and models work best for you
- Note any settings that produce good results
- Track any issues and their solutions

#### Explore Gradually
- Don't try to configure everything at once
- Master basic chat before exploring advanced features
- Take time to understand each setting's impact

#### Note Your Preferences
- If you find good configurations, note them down
- Some providers may have different optimal settings
- You can always reset and start over

### What to Expect After Setup

#### Normal Operation
- Buddy responds to your messages
- Model selection works as expected
- Web search functions when enabled
- File attachments work properly

#### Performance Indicators
- Response times vary by model and provider
- Web search adds slight delay when enabled
- Image processing may take longer
- Complex queries may take more time

#### Quality Expectations
- Response quality depends on your chosen model
- Different providers produce different styles
- Web search results depend on the provider's capabilities
- Your questions and prompts affect results

</details>

## 6. Chat History & Sessions

<details>
  <summary>6. Chat History &amp; Sessions</summary>

### Overview
Conversations are saved automatically after every finished reply, so nothing is lost when the app closes. Use the History screen to revisit, organize, and clean up saved chats.

### When to Use This
- You closed the app and want to continue where you left off
- You want to look up an older conversation
- You want to organize or delete old chats

### Steps

#### Step 1: Open History
1. Tap the Buddy logo in the top bar
2. Select "History" from the menu

#### Step 2: Find a Session
- Use the time filter chips (All / 7 / 30 days) — filtering is based on when the chat was last updated
- Tap tag chips to filter by topic (e.g. Technology, Health); multiple tags combine with AND
- Each row shows the title (derived from your first message), date, and topic tags

#### Step 3: Resume or Delete
- Tap a row to resume that conversation (the current chat is saved first)
- Check rows and tap "Delete selected" to bulk-delete
- Sessions are capped at 100; the oldest are removed first

### Automatic Deletion
1. In History, enable the "Auto-delete" toggle
2. If chats older than 30 days exist, confirm the "Delete Old Chats?" dialog
3. While enabled, the purge also runs on every app startup
4. Chats you keep using are re-aged on every save, so they stay safe

### Notes
- The most recent session reopens automatically on launch; tap "New Chat" to start fresh
- Failed turns are saved too (the assistant bubble shows the error), so you can retry after resuming
- Image attachments in saved sessions are restored from app-private storage; deleting a chat removes its images

</details>

## 7. Working with the Conversation Area

<details>
  <summary>7. Working with the Conversation Area</summary>

### Overview
Buddy renders assistant answers as stacked segment bubbles — prose and fenced code blocks are separated so each code block is easier to read and reuse. The split is visual only; the saved conversation keeps the full unsplit text.

### Reading Responses
- Prose segments render as Markdown (tables, lists, links)
- Fenced code blocks become their own wider bubble, labeled with the language when provided
- While a response streams, the last segment shows a glowing border and blinking cursor; Markdown formatting settles once the reply finishes

### Per-Block Actions (available once streaming finishes)
- **Copy** (all code blocks): copies the code verbatim
- **Save** (all code blocks): writes the code to your Downloads as `buddy_code_<timestamp>.<ext>` — no permission prompt, no file picker
- **Preview**:
  - Markdown blocks open an in-app preview dialog
  - HTML blocks open in your system browser (JS and network work; the page runs from an opaque origin)

### Message Tools
- Every message with text content has a copy icon next to its timestamp
- When the conversation overflows the screen, previous/next arrows appear in the input bar to jump between your messages (long-press for very first/last)

### Removing an Exchange
You can remove a single question-answer exchange from the conversation:

1. Long-press the **padding/edge** of a question bubble or a response bubble (long-pressing the text itself still selects text)
2. Confirm the "Remove exchange?" dialog
3. That pair is removed — the question, the response (including its thoughts, search pills, and clarifying Q&A), and the summary Buddy had learned from it, so future replies no longer see that exchange

Notes:
- Removal is disabled while a response is streaming, an image is processing, or a clarifying question is waiting for your answer
- If you remove every exchange, the chat becomes empty: it disappears from History, but if you send another message right away the same chat continues under its original title
- An empty chat is deleted (with its image files) when you leave the app, start a new chat, or resume another session — so only intentional removals are kept

</details>

## 8. Agentic Mode, Reasoning, Thoughts & Clarifying Questions

<details>
  <summary>8. Agentic Mode, Reasoning, Thoughts &amp; Clarifying Questions</summary>

### Agentic Mode

Agentic mode lets the model choose its own tools during a turn. It is **enabled by default**.

- **Toggle on Android**: tap the Buddy logo → **Agentic mode** (a checkmark indicates it is on), or use the **Agentic mode** switch on the **Parameters** screen. The switch persists across launches.
- **Tools**: `web_search` (current information), `fetch_url` (read a URL), and `ask_user` (clarifying questions).
- **Legacy mode**: when agentic mode is off, web search uses a separate prompt-plan query generation call before the main response; tools, thoughts, and clarifying questions are unavailable.
- **CLI**: use `/agent` to toggle agentic mode (the CLI starts with the default from `agentic.xml`).

### Reasoning Levels

The reasoning button sits at the right of the input bar next to Send and cycles through levels when tapped:

| Level | Icon | Notes |
|---|---|---|
| Low | `Counter0` | Dimmed; least reasoning effort |
| High | `Counter1` | Highlighted; standard reasoning effort |
| Deep research | `AllInclusive` | Only selectable when **web search and agentic mode are both on**; allows up to 5 web-search rounds per turn instead of 2 |

- Toggling web search or agentic mode off demotes Deep research back to High.
- A short toast announces when Deep research is selected.
- Providers send the same wire parameters for High and Deep research; only the agentic search-round cap differs. Non-reasoning models ignore the parameter.
- **CLI**: use `/reasoning` to cycle Low → High → Deep research (when available) → Low.

### Thoughts

In agentic mode, the model's reasoning appears in a collapsible **Thoughts** card on the assistant bubble:

- While streaming, thoughts render as raw text with a preview gradient; once reasoning stops, they render as Markdown.
- Thoughts are captured from provider reasoning deltas and inline `<think>...</think>` blocks; pre-tool prose is moved into the card.
- The card has a copy button and word count, and is saved with the chat session. Non-reasoning models produce no thoughts card.

### Clarifying Questions

When a request has multiple plausible readings, the model can call `ask_user` during an agentic turn:

- The question appears as a standalone assistant bubble with up to 4 suggested-answer pills, one per line, plus a **Skip** row.
- Tap a suggestion, or type an answer in the input bar while the question is pending; the answer appears as a normal user bubble.
- Skipping tells the model no answer was provided (shown as `(skipped)`).
- The model resumes in the same turn after receiving the answer. Multiple questions can appear in one turn, and the **Skip** pill row disappears once answered.

</details>

---

**Note**: Screenshots will be added to illustrate each step. The placeholders indicate where visual guidance will be inserted to help users understand each process better.

**Tip**: When adding screenshots, consider showing:
- Before and after states for toggles
- Dropdown menus expanded
- Error messages and their solutions
- Success indicators and confirmations
