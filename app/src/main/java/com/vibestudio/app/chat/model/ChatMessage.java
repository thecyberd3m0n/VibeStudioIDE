package com.vibestudio.app.chat.model;

import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class ChatMessage {

    public enum MessageType {
        NORMAL,
        TOOL_CALL,
        TOOL_RESULT,
        ERROR,
        REASONING,
        TOOL_IMAGE
    }

    private final String sender;
    private final String providerName;
    private final String modelId;
    private final String text;
    private final boolean isUser;
    private final MessageType type;
    private final String toolName;
    private final JSONObject toolArgs;
    private final String callId;
    private final String turnId;
    private final String callState;
    private final String callStateKind;
    private final List<ChatAttachment> attachments;

    public ChatMessage(String sender, String text, boolean isUser) {
        this(sender, text, isUser, MessageType.NORMAL);
    }

    public ChatMessage(String sender, String text, boolean isUser, MessageType type) {
        this(sender, text, isUser, type, null, null);
    }

    public ChatMessage(String sender, String text, boolean isUser, MessageType type, String toolName, JSONObject toolArgs) {
        this(sender, null, null, text, isUser, type, toolName, toolArgs, null, null, null, null, null);
    }

    public ChatMessage(String sender, String text, boolean isUser, List<ChatAttachment> attachments) {
        this(sender, null, null, text, isUser, MessageType.NORMAL, null, null, null, null, null, null, attachments);
    }

    /** Image returned by a tool (e.g. screenshot): sent to the model as a user image, shown in the chat as a tool message. */
    public static ChatMessage toolImage(String toolName, String text, List<ChatAttachment> attachments) {
        return new ChatMessage("System Tool", null, null, text, true, MessageType.TOOL_IMAGE, toolName, null, null, null, null, null, attachments);
    }

    /** Reconstructs a persisted message from database fields without losing model binding or replay links. */
    public static ChatMessage fromHistory(String sender, String providerName, String modelId, String text,
                                          boolean isUser, MessageType type, String toolName, JSONObject toolArgs,
                                          String callId, String turnId, String callState, String callStateKind,
                                          List<ChatAttachment> attachments) {
        return new ChatMessage(sender, providerName, modelId, text, isUser, type, toolName, toolArgs,
                callId, turnId, callState, callStateKind, attachments);
    }

    /** Formats the display sender label from structured provider/model identifiers. */
    public static String formatModelSender(String providerName, String modelId) {
        String provider = providerName != null ? providerName.trim() : "";
        String model = modelId != null ? modelId.trim() : "";
        if (!provider.isEmpty() && !model.isEmpty()) return provider + " " + model;
        if (!model.isEmpty()) return model;
        if (!provider.isEmpty()) return provider;
        return "Assistant";
    }

    private ChatMessage(String sender, String providerName, String modelId, String text, boolean isUser, MessageType type,
                        String toolName, JSONObject toolArgs, String callId, String turnId,
                        String callState, String callStateKind, List<ChatAttachment> attachments) {
        this.sender = sender;
        this.providerName = providerName;
        this.modelId = modelId;
        this.text = text;
        this.isUser = isUser;
        this.type = type != null ? type : MessageType.NORMAL;
        this.toolName = toolName;
        this.toolArgs = toolArgs;
        this.callId = callId;
        this.turnId = turnId;
        this.callState = callState;
        this.callStateKind = callStateKind;
        this.attachments = attachments != null ? new ArrayList<>(attachments) : Collections.<ChatAttachment>emptyList();
    }

    /** Returns a copy bound to the provider and model that authored this message. */
    public ChatMessage withModel(String providerName, String modelId) {
        String displaySender = formatModelSender(providerName, modelId);
        return new ChatMessage(displaySender, providerName, modelId, text, isUser, type, toolName, toolArgs,
                callId, turnId, callState, callStateKind, attachments);
    }

    /**
     * A copy of this tool call or tool result message tied to its counterpart, so providers can send the history
     * in their native function-calling format instead of as text.
     */
    public ChatMessage withToolLink(String callId, String turnId, String state, String callStateKind) {
        return new ChatMessage(sender, providerName, modelId, text, isUser, type, toolName, toolArgs,
                callId, turnId, state, callStateKind, attachments);
    }

    public String getSender() {
        return sender;
    }

    public String getProviderName() {
        return providerName;
    }

    public String getModelId() {
        return modelId;
    }

    public String getText() {
        return text;
    }

    public boolean isUser() {
        return isUser;
    }

    public MessageType getType() {
        return type;
    }

    public boolean isError() {
        return type == MessageType.ERROR;
    }

    public String getToolName() {
        return toolName;
    }

    public JSONObject getToolArgs() {
        return toolArgs;
    }

    /** Id shared by a tool call and its result; null for messages that aren't linked. */
    public String getCallId() {
        return callId;
    }

    /** Id shared by the tool calls (and their results) that came from the same model reply. */
    public String getTurnId() {
        return turnId;
    }

    public String getCallState() {
        return callState;
    }

    public String getCallStateKind() {
        return callStateKind;
    }

    public List<ChatAttachment> getAttachments() {
        return Collections.unmodifiableList(attachments);
    }

    public boolean hasAttachments() {
        return !attachments.isEmpty();
    }
}