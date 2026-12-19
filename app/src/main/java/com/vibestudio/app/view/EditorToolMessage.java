package com.vibestudio.app.view;

import android.content.Context;
import android.os.Build;
import android.text.Html;
import android.text.Spanned;

import com.vibestudio.app.R;
import com.vibestudio.app.chat.model.ChatMessage;
import com.vibestudio.app.tab.TabType;

import org.json.JSONObject;

public class EditorToolMessage extends BaseToolMessageView {

    public EditorToolMessage(Context context) {
        super(context);
    }

    @Override
    protected String getToolIcon() {
        return "📝";
    }

    @Override
    protected int getToolIconRes() {
        return R.drawable.ic_tool_editor;
    }

    @Override
    protected String getHeaderTitle() {
        return "Editor Tool Used";
    }

    @Override
    protected int getTargetNavigationIndex() {
        return 7; // Editor Tab
    }

    @Override
    protected TabType getTargetTabType() {
        return TabType.EDITOR;
    }

    @Override
    protected CharSequence formatToolContent(ChatMessage msg) {
        if (msg == null) return "";
        String text = msg.getText();
        if (text != null && text.contains("[MCP Tool Execution Output")) {
            return null;
        }
        CharSequence formattedContent = text;

        if (text != null && text.contains("{") && text.contains("\"tool\"")) {
            try {
                int jsonStart = text.indexOf("{");
                int jsonEnd = text.lastIndexOf("}");
                if (jsonStart != -1 && jsonEnd > jsonStart) {
                    JSONObject toolCallObj = new JSONObject(text.substring(jsonStart, jsonEnd + 1).trim());
                    String toolName = toolCallObj.optString("tool");
                    JSONObject args = toolCallObj.optJSONObject("args");
                    if (args == null) args = new JSONObject();

                    String path = args.optString("path", "");

                    if ("editor_open".equalsIgnoreCase(toolName)) {
                        formattedContent = "Opened in editor: " + path;
                    } else if ("editor_read_file".equalsIgnoreCase(toolName)) {
                        int start = args.optInt("start_line", 1);
                        int end = args.optInt("end_line", 100);
                        formattedContent = "Reading " + path + " (lines " + start + "-" + end + ")";
                    } else if ("editor_replace_lines".equalsIgnoreCase(toolName)) {
                        int start = args.optInt("start_line", 1);
                        int end = args.optInt("end_line", start);
                        String newContent = args.optString("new_content", "");

                        int addedLines = newContent.isEmpty() ? 0 : newContent.split("\r?\n", -1).length;
                        int removedLines = Math.max(0, end - start + 1);

                        String lineRange = (start == end) ? " [line " + start + "]" : " [lines " + start + "-" + end + "]";
                        String addHex = String.format("#%06X", 0xFFFFFF & getContext().getColor(R.color.vibe_accent_teal));
                        String delHex = String.format("#%06X", 0xFFFFFF & getContext().getColor(R.color.vibe_error_red));
                        String diffHtml = "Updated " + path + lineRange + " ("
                                + "<font color=\"" + addHex + "\">+" + addedLines + "</font>, "
                                + "<font color=\"" + delHex + "\">-" + removedLines + "</font>)";

                        formattedContent = parseHtml(diffHtml);

                    } else if ("editor_insert_lines".equalsIgnoreCase(toolName)) {
                        int line = args.optInt("line", 1);
                        String content = args.optString("content", "");

                        int addedLines = content.isEmpty() ? 0 : content.split("\r?\n", -1).length;
                        int removedLines = 0;

                        String addHex = String.format("#%06X", 0xFFFFFF & getContext().getColor(R.color.vibe_accent_teal));
                        String delHex = String.format("#%06X", 0xFFFFFF & getContext().getColor(R.color.vibe_error_red));
                        String diffHtml = "Updated " + path + " [at line " + line + "] ("
                                + "<font color=\"" + addHex + "\">+" + addedLines + "</font>, "
                                + "<font color=\"" + delHex + "\">-" + removedLines + "</font>)";

                        formattedContent = parseHtml(diffHtml);

                    } else if ("editor_search_replace".equalsIgnoreCase(toolName)) {
                        formattedContent = "Replaced pattern in " + path + ": '" + args.optString("search", "") + "' -> '" + args.optString("replace", "") + "'";
                    } else if ("editor_save".equalsIgnoreCase(toolName)) {
                        formattedContent = "Saved changes to " + path;
                    } else {
                        formattedContent = toolName + "(" + args.toString() + ")";
                    }
                }
            } catch (Exception ignored) {}
        }

        return formattedContent;
    }

    private Spanned parseHtml(String html) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY);
        } else {
            return Html.fromHtml(html);
        }
    }
}
