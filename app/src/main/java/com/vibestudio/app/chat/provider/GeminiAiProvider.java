package com.vibestudio.app.chat.provider;

import android.content.Context;

import com.vibestudio.app.chat.model.AiResponse;
import com.vibestudio.app.chat.model.ChatAttachment;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.mcp.model.McpTool;
import com.vibestudio.app.service.LogViewerService;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

public class GeminiAiProvider extends AbstractAiProvider {

    private static final String TAG = "GeminiAiProvider";

    private static final List<String> FALLBACK_MODELS = Arrays.asList(
            "gemini-1.5-flash",
            "gemini-1.5-pro",
            "gemini-2.0-flash",
            "gemini-flash-latest",
            "gemini-pro-latest"
    );

    private static final Pattern SNAPSHOT_SUFFIX = Pattern.compile("-\\d{3}$");

    /** Id fragments of specialized models that are not general text/agent models. */
    private static final List<String> EXCLUDED_ID_PARTS = Arrays.asList(
            "live", "tuning", "vision",
            "tts", "transcribe", "audio",
            "image", "nano-banana", "omni",
            "embedding", "robotics", "computer-use"
    );

    /**
     * Keeps only models usable in VibeStudio's agent workflow: the Gemini family (this excludes Gemma and
     * Deep Research), without live-streaming, tuning, vision, speech, image-generation, omni, robotics,
     * computer-use or embedding variants, and without pinned numeric snapshots such as "-001" (the
     * unpinned id is kept).
     */
    static boolean isIdeCompatibleModel(String modelId) {
        if (modelId == null || !modelId.startsWith("gemini-") || SNAPSHOT_SUFFIX.matcher(modelId).find()) {
            return false;
        }
        for (String part : EXCLUDED_ID_PARTS) {
            if (modelId.contains(part)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String getName() {
        return "Gemini";
    }

    /** Gemini models can return several functionCall parts in one reply. */
    @Override
    public boolean supportsParallelToolCalls() {
        return true;
    }

    /** The model list is filtered to general Gemini models (see isIdeCompatibleModel), all of which support function calling. */
    @Override
    public boolean supportsNativeTools() {
        return true;
    }

    @Override
    public List<String> getAvailableModels() {
        synchronized (mAvailableModels) {
            if (mAvailableModels.isEmpty()) {
                return new ArrayList<>(FALLBACK_MODELS);
            }
            return new ArrayList<>(mAvailableModels);
        }
    }

    @Override
    public String getDefaultModel() {
        return "gemini-flash-latest";
    }

    @Override
    public List<String> fetchAvailableModelsSync(String apiKey) throws Exception {
        if (apiKey == null || apiKey.isEmpty()) {
            throw new Exception("Gemini API Key is missing or empty.");
        }

        String encodedKey = URLEncoder.encode(apiKey, "UTF-8");
        String rawResponse = executeHttpGet("https://generativelanguage.googleapis.com/v1beta/models?key=" + encodedKey, apiKey);
        int statusCode = extractStatusCode(rawResponse);
        String body = extractBody(rawResponse);

        if (statusCode >= 200 && statusCode < 300) {
            List<String> modelsList = new ArrayList<>();
            JSONObject json = new JSONObject(body);
            if (json.has("models")) {
                JSONArray modelsArr = json.getJSONArray("models");
                for (int i = 0; i < modelsArr.length(); i++) {
                    JSONObject mObj = modelsArr.getJSONObject(i);
                    String rawName = mObj.optString("name", "");
                    if (rawName.startsWith("models/")) {
                        rawName = rawName.substring(7);
                    }
                    boolean supportsGen = false;
                    if (mObj.has("supportedGenerationMethods")) {
                        JSONArray methods = mObj.getJSONArray("supportedGenerationMethods");
                        for (int j = 0; j < methods.length(); j++) {
                            if ("generateContent".equalsIgnoreCase(methods.getString(j))) {
                                supportsGen = true;
                                break;
                            }
                        }
                    } else {
                        supportsGen = true;
                    }

                    if (supportsGen && isIdeCompatibleModel(rawName)) {
                        modelsList.add(rawName);
                    }
                }
            }
            if (!modelsList.isEmpty()) {
                setAvailableModels(modelsList);
                return modelsList;
            } else {
                return getAvailableModels();
            }
        } else {
            String errorMsg = parseErrorResponse(body, statusCode);
            throw new Exception(errorMsg);
        }
    }

    @Override
    public String getBillingInfo(String apiKey) {
        if (apiKey == null || apiKey.isEmpty()) {
            return "No API Key configured.";
        }
        return "Google AI Studio Key Active";
    }

    @Override
    public AiResponse generateContent(Context context, String apiKey, String selectedModel, String systemInstruction, List<ChatMessage> history) {
        return generateContent(context, apiKey, selectedModel, systemInstruction, history, null);
    }

    @Override
    public AiResponse generateContent(Context context, String apiKey, String selectedModel, String systemInstruction, List<ChatMessage> history, List<McpTool> tools) {
        if (apiKey == null || apiKey.isEmpty()) {
            return AiResponse.error(401, "Error: Gemini API Key is missing or empty.");
        }

        String targetModel = (selectedModel != null && !selectedModel.trim().isEmpty())
                ? selectedModel.trim()
                : getDefaultModel();

        if (targetModel.startsWith("models/")) {
            targetModel = targetModel.substring(7);
        }

        String rawResponse = executeHttpRequest(apiKey, targetModel, systemInstruction, history, tools);
        int statusCode = extractStatusCode(rawResponse);

        // Fallback try if target model returns 404 or 400 model-not-found
        if (statusCode == 404 || statusCode == 400) {
            String body = extractBody(rawResponse);
            if (body.contains("not found") || body.contains("not supported") || statusCode == 404) {
                for (String fallbackModel : FALLBACK_MODELS) {
                    if (!fallbackModel.equalsIgnoreCase(targetModel)) {
                        LogViewerService.getInstance().w(TAG, "Model " + targetModel + " failed (" + statusCode + "), attempting fallback model " + fallbackModel);
                        rawResponse = executeHttpRequest(apiKey, fallbackModel, systemInstruction, history, tools);
                        statusCode = extractStatusCode(rawResponse);
                        if (statusCode >= 200 && statusCode < 300) {
                            break;
                        }
                    }
                }
            }
        }

        if (statusCode >= 200 && statusCode < 300) {
            String rawJson = extractBody(rawResponse);
            int tokensUsed = 0;
            try {
                JSONObject json = new JSONObject(rawJson);
                if (json.has("usageMetadata")) {
                    JSONObject usageObj = json.getJSONObject("usageMetadata");
                    tokensUsed = usageObj.optInt("totalTokenCount", 0);
                }
            } catch (Exception ignored) {}

            String content = parseGeminiResponse(rawResponse);
            if (tokensUsed <= 0) {
                tokensUsed = calculateTokenUsage(systemInstruction, history, content);
            }
            return AiResponse.success(content, parseThoughts(rawResponse), tokensUsed).withToolCalls(parseToolCalls(rawResponse));
        } else {
            String errorMessage = "Error (" + statusCode + "): " + parseErrorResponse(extractBody(rawResponse), statusCode);
            return AiResponse.error(statusCode, errorMessage);
        }
    }

    private int extractStatusCode(String rawResult) {
        if (rawResult != null && rawResult.startsWith("HTTP_CODE:")) {
            try {
                int index = rawResult.indexOf("\n");
                if (index != -1) {
                    return Integer.parseInt(rawResult.substring(10, index).trim());
                }
            } catch (Exception ignored) {}
        }
        return 500;
    }

    private String extractBody(String rawResult) {
        if (rawResult != null) {
            int bodyIndex = rawResult.indexOf("\n");
            return (bodyIndex != -1) ? rawResult.substring(bodyIndex + 1) : rawResult;
        }
        return "";
    }

    private String executeHttpGet(String urlStr, String apiKey) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(10000);
            if (apiKey != null && !apiKey.isEmpty()) {
                conn.setRequestProperty("x-goog-api-key", apiKey);
            }

            logRequestDetails(TAG, "GET", urlStr, conn.getRequestProperties(), null);

            int responseCode = conn.getResponseCode();
            Map<String, List<String>> responseHeaders = conn.getHeaderFields();
            InputStream is = (responseCode >= 200 && responseCode < 300) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder responseSb = new StringBuilder();
            if (is != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        responseSb.append(line);
                    }
                }
            }

            String responseBody = responseSb.toString();
            logResponseDetails(TAG, responseCode, responseHeaders, responseBody);
            return "HTTP_CODE:" + responseCode + "\n" + responseBody;
        } catch (Exception e) {
            return "HTTP_CODE:500\nNetwork error: " + (e.getMessage() != null ? e.getMessage() : "Unable to reach Gemini API");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private String executeHttpRequest(String apiKey, String modelName, String systemInstruction, List<ChatMessage> history, List<McpTool> tools) {
        HttpURLConnection conn = null;
        try {
            String cleanModel = (modelName != null && modelName.startsWith("models/")) ? modelName.substring(7) : modelName;
            String encodedKey = URLEncoder.encode(apiKey, "UTF-8");
            URL url = new URL("https://generativelanguage.googleapis.com/v1beta/models/" + cleanModel + ":generateContent?key=" + encodedKey);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("x-goog-api-key", apiKey);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setDoOutput(true);

            JSONArray contentsArray = buildContents(history, tools != null && !tools.isEmpty());

            JSONObject payload = new JSONObject();

            if (systemInstruction != null && !systemInstruction.trim().isEmpty()) {
                JSONObject sysTextPart = new JSONObject();
                sysTextPart.put("text", systemInstruction);

                JSONArray sysParts = new JSONArray();
                sysParts.put(sysTextPart);

                JSONObject systemInstructionObj = new JSONObject();
                systemInstructionObj.put("parts", sysParts);

                payload.put("system_instruction", systemInstructionObj);
            }

            payload.put("contents", contentsArray);

            if (tools != null && !tools.isEmpty()) {
                JSONArray declarations = new JSONArray();
                for (McpTool tool : tools) {
                    JSONObject declaration = new JSONObject();
                    declaration.put("name", tool.getName());
                    declaration.put("description", tool.getDescription());
                    JSONObject parameters = sanitizeSchemaForGemini(toolParameters(tool));
                    if (parameters != null) {
                        declaration.put("parameters", parameters);
                    }
                    declarations.put(declaration);
                }
                payload.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", declarations)));
            }

            if (supportsThoughts(cleanModel)) {
                payload.put("generationConfig", new JSONObject()
                        .put("thinkingConfig", new JSONObject().put("includeThoughts", true)));
            }

            String requestBody = payload.toString();

            // Log Request Details
            logRequestDetails(TAG, "POST", url.toString(), conn.getRequestProperties(), requestBody);

            try (OutputStream os = conn.getOutputStream()) {
                byte[] input = requestBody.getBytes(StandardCharsets.UTF_8);
                os.write(input, 0, input.length);
            }

            int responseCode = conn.getResponseCode();
            Map<String, List<String>> responseHeaders = conn.getHeaderFields();

            InputStream is = (responseCode >= 200 && responseCode < 300) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder responseSb = new StringBuilder();
            if (is != null) {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        responseSb.append(line);
                    }
                }
            }

            String responseBody = responseSb.toString();
            logResponseDetails(TAG, responseCode, responseHeaders, responseBody);

            return "HTTP_CODE:" + responseCode + "\n" + responseBody;

        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Exception during Gemini Chat request for model " + modelName, e);
            return "HTTP_CODE:500\nNetwork error: " + (e.getMessage() != null ? e.getMessage() : "Unable to reach Gemini API");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    static final String STATE_KIND = "gemini";

    /**
     * The request's {@code contents}. With native tools, calls this provider produced go back as functionCall parts
     * (exactly as received, so thought signatures survive) answered by functionResponse parts; consecutive turns of
     * one role are merged, as the API expects alternating turns.
     */
    static JSONArray buildContents(List<ChatMessage> history, boolean nativeTools) throws Exception {
        JSONArray contents = new JSONArray();
        JSONObject current = null;
        Map<String, String> callApiIds = new HashMap<>();

        for (NativeHistory.Item item : NativeHistory.project(history, nativeTools, STATE_KIND)) {
            switch (item.kind) {
                case USER:
                case ASSISTANT: {
                    String role = item.kind == NativeHistory.Item.Kind.USER ? "user" : "model";
                    if (item.sourceMessage != null && item.sourceMessage.hasAttachments()) {
                        current = contentFor(contents, current, role);
                        JSONArray partsArr = current.getJSONArray("parts");
                        if (item.text != null && !item.text.trim().isEmpty()) {
                            partsArr.put(new JSONObject().put("text", item.text));
                        }
                        for (ChatAttachment att : item.sourceMessage.getAttachments()) {
                            if (att.getMimeType() != null && att.getMimeType().startsWith("image/") && att.getBase64Data() != null) {
                                JSONObject inlineData = new JSONObject();
                                inlineData.put("mimeType", att.getMimeType());
                                inlineData.put("data", att.getBase64Data());
                                partsArr.put(new JSONObject().put("inlineData", inlineData));
                            } else if (att.getBase64Data() != null) {
                                partsArr.put(new JSONObject().put("text", "[Attachment: " + att.getName() + " (" + att.getMimeType() + ")]"));
                            }
                        }
                    } else if (item.text != null && !item.text.trim().isEmpty()) {
                        JSONObject last = lastPart(current, role);
                        if (last != null && last.has("text")) {
                            last.put("text", last.getString("text") + "\n\n" + item.text);
                        } else {
                            current = contentFor(contents, current, role);
                            current.getJSONArray("parts").put(new JSONObject().put("text", item.text));
                        }
                    }
                    break;
                }
                case ASSISTANT_CALLS: {
                    current = new JSONObject().put("role", "model").put("parts", new JSONArray());
                    contents.put(current);
                    for (NativeHistory.Call call : item.calls) {
                        JSONObject part = new JSONObject(call.state);
                        JSONObject functionCall = part.optJSONObject("functionCall");
                        String apiId = functionCall != null ? functionCall.optString("id", "") : "";
                        if (!apiId.isEmpty()) callApiIds.put(call.id, apiId);
                        current.getJSONArray("parts").put(part);
                    }
                    break;
                }
                default: {
                    JSONObject response = new JSONObject().put(item.error ? "error" : "result", item.text);
                    JSONObject functionResponse = new JSONObject().put("name", item.call.name).put("response", response);
                    String apiId = callApiIds.get(item.call.id);
                    if (apiId != null) functionResponse.put("id", apiId);
                    current = contentFor(contents, current, "user");
                    current.getJSONArray("parts").put(new JSONObject().put("functionResponse", functionResponse));
                    break;
                }
            }
        }

        // Gemini API requires first content turn to be "user"
        if (contents.length() > 0) {
            JSONObject first = contents.getJSONObject(0);
            if (!"user".equals(first.optString("role"))) {
                first.put("role", "user");
            }
        }
        return contents;
    }

    /** The last part of {@code current} when it belongs to {@code role}, else null. */
    private static JSONObject lastPart(JSONObject current, String role) {
        if (current == null || !role.equals(current.optString("role"))) return null;
        JSONArray parts = current.optJSONArray("parts");
        return parts != null && parts.length() > 0 ? parts.optJSONObject(parts.length() - 1) : null;
    }

    /** {@code current} if it is a turn of {@code role}, else a new turn appended to {@code contents}. */
    private static JSONObject contentFor(JSONArray contents, JSONObject current, String role) throws Exception {
        if (current != null && role.equals(current.optString("role"))) return current;
        JSONObject created = new JSONObject().put("role", role).put("parts", new JSONArray());
        contents.put(created);
        return created;
    }

    /** The function calls of the first candidate with the raw part each came in (it may carry a thought signature). */
    private List<AiResponse.ToolCall> parseToolCalls(String rawResult) {
        List<AiResponse.ToolCall> calls = new ArrayList<>();
        try {
            JSONArray candidates = new JSONObject(extractBody(rawResult)).optJSONArray("candidates");
            JSONObject content = candidates != null && candidates.length() > 0
                    ? candidates.getJSONObject(0).optJSONObject("content") : null;
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            for (int i = 0; parts != null && i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                JSONObject functionCall = part.optJSONObject("functionCall");
                if (functionCall == null) continue;
                String id = functionCall.optString("id", "");
                calls.add(new AiResponse.ToolCall(id.isEmpty() ? newCallId() : id,
                        toolCallObject(functionCall.optString("name"), functionCall.optJSONObject("args")),
                        part.toString(), STATE_KIND));
            }
        } catch (Exception e) {
            LogViewerService.getInstance().w(TAG, "Could not read structured function calls: " + e.getMessage());
        }
        return calls;
    }

    /** Only these models accept thinkingConfig; others reject it with HTTP 400. */
    static boolean supportsThoughts(String model) {
        if (model == null) return false;
        String name = model.toLowerCase(java.util.Locale.ROOT);
        if (name.contains("gemini-flash-latest") || name.contains("gemini-pro-latest")) return true; // aliases of current thinking models
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("gemini-(\\d+)(?:\\.(\\d+))?").matcher(name);
        if (!m.find()) return false;
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        return major > 2 || (major == 2 && minor >= 5);
    }

    /** The thought-summary parts of the first candidate, or null when there are none. */
    private String parseThoughts(String rawResult) {
        try {
            JSONArray candidates = new JSONObject(extractBody(rawResult)).optJSONArray("candidates");
            JSONObject content = candidates != null && candidates.length() > 0
                    ? candidates.getJSONObject(0).optJSONObject("content") : null;
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            StringBuilder thoughts = new StringBuilder();
            for (int i = 0; parts != null && i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                if (part.optBoolean("thought", false) && !part.optString("text", "").isEmpty()) {
                    if (thoughts.length() > 0) thoughts.append('\n');
                    thoughts.append(part.getString("text"));
                }
            }
            return thoughts.length() > 0 ? thoughts.toString().trim() : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String parseGeminiResponse(String rawResult) {
        try {
            String rawJson = extractBody(rawResult);
            JSONObject json = new JSONObject(rawJson);
            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates != null && candidates.length() > 0) {
                JSONObject firstCand = candidates.getJSONObject(0);

                if (firstCand.has("content")) {
                    JSONObject content = firstCand.optJSONObject("content");
                    if (content != null) {
                        JSONArray parts = content.optJSONArray("parts");
                        if (parts != null) {
                            StringBuilder text = new StringBuilder();
                            StringBuilder calls = new StringBuilder();
                            for (int i = 0; i < parts.length(); i++) {
                                JSONObject part = parts.getJSONObject(i);
                                if (part.optBoolean("thought", false)) continue;
                                text.append(part.optString("text", ""));
                                JSONObject functionCall = part.optJSONObject("functionCall");
                                if (functionCall != null) {
                                    if (calls.length() > 0) calls.append('\n');
                                    calls.append(toolCallContent(functionCall.optString("name"), functionCall.optJSONObject("args")));
                                }
                            }
                            String reply = text.toString().trim();
                            if (calls.length() > 0) {
                                return reply.isEmpty() ? calls.toString() : reply + "\n" + calls;
                            }
                            if (!reply.isEmpty()) {
                                return reply;
                            }
                        }
                    }
                }

                // Fallback if no text or function call was returned
                String finishReason = firstCand.optString("finishReason", "");
                String finishMessage = firstCand.optString("finishMessage", "");

                if (!finishMessage.trim().isEmpty()) {
                    LogViewerService.getInstance().w(TAG, "Gemini text was empty. Recovered finishMessage: " + finishMessage);
                    return finishMessage;
                }

                if (!finishReason.trim().isEmpty() && !"STOP".equals(finishReason)) {
                    LogViewerService.getInstance().w(TAG, "Gemini response stopped with finishReason: " + finishReason);
                    return "Error: Gemini model stopped response with reason: " + finishReason;
                }
            }
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Error parsing Gemini response JSON", e);
        }
        return "Error: No response text generated by Gemini.";
    }

    private String parseErrorResponse(String rawJson, int statusCode) {
        if (rawJson != null && !rawJson.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(rawJson);
                if (json.has("error")) {
                    JSONObject errorObj = json.getJSONObject("error");
                    String message = errorObj.optString("message", null);
                    String status = errorObj.optString("status", null);

                    if ("API_KEY_INVALID".equalsIgnoreCase(status) || (message != null && message.toLowerCase().contains("api key not valid"))) {
                        return "Invalid Gemini API Key. Please check your token.";
                    }
                    if ("RESOURCE_EXHAUSTED".equalsIgnoreCase(status) || (message != null && message.toLowerCase().contains("quota"))) {
                        return "Quota exceeded or API not billed. Please check your Google AI account quota.";
                    }
                    if (message != null && !message.trim().isEmpty()) {
                        return message.trim();
                    }
                }
            } catch (Exception ignored) {}
        }
        switch (statusCode) {
            case 400: return "Bad request or invalid parameters (HTTP 400).";
            case 401:
            case 403: return "Gemini API Key unauthorized or permission denied (HTTP " + statusCode + ").";
            case 404: return "Requested Gemini model not found (HTTP 404).";
            case 429: return "Rate limit or quota exceeded (HTTP 429).";
            default: return "Gemini request failed (HTTP " + statusCode + "). Check network or API Key.";
        }
    }

    /** Strips JSON Schema keywords rejected by Gemini functionDeclarations (e.g. $schema, additionalProperties). */
    public static JSONObject sanitizeSchemaForGemini(JSONObject schema) {
        if (schema == null) return null;
        try {
            JSONObject out = new JSONObject();
            Object rawType = schema.opt("type");
            if (rawType instanceof JSONArray) {
                JSONArray types = (JSONArray) rawType;
                String primary = null;
                boolean nullable = false;
                for (int i = 0; i < types.length(); i++) {
                    String t = types.optString(i, "");
                    if ("null".equalsIgnoreCase(t)) nullable = true;
                    else if (primary == null && !t.isEmpty()) primary = t;
                }
                if (primary != null) out.put("type", primary);
                if (nullable) out.put("nullable", true);
            } else if (rawType instanceof String && !((String) rawType).isEmpty()) {
                out.put("type", rawType);
            } else if (schema.has("properties")) {
                out.put("type", "object");
            }

            if (schema.has("description")) out.put("description", schema.optString("description", ""));
            if (schema.optBoolean("nullable", false)) out.put("nullable", true);

            JSONArray enumArr = schema.optJSONArray("enum");
            if (enumArr != null && enumArr.length() > 0) {
                JSONArray cleanEnum = new JSONArray();
                for (int i = 0; i < enumArr.length(); i++) {
                    Object v = enumArr.opt(i);
                    if (v != null && v != JSONObject.NULL) cleanEnum.put(String.valueOf(v));
                }
                if (cleanEnum.length() > 0) out.put("enum", cleanEnum);
            }

            JSONObject props = schema.optJSONObject("properties");
            if (props != null) {
                JSONObject cleanProps = new JSONObject();
                java.util.Iterator<String> keys = props.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    JSONObject propSchema = props.optJSONObject(k);
                    if (propSchema != null) {
                        JSONObject sanitizedProp = sanitizeSchemaForGemini(propSchema);
                        if (sanitizedProp != null) cleanProps.put(k, sanitizedProp);
                    }
                }
                if (cleanProps.length() > 0) out.put("properties", cleanProps);
            }

            JSONArray required = schema.optJSONArray("required");
            if (required != null && required.length() > 0) {
                JSONObject keptProps = out.optJSONObject("properties");
                JSONArray cleanReq = new JSONArray();
                for (int i = 0; i < required.length(); i++) {
                    String r = required.optString(i, "");
                    if (!r.isEmpty() && (keptProps == null || keptProps.has(r))) cleanReq.put(r);
                }
                if (cleanReq.length() > 0) out.put("required", cleanReq);
            }

            JSONObject items = schema.optJSONObject("items");
            if (items != null) {
                JSONObject sanitizedItems = sanitizeSchemaForGemini(items);
                if (sanitizedItems != null) out.put("items", sanitizedItems);
            } else if ("array".equalsIgnoreCase(out.optString("type", ""))) {
                out.put("items", new JSONObject().put("type", "string"));
            }

            if (!out.has("type")) out.put("type", "string");
            return out;
        } catch (Exception e) {
            return schema;
        }
    }
}
