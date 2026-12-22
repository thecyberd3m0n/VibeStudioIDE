package com.vibestudio.app.chat.session;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;

import com.vibestudio.app.chat.agents.Agent;
import com.vibestudio.app.chat.agents.AgentScanner;
import com.vibestudio.app.chat.agents.AgentToolPolicy;
import com.vibestudio.app.chat.compressor.HistoryCompressor;
import com.vibestudio.app.chat.history.ChatHistoryStore;
import com.vibestudio.app.chat.history.ChatSessionRecord;
import com.vibestudio.app.chat.instructions.InstructionsLoader;
import com.vibestudio.app.chat.model.AiResponse;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.chat.model.ToolResult;
import com.vibestudio.app.chat.prompt.ToolProtocolPrompt;
import com.vibestudio.app.chat.router.AiRouter;
import com.vibestudio.app.chat.safety.PermissionPromptManager;
import com.vibestudio.app.chat.safety.WorkspaceBoundaryGuard;
import com.vibestudio.app.chat.safety.WorkspaceChangesetTracker;
import com.vibestudio.app.chat.session.AgentLoopController.StepResult;
import com.vibestudio.app.chat.skills.Skill;
import com.vibestudio.app.chat.skills.SkillScanner;
import com.vibestudio.app.chat.tool.ToolExecutionManager;
import com.vibestudio.app.mcp.AutomatorMcpServer;
import com.vibestudio.app.mcp.McpClientManager;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.service.LogViewerService;
import com.vibestudio.app.service.McpService;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public class ChatSession {

    private static final String TAG = "ChatSession";
    private static final String GENERIC_ASSISTANT_SENDER = "Assistant";
    private static final int MAX_TITLE_CHARS = 80;
    public static final int MAX_INPUT_CHARS = 10000;
    public static final String INTERRUPTED_TOOL_RESULT_TEXT = "No result was recorded for this call (the run was interrupted).";

    public interface OnChatMessageListener {
        void onMessageAdded(ChatMessage message);
        void onResponseLoading(boolean isLoading);
    }

    private final String mId;
    private String mTitle;
    private String mWorkspacePath;
    private final long mCreatedAt;
    private final List<ChatMessage> mMessages = new ArrayList<>();
    private final List<ChatSessionRecord.Permission> mPermissions = new ArrayList<>();
    private final List<OnChatMessageListener> mListeners = new ArrayList<>();
    private final Handler mMainHandler = new Handler(Looper.getMainLooper());

    private final McpClientManager mMcpClientManager;
    private final ToolExecutionManager mToolExecutionManager;
    private final AiRouter mAiRouter;
    private final ChatHistoryStore mHistoryStore;
    private WorkspaceChangesetTracker mChangesetTracker;

    private volatile boolean mPersisted;
    private volatile ChatSessionRecord.Status mStatus = ChatSessionRecord.Status.IDLE;
    private String mLastToolName;
    private String mLastProvider;
    private String mLastModel;
    private final AgentLoopController mAgentLoop = new AgentLoopController();
    private boolean mIsLoading = false;
    private boolean mIsAgentLoopRunning = false;
    private volatile boolean mStopRequested = false;
    // Agent invoked via /agent-name in the latest user message; applies to that whole turn (including tool loops).
    private volatile Agent mActiveAgent;

    public ChatSession() {
        this(null);
    }

    public ChatSession(String workspacePath) {
        this(workspacePath, AiRouter.getInstance(), null);
    }

    /** Allows tests to supply an isolated router with scripted providers. */
    public ChatSession(String workspacePath, AiRouter aiRouter) {
        this(workspacePath, aiRouter, null);
    }

    public ChatSession(String workspacePath, AiRouter aiRouter, ChatHistoryStore historyStore) {
        this.mId = UUID.randomUUID().toString();
        this.mCreatedAt = System.currentTimeMillis();
        this.mWorkspacePath = workspacePath;
        this.mMcpClientManager = new McpClientManager();
        this.mMcpClientManager.setWorkspacePath(workspacePath);
        this.mToolExecutionManager = new ToolExecutionManager(this.mMcpClientManager);
        this.mAiRouter = aiRouter != null ? aiRouter : AiRouter.getInstance();
        this.mHistoryStore = historyStore;
        this.mPersisted = false;

        this.mMcpClientManager.setOnSkillLoadedListener(skills -> {
            if (mHistoryStore != null && mPersisted) {
                mHistoryStore.updateLoadedSkills(mId, skills);
            }
        });

        String welcomeMsg = "Hello! Welcome to VibeStudio. How can I assist you?";
        this.mMessages.add(new ChatMessage(GENERIC_ASSISTANT_SENDER, welcomeMsg, false));
    }

    private ChatSession(ChatSessionRecord.LoadedSession loaded, AiRouter aiRouter, ChatHistoryStore historyStore) {
        ChatSessionRecord rec = loaded.getSession();
        this.mId = rec.getId();
        this.mTitle = rec.getTitle();
        this.mWorkspacePath = rec.getWorkspacePath();
        this.mCreatedAt = rec.getCreatedAt();
        this.mLastToolName = rec.getLastToolName();
        this.mLastProvider = rec.getLastProvider();
        this.mLastModel = rec.getLastModel();
        this.mStatus = rec.getStatus();
        this.mMcpClientManager = new McpClientManager();
        this.mMcpClientManager.setWorkspacePath(this.mWorkspacePath);
        this.mMcpClientManager.restoreLoadedSkills(rec.getLoadedSkills());
        this.mToolExecutionManager = new ToolExecutionManager(this.mMcpClientManager);
        this.mAiRouter = aiRouter != null ? aiRouter : AiRouter.getInstance();
        this.mHistoryStore = historyStore;
        this.mPersisted = true;

        this.mMessages.addAll(loaded.getMessages());
        this.mPermissions.addAll(loaded.getPermissions());

        if (rec.getActiveAgentName() != null && !rec.getActiveAgentName().trim().isEmpty()) {
            this.mActiveAgent = AgentScanner.findAgent(this.mWorkspacePath, rec.getActiveAgentName());
        }

        this.mMcpClientManager.setOnSkillLoadedListener(skills -> {
            if (mHistoryStore != null && mPersisted) {
                mHistoryStore.updateLoadedSkills(mId, skills);
            }
        });
    }

    /**
     * Reconstructs a persisted session from SQLite, including messages, attachments, permissions,
     * loaded skills, and workspace changesets. If the previous run crashed mid-turn ({@code RUNNING}),
     * any orphaned tool calls are healed and the session status transitions to {@code INTERRUPTED}.
     */
    public static ChatSession restore(Context context, ChatSessionRecord.LoadedSession loaded,
                                      ChatHistoryStore historyStore, AiRouter aiRouter) {
        if (loaded == null || loaded.getSession() == null) return null;
        ChatSession session = new ChatSession(loaded, aiRouter, historyStore);

        if (historyStore != null) {
            WorkspaceChangesetTracker tracker = session.createPersistentChangesetTracker(context);
            for (ChatSessionRecord.ChangesetEntry entry : loaded.getChangesets()) {
                tracker.restoreRecord(new WorkspaceChangesetTracker.FileChangeRecord(
                        entry.getFilePath(), entry.getChangeType(), new File(entry.getBackupPath())));
            }
            session.mChangesetTracker = tracker;
        }

        if (session.mStatus == ChatSessionRecord.Status.RUNNING) {
            session.recoverInterruptedTurn();
        }
        return session;
    }

    public String getId() {
        return mId;
    }

    public String getTitle() {
        return mTitle;
    }

    public long getCreatedAt() {
        return mCreatedAt;
    }

    public String getWorkspacePath() {
        return mWorkspacePath;
    }

    public ChatSessionRecord.Status getStatus() {
        return mStatus;
    }

    public boolean wasInterrupted() {
        return mStatus == ChatSessionRecord.Status.INTERRUPTED;
    }

    public boolean isPersisted() {
        return mPersisted;
    }

    public String getLastProvider() {
        return mLastProvider;
    }

    public String getLastModel() {
        return mLastModel;
    }

    public synchronized List<ChatSessionRecord.Permission> getPermissions() {
        return Collections.unmodifiableList(new ArrayList<>(mPermissions));
    }

    public void setWorkspacePath(String workspacePath) {
        this.mWorkspacePath = workspacePath;
        if (this.mMcpClientManager != null) {
            this.mMcpClientManager.setWorkspacePath(workspacePath);
        }
        if (mHistoryStore != null && mPersisted) {
            mHistoryStore.updateWorkspacePath(mId, workspacePath);
        }
    }

    public synchronized WorkspaceChangesetTracker getChangesetTracker(Context context) {
        if (mChangesetTracker == null) {
            if (mHistoryStore != null) {
                mChangesetTracker = createPersistentChangesetTracker(context);
            } else if (context != null) {
                mChangesetTracker = new WorkspaceChangesetTracker(context);
            }
        }
        return mChangesetTracker;
    }

    private WorkspaceChangesetTracker createPersistentChangesetTracker(Context context) {
        return WorkspaceChangesetTracker.forBackupDir(
                context,
                mHistoryStore.getSessionBackupDir(mId),
                new WorkspaceChangesetTracker.Listener() {
                    @Override
                    public void onChangeRecorded(WorkspaceChangesetTracker.FileChangeRecord record) {
                        if (mPersisted && record != null && record.getBackupFile() != null) {
                            mHistoryStore.upsertChangesetEntry(mId, record.getFilePath(),
                                    record.getChangeType(), record.getBackupFile().getAbsolutePath());
                        }
                    }

                    @Override
                    public void onChangeRemoved(String filePath) {
                        if (mPersisted) {
                            mHistoryStore.deleteChangesetEntry(mId, filePath);
                        }
                    }

                    @Override
                    public void onCleared() {
                        if (mPersisted) {
                            mHistoryStore.clearChangesets(mId);
                        }
                    }
                });
    }

    public synchronized List<ChatMessage> getMessages() {
        return new ArrayList<>(mMessages);
    }

    public synchronized boolean isLoading() {
        return mIsLoading;
    }

    public McpClientManager getMcpClientManager() {
        return mMcpClientManager;
    }

    public AgentLoopController getAgentLoop() {
        return mAgentLoop;
    }

    public boolean isStopRequested() {
        return mStopRequested;
    }

    /** Slash-command entries: user-invocable skills, plus user-invocable agents (shown as "[agent]") not shadowed by a skill. */
    public List<Skill> getAvailableSkills() {
        List<Skill> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Skill skill : SkillScanner.scanSkills(mWorkspacePath)) {
            if (skill.isUserInvocable()) {
                result.add(skill);
                names.add(skill.getName().toLowerCase());
            }
        }
        for (Agent agent : AgentScanner.scanAgents(mWorkspacePath)) {
            if (agent.isUserInvocable() && names.add(agent.getName().toLowerCase())) {
                result.add(new Skill(agent.getName(), "[agent] " + agent.getDescription(), agent.getInstructions(), agent.getSourcePath()));
            }
        }
        return result;
    }

    public Agent getActiveAgent() {
        return mActiveAgent;
    }

    public Skill resolveSkill(String slashCommandOrName) {
        if (slashCommandOrName == null) return null;
        String name = slashCommandOrName.trim();
        if (name.startsWith("/")) {
            name = name.substring(1);
        }
        name = name.toLowerCase();
        for (Skill skill : SkillScanner.scanSkills(mWorkspacePath)) {
            if (skill.isUserInvocable() && skill.getName().equalsIgnoreCase(name)) {
                return skill;
            }
        }
        return null;
    }

    public void stopAgentExecution() {
        LogViewerService.getInstance().i(TAG, "Agent execution stop requested by user.");
        new Thread(new Runnable() { @Override public void run() { AutomatorMcpServer.endSessionIfActive(); } }, "automator-end").start();

        mStopRequested = true;
        synchronized (this) {
            mIsLoading = false;
            mStatus = ChatSessionRecord.Status.STOPPED;
        }
        persistStatus(ChatSessionRecord.Status.STOPPED);
        notifyLoading(false);
    }

    public void stopGeneration() {
        stopAgentExecution();
    }

    public synchronized void addListener(OnChatMessageListener listener) {
        if (listener != null && !mListeners.contains(listener)) {
            mListeners.add(listener);
        }
    }

    public synchronized void removeListener(OnChatMessageListener listener) {
        mListeners.remove(listener);
    }

    public void sendMessage(final Context context, final String userText) {
        addUserMessage(context, userText, null);
    }

    public void sendMessage(final Context context, final String userText, final List<ChatAttachment> attachments) {
        addUserMessage(context, userText, attachments);
    }

    /** Continues a session that was interrupted by a crash/kill without requiring a new user prompt. */
    public void resumeInterrupted(final Context context) {
        synchronized (this) {
            if (mIsLoading) return;
            mIsLoading = true;
            mStatus = ChatSessionRecord.Status.RUNNING;
        }
        persistStatus(ChatSessionRecord.Status.RUNNING);
        AutomatorMcpServer.resumeIfActive();
        mStopRequested = false;
        notifyLoading(true);
        startAgentLoop(context);
    }

    public void retry(final Context context) {
        boolean removedError = false;
        synchronized (this) {
            if (mIsLoading) return;
            if (!mMessages.isEmpty()) {
                ChatMessage last = mMessages.get(mMessages.size() - 1);
                if (last.isError() || last.getType() == ChatMessage.MessageType.ERROR) {
                    mMessages.remove(mMessages.size() - 1);
                    removedError = true;
                }
            }
            mIsLoading = true;
            mStatus = ChatSessionRecord.Status.RUNNING;
        }
        if (mHistoryStore != null && mPersisted) {
            if (removedError) {
                mHistoryStore.deleteLastErrorMessage(mId);
            }
            mHistoryStore.updateStatus(mId, ChatSessionRecord.Status.RUNNING);
        }
        AutomatorMcpServer.resumeIfActive();

        mStopRequested = false;
        notifyLoading(true);
        startAgentLoop(context);
    }

    public void addUserMessage(final Context context, final String userText) {
        addUserMessage(context, userText, null);
    }

    public void addUserMessage(final Context context, final String userText, final List<ChatAttachment> attachments) {
        if (userText == null || userText.trim().isEmpty()) return;

        McpService.ensureStarted();
        mStopRequested = false;
        AutomatorMcpServer.resumeIfActive();

        String messageToStore = userText;
        if (messageToStore.length() > MAX_INPUT_CHARS) {
            messageToStore = messageToStore.substring(0, MAX_INPUT_CHARS);
        }
        Agent newActiveAgent = null;
        String trimmed = userText.trim();
        if (trimmed.startsWith("/")) {
            int spaceIdx = trimmed.indexOf(" ");
            String cmdName = spaceIdx > 0 ? trimmed.substring(1, spaceIdx) : trimmed.substring(1);
            cmdName = cmdName.toLowerCase().trim();

            Skill matchedSkill = resolveSkill(cmdName);
            Agent matchedAgent = matchedSkill == null ? AgentScanner.findAgent(mWorkspacePath, cmdName) : null;

            if (matchedSkill != null) {
                mMcpClientManager.markSkillLoaded(matchedSkill.getName());
            } else if (matchedAgent != null && matchedAgent.isUserInvocable()) {
                newActiveAgent = matchedAgent;
            } else if (mMcpClientManager.isRegisteredServer(cmdName)) {
                mMcpClientManager.markSkillLoaded(cmdName);
            }
        }
        mActiveAgent = newActiveAgent;

        ChatMessage userMsg = (attachments != null && !attachments.isEmpty())
                ? new ChatMessage("User", messageToStore, true, attachments)
                : new ChatMessage("User", messageToStore, true);

        boolean firstPersist = false;
        List<ChatMessage> initialMessages = null;
        List<ChatSessionRecord.Permission> initialPermissions = null;
        List<WorkspaceChangesetTracker.FileChangeRecord> initialChangesets = null;
        ChatSessionRecord initialRecord = null;

        synchronized (this) {
            mMessages.add(userMsg);
            mIsLoading = true;
            mStatus = ChatSessionRecord.Status.RUNNING;
            if (mTitle == null || mTitle.isEmpty()) {
                mTitle = deriveTitle(messageToStore);
            }
            if (mHistoryStore != null && !mPersisted) {
                mPersisted = true;
                firstPersist = true;
                initialMessages = new ArrayList<>(mMessages);
                initialPermissions = new ArrayList<>(mPermissions);
                initialChangesets = mChangesetTracker != null ? mChangesetTracker.getChanges() : null;
                initialRecord = buildSessionRecordLocked();
            }
        }

        if (mHistoryStore != null) {
            if (firstPersist) {
                mHistoryStore.saveSessionWithInitialState(initialRecord, initialMessages, initialPermissions, initialChangesets);
            } else {
                mHistoryStore.appendMessage(mId, userMsg);
                mHistoryStore.updateActiveAgent(mId, newActiveAgent != null ? newActiveAgent.getName() : null);
                mHistoryStore.updateStatus(mId, ChatSessionRecord.Status.RUNNING);
            }
        }

        notifyMessageAdded(userMsg);
        notifyLoading(true);
        startAgentLoop(context);
    }

    private void startAgentLoop(final Context context) {
        synchronized (this) {
            if (mIsAgentLoopRunning) {
                LogViewerService.getInstance().i(TAG, "Agent loop is already active. Interjected message will be picked up on next turn.");
                return;
            }
            mIsAgentLoopRunning = true;
        }
        mLastToolName = null;
        if (mHistoryStore != null && mPersisted) {
            mHistoryStore.updateLastTool(mId, null);
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    mAgentLoop.run(
                            loop -> runTurn(context),
                            () -> mStopRequested,
                            () -> postErrorResponse("Stopped after " + mAgentLoop.getMaxTurns()
                                    + " agent turns without finishing. Send a message to continue."),
                            error -> postErrorResponse("Error: " + error.getMessage()));
                } finally {
                    synchronized (ChatSession.this) {
                        mIsAgentLoopRunning = false;
                        mIsLoading = false;
                    }
                    notifyLoading(false);
                }
            }
        }, "chat-agent-loop").start();
    }

    private static final int MAX_TIMEOUT_RETRIES = 3;

    private static boolean isTimeout(AiResponse r) {
        if (r == null || r.isSuccess()) return false;
        String m = r.getErrorMessage();
        if (m == null) return false;
        m = m.toLowerCase();
        return m.contains("timeout") || m.contains("timed out");
    }

    private StepResult runTurn(final Context context) {
        if (mStopRequested) {
            postAssistantResponse("⏹️ Operation stopped by user.");
            return StepResult.FINISHED;
        }

        mAiRouter.loadActiveProvider(context);
        String apiKey = mAiRouter.getActiveApiKey(context);
        if (apiKey == null || apiKey.isEmpty()) {
            LogViewerService.getInstance().w(TAG, "No API key configured for active provider.");
            postErrorResponse("API Key is not configured. Please connect a model provider in Settings → Models.");
            return StepResult.FINISHED;
        }
        String activeProviderName = mAiRouter.getActiveProviderName();
        String activeModelName = mAiRouter.getActiveModelName(activeProviderName);
        if (!Objects.equals(mLastProvider, activeProviderName) || !Objects.equals(mLastModel, activeModelName)) {
            mLastProvider = activeProviderName;
            mLastModel = activeModelName;
            if (mHistoryStore != null && mPersisted) {
                mHistoryStore.updateLastModel(mId, activeProviderName, activeModelName);
            }
        }

        List<ChatMessage> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(mMessages);
        }
        final int snapshotSize = snapshot.size();

        // Apply automatic token history compression rule before sending payload
        snapshot = HistoryCompressor.compressIfNeeded(snapshot);

        Agent activeAgent = mActiveAgent;
        AgentToolPolicy toolPolicy = new AgentToolPolicy(activeAgent != null ? activeAgent.getTools() : null);
        boolean nativeTools = mAiRouter.usesNativeTools(activeProviderName, activeModelName);
        boolean parallelCalls = mAiRouter.usesParallelToolCalls(activeProviderName, activeModelName);

        LogViewerService.getInstance().i(TAG, "Generating content via " + activeProviderName + " using selected model: " + activeModelName
                + " (" + (nativeTools ? "native tools" + (parallelCalls ? ", parallel calls" : "") : "text tool protocol") + ")");
        AiResponse response = mAiRouter.generateContent(context, apiKey,
                buildSystemInstruction(context, nativeTools, parallelCalls, activeAgent), snapshot,
                nativeTools ? declaredTools(toolPolicy) : null);

        // Timeout: retry up to 3 times; if still failing, compress the history and try once more.
        for (int attempt = 1; attempt <= MAX_TIMEOUT_RETRIES && isTimeout(response) && !mStopRequested; attempt++) {
            LogViewerService.getInstance().w(TAG, "Request timed out; retry " + attempt + "/" + MAX_TIMEOUT_RETRIES);
            response = mAiRouter.generateContent(context, apiKey,
                    buildSystemInstruction(context, nativeTools, parallelCalls, activeAgent), snapshot,
                    nativeTools ? declaredTools(toolPolicy) : null);
        }
        if (isTimeout(response) && !mStopRequested) {
            LogViewerService.getInstance().w(TAG, "Still timing out after " + MAX_TIMEOUT_RETRIES + " retries; compressing context and continuing.");
            snapshot = HistoryCompressor.compress(snapshot);
            response = mAiRouter.generateContent(context, apiKey,
                    buildSystemInstruction(context, nativeTools, parallelCalls, activeAgent), snapshot,
                    nativeTools ? declaredTools(toolPolicy) : null);
        }

        // The API refused the declared tools: ask again with the text protocol (prompt rebuilt with the schemas
        // and call format) and, if that works, remember to use it for this model.
        if (nativeTools && !response.isSuccess() && response.getStatusCode() == 400 && !mStopRequested) {
            LogViewerService.getInstance().w(TAG, "Request with native tools rejected (HTTP 400); retrying with the text tool protocol.");
            AiResponse textResponse = mAiRouter.generateContent(context, apiKey,
                    buildSystemInstruction(context, false, false, activeAgent), snapshot, null);
            if (textResponse.isSuccess()) {
                mAiRouter.markNativeToolsUnsupported(context, activeProviderName, activeModelName);
                response = textResponse;
                parallelCalls = false;
            }
        }

        if (mStopRequested) {
            postAssistantResponse("⏹️ Operation stopped by user.");
            return StepResult.FINISHED;
        }

        if (!response.isSuccess()) {
            LogViewerService.getInstance().w(TAG, "AI Provider (" + activeProviderName + " / " + activeModelName + ") error: " + response.getErrorMessage());
            postErrorResponse(response.getErrorMessage());
            return StepResult.FINISHED;
        }

        String reasoningContent = response.getReasoningContent();
        String rawReply = response.getContent() != null ? response.getContent() : "";

        if (rawReply.trim().isEmpty() && response.getToolCalls().isEmpty()) {
            LogViewerService.getInstance().w(TAG, "Received empty response content from " + activeProviderName);
            postErrorResponse("Error: Received empty response from " + activeProviderName + ". Please tap Retry below.");
            return StepResult.FINISHED;
        }

        if (rawReply.startsWith("Error:")) {
            postErrorResponse(rawReply);
            return StepResult.FINISHED;
        }

        if ((reasoningContent == null || reasoningContent.trim().isEmpty()) && rawReply.contains("{")) {
            int jsonIdx = rawReply.indexOf("{");
            String preceding = rawReply.substring(0, jsonIdx).trim();
            if (!preceding.isEmpty()) {
                reasoningContent = preceding;
            }
        }

        if (reasoningContent != null && !reasoningContent.trim().isEmpty()) {
            postReasoningMessage(activeProviderName, activeModelName, reasoningContent.trim());
        }

        // 1. Tool call parsing. Every call in the reply is run in order when the model supports parallel calls,
        // otherwise only the first; the rest are reported back as skipped so the model can re-issue them.
        String turnId = UUID.randomUUID().toString();
        List<TurnCall> parsedCalls = new ArrayList<>();
        if (nativeTools && !response.getToolCalls().isEmpty()) {
            for (AiResponse.ToolCall nativeCall : response.getToolCalls()) {
                parsedCalls.add(new TurnCall(nativeCall.getId(), nativeCall.getCall(), nativeCall.getState(), nativeCall.getStateKind(), turnId));
            }
        } else {
            for (JSONObject textCall : ToolExecutionManager.parseToolCalls(rawReply)) {
                parsedCalls.add(new TurnCall("call_" + UUID.randomUUID().toString().replace("-", "").substring(0, 24), textCall, null, null, turnId));
            }
        }
        if (!parsedCalls.isEmpty()) {
            int allowed = parallelCalls ? AgentLoopController.MAX_PARALLEL_TOOL_CALLS : 1;
            if (parsedCalls.size() > allowed) {
                LogViewerService.getInstance().w(TAG, parsedCalls.size() + " tool calls in one reply; running " + allowed + ", skipping the rest.");
            }
            WorkspaceChangesetTracker tracker = context != null ? getChangesetTracker(context) : null;
            for (int i = 0; i < Math.min(allowed, parsedCalls.size()); i++) {
                ToolExecutionManager.PreparedToolCall prep;
                try {
                    prep = mToolExecutionManager.prepareToolCall(context, parsedCalls.get(i).call, mWorkspacePath, tracker);
                } catch (Exception e) {
                    String errorMsg = "Error: " + e.getMessage();
                    LogViewerService.getInstance().e(TAG, errorMsg);
                    postToolStatusMessage(rawReply, ChatMessage.MessageType.ERROR, "tool", null);
                    ChatMessage modelCallMsg = new ChatMessage(GENERIC_ASSISTANT_SENDER, rawReply, false,
                            ChatMessage.MessageType.TOOL_CALL, "tool", null).withModel(activeProviderName, activeModelName);
                    ChatMessage toolResultMsg = new ChatMessage("System Tool", errorMsg, true,
                            ChatMessage.MessageType.ERROR, "tool", null);
                    synchronized (ChatSession.this) {
                        mMessages.add(modelCallMsg);
                        mMessages.add(toolResultMsg);
                        mIsLoading = false;
                        mStatus = ChatSessionRecord.Status.ERROR;
                    }
                    persistMessages(Arrays.asList(modelCallMsg, toolResultMsg));
                    persistStatus(ChatSessionRecord.Status.ERROR);
                    notifyMessageAdded(modelCallMsg);
                    notifyMessageAdded(toolResultMsg);
                    notifyLoading(false);
                    return StepResult.FINISHED;
                }
                if (runToolCall(context, prep, parsedCalls.get(i), activeProviderName, activeModelName, activeAgent, toolPolicy, snapshotSize) == StepResult.FINISHED) {
                    return StepResult.FINISHED;
                }
            }
            for (int i = allowed; i < parsedCalls.size(); i++) {
                recordSkippedToolCall(activeProviderName, activeModelName, parsedCalls.get(i), allowed);
            }
            return StepResult.CONTINUE;
        }

        // A reply without a tool call is not a finish signal; only 'task_complete' is, so the loop keeps nudging.
        // A cap on consecutive nudges is tracked as a future enhancement (issue #34).
        ChatMessage replyMsg = new ChatMessage(GENERIC_ASSISTANT_SENDER, rawReply, false).withModel(activeProviderName, activeModelName);
        ChatMessage nudgeMsg = new ChatMessage("System Tool", AgentLoopController.nudgeFor(mLastToolName), true);
        synchronized (this) {
            mMessages.add(replyMsg);
            mMessages.add(nudgeMsg);
        }
        persistMessages(Arrays.asList(replyMsg, nudgeMsg));
        notifyMessageAdded(replyMsg);
        return StepResult.CONTINUE;
    }

    private String buildSystemInstruction(Context context, boolean nativeTools, boolean parallelCalls, Agent activeAgent) {
        String workspaceScope = (mWorkspacePath != null && !mWorkspacePath.isEmpty())
                ? "\n=== ACTIVE WORKSPACE SCOPE ===\nTarget Workspace Path: " + mWorkspacePath
                + "\nAll file tool paths and terminal working directories default to this workspace scope. Do not read/modify files outside this path without need.\n"
                : "";
        String catalogString = mMcpClientManager.getHighLevelCatalog(nativeTools).toString();
        String loadedSkillsString = mMcpClientManager.getLoadedSkillsInstructions(context, nativeTools);
        // Stable parts first, parts that change during a session last (helps prompt-prefix caching).
        return mAiRouter.getSystemInstruction(context)
                + ToolProtocolPrompt.build(context, nativeTools, parallelCalls)
                + workspaceScope
                + InstructionsLoader.buildInstructions(mWorkspacePath)
                + buildActiveAgentSection(activeAgent)
                + "\n=== HIGH-LEVEL SKILLS CATALOG (LAZY LOADING) ===\n" + catalogString
                + (loadedSkillsString != null && !loadedSkillsString.isEmpty() ? "\n" + loadedSkillsString : "")
                + AgentLoopController.STOP_GUARD;
    }

    /** The tools to declare natively: everything the active agent may use, in a fixed order. */
    private List<McpTool> declaredTools(AgentToolPolicy toolPolicy) {
        List<McpTool> tools = new ArrayList<>();
        for (McpTool tool : mMcpClientManager.getActiveTools()) {
            String name = tool.getName();
            if (!toolPolicy.isEnforced() || McpClientManager.isMetaTool(name)
                    || McpClientManager.isTaskCompleteTool(name) || McpClientManager.TOOL_SLEEP.equalsIgnoreCase(name) || toolPolicy.isAllowed(name)) {
                tools.add(tool);
            }
        }
        return tools;
    }

    /** One tool call of a model reply, with the id and replay data its provider attached. */
    private static final class TurnCall {
        final String id;
        final JSONObject call;
        final String state;
        final String stateKind;
        final String turnId;

        TurnCall(String id, JSONObject call, String state, String stateKind, String turnId) {
            this.id = id;
            this.call = call;
            this.state = state;
            this.stateKind = stateKind;
            this.turnId = turnId;
        }

        /** The call message carries the replay state; its result only the link. */
        ChatMessage linkCall(ChatMessage message) {
            return message.withToolLink(id, turnId, state, stateKind);
        }

        ChatMessage linkResult(ChatMessage message) {
            return message.withToolLink(id, turnId, null, null);
        }
    }

    /** Tells the model that a call beyond the per-response limit was not run, as that call's result. */
    private void recordSkippedToolCall(String providerName, String modelId, TurnCall turnCall, int allowed) {
        String toolName = turnCall.call.optString("tool", "tool");
        JSONObject args = turnCall.call.optJSONObject("args");
        String note = "Not executed: only " + allowed + " tool call" + (allowed == 1 ? " is" : "s are")
                + " run per response. Call '" + toolName + "' again in a later response if it is still needed.";
        ChatMessage modelCallMsg = turnCall.linkCall(new ChatMessage(GENERIC_ASSISTANT_SENDER, turnCall.call.toString(),
                false, ChatMessage.MessageType.TOOL_CALL, toolName, args).withModel(providerName, modelId));
        ChatMessage toolResultMsg = turnCall.linkResult(new ChatMessage("System Tool", note, true,
                ChatMessage.MessageType.ERROR, toolName, null));
        synchronized (ChatSession.this) {
            mMessages.add(modelCallMsg);
            mMessages.add(toolResultMsg);
        }
        persistMessages(Arrays.asList(modelCallMsg, toolResultMsg));
        postToolStatusMessage(note, ChatMessage.MessageType.ERROR, toolName, args);
    }

    /** Runs one prepared tool call: agent allow-list, workspace boundary, execution and history entries. */
    private StepResult runToolCall(Context context, ToolExecutionManager.PreparedToolCall prep, TurnCall turnCall,
                                   String providerName, String modelId, Agent activeAgent, AgentToolPolicy toolPolicy, int snapshotSize) {
        JSONObject toolCallObj = prep.getToolCallObj();
        String toolName = prep.getToolName();
        JSONObject args = prep.getArgs();
        String callText = toolCallObj.toString();

        mLastToolName = toolName;
        if (mHistoryStore != null && mPersisted) {
            mHistoryStore.updateLastTool(mId, toolName);
        }

        if (McpClientManager.isTaskCompleteTool(toolName)) {
            String summary = args.optString("summary", "").trim();
            boolean hasInterjectedUserMessage = false;
            synchronized (this) {
                if (mMessages.size() > snapshotSize) {
                    for (int i = snapshotSize; i < mMessages.size(); i++) {
                        if (mMessages.get(i).isUser()) {
                            hasInterjectedUserMessage = true;
                            break;
                        }
                    }
                }
            }
            if (hasInterjectedUserMessage) {
                LogViewerService.getInstance().i(TAG, "task_complete called but new interjected user message detected. Continuing agent loop.");
                if (!summary.isEmpty()) {
                    ChatMessage assistantMsg = new ChatMessage(GENERIC_ASSISTANT_SENDER, summary, false).withModel(providerName, modelId);
                    synchronized (ChatSession.this) {
                        mMessages.add(assistantMsg);
                    }
                    persistMessage(assistantMsg);
                    notifyMessageAdded(assistantMsg);
                }
                return StepResult.CONTINUE;
            }

            new Thread(new Runnable() { @Override public void run() { AutomatorMcpServer.endSessionIfActive(); } }, "automator-end").start();

            if (summary.isEmpty()) {
                finishLoading();
            } else {
                postAssistantResponse(providerName, modelId, summary);
            }
            return StepResult.FINISHED;
        }

        // 1b. Active agent's tool allow-list
        if (toolPolicy.isEnforced() && !McpClientManager.isMetaTool(toolName) && !McpClientManager.TOOL_SLEEP.equalsIgnoreCase(toolName) && !toolPolicy.isAllowed(toolName)) {
            String blockedMsg = "Error: Tool '" + toolName + "' is not permitted for agent '" + activeAgent.getName()
                    + "' (restricted by its 'tools' list). Use only permitted tools or answer without it.";
            recordBlockedToolCall(providerName, modelId, turnCall, callText, toolName, args, blockedMsg);
            return StepResult.CONTINUE;
        }

        // 2. Boundary Guard Check & Permission Escalation
        if (mWorkspacePath != null && !mWorkspacePath.isEmpty()) {
            List<String> targetPaths = WorkspaceBoundaryGuard.getToolTargetPaths(toolName, args);
            for (String targetPath : targetPaths) {
                boolean insideWorkspace = WorkspaceBoundaryGuard.isWithinWorkspace(targetPath, mWorkspacePath);
                if (!insideWorkspace && !hasGrantedPathPermission(targetPath)) {
                    boolean granted = PermissionPromptManager.getInstance().requestPermissionSync(context, toolName, targetPath);
                    if (!granted) {
                        recordBlockedToolCall(providerName, modelId, turnCall, callText, toolName, args,
                                "Error: Access denied to path outside workspace boundary (" + targetPath + ").");
                        return StepResult.CONTINUE;
                    }
                    recordPermission(ChatSessionRecord.Permission.TYPE_PATH, targetPath, true);
                }
            }
        }
        // 2b. sudo escalation: ask the user at most once per session, remember the answer.
        if (Pattern.compile("(^|[^\\w-])sudo(\\s|$)").matcher(args.toString().replace("\\n", " ")).find()) {
            Boolean sudoAllowed = getSudoPermission();
            if (sudoAllowed == null) {
                boolean allowed = PermissionPromptManager.getInstance().promptSync(context, "⚠️ Superuser (sudo) Request",
                        "The AI Agent wants to run commands with sudo (as root in the Debian environment). "
                                + "Your answer applies to the rest of this chat session.\n\nAllow sudo?", "Allow sudo", () -> { });
                recordPermission(ChatSessionRecord.Permission.TYPE_SUDO, "", allowed);
                sudoAllowed = allowed;
            }
            if (!sudoAllowed) {
                recordBlockedToolCall(providerName, modelId, turnCall, callText, toolName, args,
                        "Error: The user denied sudo for this session. Do not use sudo; run as the current user.");
                return StepResult.CONTINUE;
            }
        }

        String requestMsg = prep.getFormattedText() != null ? prep.getFormattedText().toString() : callText;
        LogViewerService.getInstance().i(TAG, "Executing tool call requested by AI: " + toolName + " | Args: " + args.toString());

        postToolStatusMessage(requestMsg, ChatMessage.MessageType.TOOL_CALL, toolName, args);

        // Persist the model's tool call BEFORE executing the tool so a mid-tool crash preserves the call.
        ChatMessage modelCallMsg = turnCall.linkCall(new ChatMessage(GENERIC_ASSISTANT_SENDER, callText, false,
                ChatMessage.MessageType.TOOL_CALL, toolName, args).withModel(providerName, modelId));
        synchronized (ChatSession.this) {
            mMessages.add(modelCallMsg);
        }
        persistMessage(modelCallMsg);

        // Execute tool with context pass-through
        mAgentLoop.setState(AgentLoopController.State.EXECUTING_TOOL);
        ToolResult toolResult = mToolExecutionManager.executeTool(context, toolCallObj);

        // Tools may return a compressed image; move it out of the text result into a regular image attachment.
        String imageBase64 = toolResult.getOutput().optString("image_base64", "");
        String imageMime = toolResult.getOutput().optString("image_mime", "image/jpeg");
        if (!imageBase64.isEmpty()) {
            toolResult.getOutput().remove("image_base64");
            toolResult.getOutput().remove("image_mime");
        }

        ChatMessage toolResultMsg = turnCall.linkResult(new ChatMessage("System Tool", toolResult.getFormattedOutput(), true,
                toolResult.isError() ? ChatMessage.MessageType.ERROR : ChatMessage.MessageType.TOOL_RESULT, toolName, null));

        ChatMessage imageMsg = null;
        List<ChatMessage> toPersist = new ArrayList<>(2);
        toPersist.add(toolResultMsg);
        synchronized (ChatSession.this) {
            mMessages.add(toolResultMsg);
            if (!imageBase64.isEmpty()) {
                List<ChatAttachment> shot = new ArrayList<>();
                byte[] imgBytes = Base64.decode(imageBase64, Base64.DEFAULT);
                Bitmap thumb = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.length);
                shot.add(new ChatAttachment(toolName + ".jpg", imageMime, imageBase64, ChatAttachment.AttachmentType.PHOTO, thumb));
                imageMsg = ChatMessage.toolImage(toolName, "Image returned by " + toolName + ":", shot);
                mMessages.add(imageMsg);
                toPersist.add(imageMsg);
            }
        }
        persistMessages(toPersist);
        if (imageMsg != null) notifyMessageAdded(imageMsg);

        // If execution caused an error, notify UI
        if (toolResult.isError()) {
            postToolStatusMessage(toolResult.getFormattedOutput(), ChatMessage.MessageType.ERROR, toolName, null);
            // User pressed STOP in the Automator bubble: stop the agent loop like the chat stop button.
            String errOut = toolResult.getFormattedOutput();
            if (errOut != null && errOut.contains("Error 15:")) mStopRequested = true;
        }

        if (mStopRequested) {
            postAssistantResponse("⏹️ Operation stopped by user.");
            return StepResult.FINISHED;
        }

        LogViewerService.getInstance().i(TAG, "Tool execution completed for " + toolName + ". Continuing agent execution loop...");

        return StepResult.CONTINUE;
    }

    private void recordBlockedToolCall(String providerName, String modelId, TurnCall turnCall, String callText,
                                       String toolName, JSONObject args, String blockedMsg) {
        postToolStatusMessage(blockedMsg, ChatMessage.MessageType.ERROR, toolName, args);

        ChatMessage modelCallMsg = turnCall.linkCall(new ChatMessage(GENERIC_ASSISTANT_SENDER, callText, false,
                ChatMessage.MessageType.TOOL_CALL, toolName, args).withModel(providerName, modelId));
        ChatMessage toolResultMsg = turnCall.linkResult(new ChatMessage("System Tool", blockedMsg, true,
                ChatMessage.MessageType.ERROR, toolName, null));
        synchronized (ChatSession.this) {
            mMessages.add(modelCallMsg);
            mMessages.add(toolResultMsg);
        }
        persistMessages(Arrays.asList(modelCallMsg, toolResultMsg));
    }

    /**
     * Heals sessions that crashed mid-turn: any trailing linked TOOL_CALL without a matching result gets a
     * persisted interrupted-result message so provider APIs accept the restored conversation cleanly.
     */
    private void recoverInterruptedTurn() {
        List<ChatMessage> syntheticResults = new ArrayList<>();
        synchronized (this) {
            if (!mMessages.isEmpty()) {
                ChatMessage last = mMessages.get(mMessages.size() - 1);
                String tailTurnId = last.getTurnId();
                if (tailTurnId != null && (last.getType() == ChatMessage.MessageType.TOOL_CALL
                        || last.getType() == ChatMessage.MessageType.TOOL_RESULT
                        || last.getType() == ChatMessage.MessageType.ERROR)) {
                    int start = mMessages.size() - 1;
                    while (start > 0 && tailTurnId.equals(mMessages.get(start - 1).getTurnId())) {
                        start--;
                    }
                    Map<String, ChatMessage> calls = new LinkedHashMap<>();
                    Set<String> completedIds = new HashSet<>();
                    for (int i = start; i < mMessages.size(); i++) {
                        ChatMessage msg = mMessages.get(i);
                        if (msg.getCallId() == null) continue;
                        if (msg.getType() == ChatMessage.MessageType.TOOL_CALL) {
                            calls.put(msg.getCallId(), msg);
                        } else if (msg.getType() == ChatMessage.MessageType.TOOL_RESULT
                                || msg.getType() == ChatMessage.MessageType.ERROR) {
                            completedIds.add(msg.getCallId());
                        }
                    }
                    for (Map.Entry<String, ChatMessage> entry : calls.entrySet()) {
                        if (!completedIds.contains(entry.getKey())) {
                            ChatMessage orphanedCall = entry.getValue();
                            ChatMessage result = new ChatMessage("System Tool", INTERRUPTED_TOOL_RESULT_TEXT, true,
                                    ChatMessage.MessageType.ERROR, orphanedCall.getToolName(), null)
                                    .withToolLink(orphanedCall.getCallId(), tailTurnId, null, null);
                            mMessages.add(result);
                            syntheticResults.add(result);
                        }
                    }
                }
            }
            mStatus = ChatSessionRecord.Status.INTERRUPTED;
            mIsLoading = false;
        }
        if (!syntheticResults.isEmpty()) {
            persistMessages(syntheticResults);
        }
        persistStatus(ChatSessionRecord.Status.INTERRUPTED);
    }

    private synchronized Boolean getSudoPermission() {
        for (int i = mPermissions.size() - 1; i >= 0; i--) {
            ChatSessionRecord.Permission perm = mPermissions.get(i);
            if (ChatSessionRecord.Permission.TYPE_SUDO.equals(perm.getType())) {
                return perm.isGranted();
            }
        }
        return null;
    }

    private synchronized boolean hasGrantedPathPermission(String targetPath) {
        if (targetPath == null) return true;
        for (ChatSessionRecord.Permission perm : mPermissions) {
            if (ChatSessionRecord.Permission.TYPE_PATH.equals(perm.getType()) && perm.isGranted()) {
                String granted = perm.getTarget();
                if (targetPath.equals(granted) || targetPath.startsWith(granted + "/")) {
                    return true;
                }
            }
        }
        return false;
    }

    private void recordPermission(String type, String target, boolean granted) {
        String normalizedTarget = target != null ? target : "";
        long now = System.currentTimeMillis();
        synchronized (this) {
            for (int i = mPermissions.size() - 1; i >= 0; i--) {
                ChatSessionRecord.Permission p = mPermissions.get(i);
                if (type.equals(p.getType()) && normalizedTarget.equals(p.getTarget())) {
                    mPermissions.remove(i);
                }
            }
            mPermissions.add(new ChatSessionRecord.Permission(type, normalizedTarget, granted, now));
        }
        if (mHistoryStore != null && mPersisted) {
            mHistoryStore.upsertPermission(mId, type, normalizedTarget, granted);
        }
    }

    private ChatSessionRecord buildSessionRecordLocked() {
        Agent agent = mActiveAgent;
        long now = System.currentTimeMillis();
        return new ChatSessionRecord(
                mId,
                mTitle,
                mWorkspacePath,
                agent != null ? agent.getName() : null,
                mMcpClientManager.getLoadedSkills(),
                mLastToolName,
                mLastProvider,
                mLastModel,
                mStatus,
                mCreatedAt,
                now
        );
    }

    private void persistMessage(ChatMessage msg) {
        if (mHistoryStore != null && mPersisted && msg != null) {
            mHistoryStore.appendMessage(mId, msg);
        }
    }

    private void persistMessages(List<ChatMessage> msgs) {
        if (mHistoryStore != null && mPersisted && msgs != null && !msgs.isEmpty()) {
            mHistoryStore.appendMessages(mId, msgs);
        }
    }

    private void persistStatus(ChatSessionRecord.Status status) {
        if (mHistoryStore != null && mPersisted && status != null) {
            mHistoryStore.updateStatus(mId, status);
        }
    }

    private static String deriveTitle(String userText) {
        if (userText == null) return "";
        String singleLine = userText.replaceAll("\\s+", " ").trim();
        if (singleLine.length() <= MAX_TITLE_CHARS) return singleLine;
        return singleLine.substring(0, MAX_TITLE_CHARS - 1).trim() + "…";
    }

    private static String buildActiveAgentSection(Agent agent) {
        if (agent == null) return "";
        StringBuilder sb = new StringBuilder("\n=== ACTIVE AGENT: ").append(agent.getName()).append(" ===\n");
        sb.append("The user invoked the custom agent '").append(agent.getName())
                .append("'. For this request, act according to its instructions below.\n");
        if (!agent.getDescription().isEmpty()) {
            sb.append("Purpose: ").append(agent.getDescription()).append("\n");
        }
        sb.append("\n").append(agent.getInstructions()).append("\n");
        return sb.toString();
    }

    private void postReasoningMessage(final String providerName, final String modelId, final String text) {
        if (text == null || text.trim().isEmpty()) return;
        ChatMessage msg = new ChatMessage(GENERIC_ASSISTANT_SENDER, text, false, ChatMessage.MessageType.REASONING)
                .withModel(providerName, modelId);
        synchronized (this) {
            mMessages.add(msg);
        }
        persistMessage(msg);
        notifyMessageAdded(msg);
    }

    private void postToolStatusMessage(final String summaryText, final ChatMessage.MessageType type, final String toolName, final JSONObject toolArgs) {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                ChatMessage toolMsg = new ChatMessage("System Tool", summaryText, false, type, toolName, toolArgs);
                synchronized (ChatSession.this) {
                    notifyMessageAdded(toolMsg);
                }
            }
        });
    }

    /** Builds the sender label, e.g. "GitHub Copilot gpt-4o"; falls back to whichever part is known. */
    static String resolveModelAuthor(String providerName, String modelName) {
        return ChatMessage.formatModelSender(providerName, modelName);
    }

    private void finishLoading() {
        // agent loop ended (task_complete / stop / error): drop the Automator frame + bubble
        new Thread(new Runnable() { @Override public void run() { AutomatorMcpServer.endSessionIfActive(); } }, "automator-end").start();
        ChatSessionRecord.Status nextStatus = mStopRequested
                ? ChatSessionRecord.Status.STOPPED
                : ChatSessionRecord.Status.IDLE;
        synchronized (this) {
            mStatus = nextStatus;
        }
        persistStatus(nextStatus);
    }

    private void postAssistantResponse(final String reply) {
        postAssistantResponse(null, null, reply);
    }

    private void postAssistantResponse(final String providerName, final String modelId, final String reply) {
        ChatMessage assistantMsg = (providerName != null || modelId != null)
                ? new ChatMessage(GENERIC_ASSISTANT_SENDER, reply, false).withModel(providerName, modelId)
                : new ChatMessage(GENERIC_ASSISTANT_SENDER, reply, false);
        ChatSessionRecord.Status nextStatus = mStopRequested
                ? ChatSessionRecord.Status.STOPPED
                : ChatSessionRecord.Status.IDLE;
        synchronized (this) {
            mMessages.add(assistantMsg);
            mStatus = nextStatus;
        }
        persistMessage(assistantMsg);
        persistStatus(nextStatus);
        notifyMessageAdded(assistantMsg);
    }

    private void postErrorResponse(final String errorMessage) {
        ChatMessage errorMsg = new ChatMessage("Error", errorMessage, false, ChatMessage.MessageType.ERROR);
        synchronized (this) {
            mMessages.add(errorMsg);
            mStatus = ChatSessionRecord.Status.ERROR;
        }
        persistMessage(errorMsg);
        persistStatus(ChatSessionRecord.Status.ERROR);
        notifyMessageAdded(errorMsg);
    }

    private void notifyMessageAdded(final ChatMessage message) {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                List<OnChatMessageListener> listeners;
                synchronized (mListeners) {
                    listeners = new ArrayList<>(mListeners);
                }
                for (OnChatMessageListener l : listeners) {
                    try {
                        l.onMessageAdded(message);
                    } catch (Exception e) {
                        LogViewerService.getInstance().e(TAG, "Error notifying message listener", e);
                    }
                }
            }
        });
    }

    private void notifyLoading(final boolean isLoading) {
        mMainHandler.post(new Runnable() {
            @Override
            public void run() {
                List<OnChatMessageListener> listeners;
                synchronized (mListeners) {
                    listeners = new ArrayList<>(mListeners);
                }
                for (OnChatMessageListener l : listeners) {
                    try {
                        l.onResponseLoading(isLoading);
                    } catch (Exception e) {
                        LogViewerService.getInstance().e(TAG, "Error notifying loading listener", e);
                    }
                }
            }
        });
    }
}
