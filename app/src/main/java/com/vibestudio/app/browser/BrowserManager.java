package com.vibestudio.app.browser;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.net.Uri;
import android.webkit.WebResourceResponse;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;

import com.vibestudio.app.mcp.PathResolver;
import com.vibestudio.app.service.LogViewerService;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class BrowserManager {

    private static final String TAG = "BrowserManager";
    private static final String DEFAULT_URL = "https://google.com";
    private static final int MAX_BROWSER_LOGS = 200;
    private static BrowserManager sInstance;

    private final Handler mMainHandler = new Handler(Looper.getMainLooper());
    private final Deque<String> mBrowserLogBuffer = new ArrayDeque<>();
    private ValueCallback<Uri[]> mPendingFilePathCallback;
    private static final long ATTACHMENT_TIMEOUT_MS = 5000;

    private static class PendingAttachment {
        final Uri uri;
        final Runnable timeoutRunnable;

        PendingAttachment(Uri uri, Runnable timeoutRunnable) {
            this.uri = uri;
            this.timeoutRunnable = timeoutRunnable;
        }
    }

    private final Map<WebView, PendingAttachment> mPendingAttachments = new WeakHashMap<>();

    public synchronized Uri clearPendingAttachment(final WebView webView, String reason) {
        if (webView == null) return null;
        PendingAttachment attachment = mPendingAttachments.remove(webView);
        if (attachment != null) {
            if (attachment.timeoutRunnable != null) {
                mMainHandler.removeCallbacks(attachment.timeoutRunnable);
            }
            addBrowserLog("INFO", TAG, "Cleared pending attachment (" + reason + "): " + attachment.uri);
            return attachment.uri;
        }
        return null;
    }

    public interface BrowserStateListener {
        void onUrlChanged(WebView view, String newUrl);
        void onTitleChanged(WebView view, String title);
        void onFaviconChanged(WebView view, Bitmap favicon);
        default void onShowFileChooser(WebView view, ValueCallback<Uri[]> filePathCallback, WebChromeClient.FileChooserParams fileChooserParams) {}
    }

    private final Map<WebView, BrowserStateListener> mStateListeners = new WeakHashMap<>();

    private BrowserManager() {}

    public static synchronized BrowserManager getInstance() {
        if (sInstance == null) {
            sInstance = new BrowserManager();
        }
        return sInstance;
    }

    public void setStateListener(WebView webView, BrowserStateListener listener) {
        if (webView == null) return;
        if (listener == null) {
            mStateListeners.remove(webView);
        } else {
            mStateListeners.put(webView, listener);
        }
    }

    public WebView createWebView(final Context context) {
        if (context == null) return null;

        final AtomicReference<WebView> ref = new AtomicReference<>();
        if (Looper.myLooper() == Looper.getMainLooper()) {
            ref.set(createWebViewInternal(context));
        } else {
            final CountDownLatch latch = new CountDownLatch(1);
            mMainHandler.post(() -> {
                try {
                    ref.set(createWebViewInternal(context));
                } finally {
                    latch.countDown();
                }
            });
            try {
                latch.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {}
        }

        return ref.get();
    }

    private Context getEffectiveActivityContext(Context context) {
        if (context == null) return null;
        if (context instanceof Activity) {
            return context;
        }
        Context current = context;
        while (current instanceof ContextWrapper) {
            if (current instanceof Activity) {
                return current;
            }
            current = ((ContextWrapper) current).getBaseContext();
        }
        return context;
    }

    private WebView createWebViewInternal(Context context) {
        if (context == null) return null;
        Context actContext = getEffectiveActivityContext(context);
        try {
            LogViewerService.getInstance().i("BrowserManager", "createWebViewInternal with context: " + actContext);
            WebView webView = new WebView(actContext);
            
            ViewGroup.LayoutParams lp = new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            webView.setLayoutParams(lp);

            setupWebViewSettings(webView);
            addBrowserLog("INFO", TAG, "WebView initialized.");
            webView.loadUrl(DEFAULT_URL);

            return webView;
        } catch (Exception e) {
            LogViewerService.getInstance().e(TAG, "Failed to initialize WebView: " + e.getMessage(), e);
            addBrowserLog("ERROR", TAG, "Failed to initialize WebView: " + e.getMessage());
            return null;
        }
    }

    private void setupWebViewSettings(final WebView webView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            WebView.setWebContentsDebuggingEnabled(true);
        }
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return super.shouldInterceptRequest(view, request);
            }
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Deprecated
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                clearPendingAttachment(view, "page navigation started");
                addBrowserLog("INFO", "WebViewPage", "Page load started: " + url);
                BrowserStateListener listener = mStateListeners.get(view);
                if (listener != null) {
                    listener.onUrlChanged(view, url);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                String title = view.getTitle();
                addBrowserLog("INFO", "WebViewPage", "Page load finished: " + url + (title != null ? " (" + title + ")" : ""));
                BrowserStateListener listener = mStateListeners.get(view);
                if (listener != null) {
                    listener.onUrlChanged(view, url);
                    if (title != null) {
                        listener.onTitleChanged(view, title);
                    }
                }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                super.onReceivedError(view, errorCode, description, failingUrl);
                addBrowserLog("ERROR", "WebViewPage", "Error (" + errorCode + "): " + description + " at " + failingUrl);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                super.onReceivedError(view, request, error);
                if (request != null && request.isForMainFrame() && error != null) {
                    addBrowserLog("ERROR", "WebViewPage", "MainFrame Error (" + error.getErrorCode() + "): " + error.getDescription() + " at " + request.getUrl());
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(final WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                final Uri autoUri = clearPendingAttachment(webView, "completed");
                addBrowserLog("INFO", "WebViewFileChooser", "onShowFileChooser triggered by Chromium. PendingUri: " + autoUri);

                if (autoUri != null) {
                    if (filePathCallback != null) {
                        filePathCallback.onReceiveValue(new Uri[]{ autoUri });
                        addBrowserLog("INFO", "WebViewFileChooser", "Successfully passed Uri[] to Chromium filePathCallback: " + autoUri);
                    } else {
                        addBrowserLog("WARNING", "WebViewFileChooser", "filePathCallback is null!");
                    }
                    return true;
                }
                if (mPendingFilePathCallback != null) {
                    try {
                        mPendingFilePathCallback.onReceiveValue(null);
                    } catch (Exception ignored) {}
                }
                mPendingFilePathCallback = filePathCallback;
                addBrowserLog("INFO", "WebViewFileChooser", "File chooser requested by page (manual user interaction).");

                BrowserStateListener listener = mStateListeners.get(webView);
                if (listener != null) {
                    mMainHandler.post(() -> listener.onShowFileChooser(webView, filePathCallback, fileChooserParams));
                }
                return true;
            }
            @Override
            public boolean onConsoleMessage(ConsoleMessage consoleMessage) {
                if (consoleMessage != null) {
                    String level = consoleMessage.messageLevel() != null ? consoleMessage.messageLevel().name() : "INFO";
                    String msg = consoleMessage.message() + " [" + consoleMessage.sourceId() + ":" + consoleMessage.lineNumber() + "]";
                    addBrowserLog(level, "JSConsole", msg);
                }
                return super.onConsoleMessage(consoleMessage);
            }

            @Override
            public void onReceivedTitle(WebView view, String title) {
                super.onReceivedTitle(view, title);
                BrowserStateListener listener = mStateListeners.get(view);
                if (listener != null && title != null) {
                    listener.onTitleChanged(view, title);
                }
            }

            @Override
            public void onReceivedIcon(WebView view, Bitmap icon) {
                super.onReceivedIcon(view, icon);
                BrowserStateListener listener = mStateListeners.get(view);
                if (listener != null && icon != null) {
                    listener.onFaviconChanged(view, icon);
                }
            }
        });
    }

    public synchronized void addBrowserLog(String level, String tag, String message) {
        String logEntry = "[" + level + "] [" + tag + "]: " + message;
        if (mBrowserLogBuffer.size() >= MAX_BROWSER_LOGS) {
            mBrowserLogBuffer.removeFirst();
        }
        mBrowserLogBuffer.addLast(logEntry);
        LogViewerService.getInstance().i("BrowserLog", logEntry);
    }

    public synchronized String getBrowserLogs(int maxLines, String grepPattern, String levelFilter) {
        List<String> filtered = new ArrayList<>();
        for (String line : mBrowserLogBuffer) {
            if (line.trim().isEmpty()) continue;

            if (levelFilter != null && !levelFilter.isEmpty()) {
                if (!line.toUpperCase().contains("[" + levelFilter.toUpperCase() + "]")) {
                    continue;
                }
            }

            if (grepPattern != null && !grepPattern.isEmpty()) {
                if (!line.toLowerCase().contains(grepPattern.toLowerCase())) {
                    continue;
                }
            }

            filtered.add(line);
        }

        int start = Math.max(0, filtered.size() - maxLines);
        List<String> subList = filtered.subList(start, filtered.size());

        StringBuilder sb = new StringBuilder();
        for (String l : subList) {
            sb.append(l).append("\n");
        }
        return sb.toString();
    }


    public boolean isWebViewAvailable(WebView webView) {
        return webView != null;
    }

    public String getCurrentUrl(final WebView webView) {
        if (webView == null) return "Error: WebView not initialized.";

        final AtomicReference<String> urlRef = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);

        mMainHandler.post(() -> {
            try {
                urlRef.set(webView.getUrl() != null ? webView.getUrl() : "");
            } catch (Exception e) {
                urlRef.set("");
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {}

        return urlRef.get();
    }

    public String getCurrentTitle(final WebView webView) {
        if (webView == null) return "";

        final AtomicReference<String> titleRef = new AtomicReference<>("");
        final CountDownLatch latch = new CountDownLatch(1);

        mMainHandler.post(() -> {
            try {
                titleRef.set(webView.getTitle() != null ? webView.getTitle() : "");
            } catch (Exception e) {
                titleRef.set("");
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {}

        return titleRef.get();
    }

    public String setUserAgent(final WebView webView, final String userAgent) {
        if (webView == null) return "Error: WebView not initialized.";

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> resultRef = new AtomicReference<>("");

        mMainHandler.post(() -> {
            try {
                webView.getSettings().setUserAgentString(userAgent);
                String msg = "User-Agent updated successfully: " + userAgent;
                addBrowserLog("INFO", TAG, msg);
                resultRef.set(msg);
            } catch (Exception e) {
                String errorMsg = "Error setting User-Agent: " + e.getMessage();
                addBrowserLog("ERROR", TAG, errorMsg);
                resultRef.set(errorMsg);
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(2, TimeUnit.SECONDS);
            return resultRef.get();
        } catch (InterruptedException e) {
            return "Error: Interrupted while setting User-Agent.";
        }
    }

    public String resetCookies() {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> resultRef = new AtomicReference<>("");

        mMainHandler.post(() -> {
            try {
                CookieManager cookieManager = CookieManager.getInstance();
                cookieManager.removeAllCookies(new ValueCallback<Boolean>() {
                    @Override
                    public void onReceiveValue(Boolean success) {
                        String msg = Boolean.TRUE.equals(success) ? "Cookies reset successfully." : "Failed to reset cookies.";
                        addBrowserLog("INFO", TAG, msg);
                        resultRef.set(msg);
                        latch.countDown();
                    }
                });
                cookieManager.flush();
            } catch (Exception e) {
                String errorMsg = "Error resetting cookies: " + e.getMessage();
                addBrowserLog("ERROR", TAG, errorMsg);
                resultRef.set(errorMsg);
                latch.countDown();
            }
        });

        try {
            if (latch.await(3, TimeUnit.SECONDS)) {
                return resultRef.get();
            } else {
                return "Error: Timeout while resetting cookies.";
            }
        } catch (InterruptedException e) {
            return "Error: Interrupted while resetting cookies.";
        }
    }

    public String navigate(final WebView webView, final String url) {
        if (webView == null) return "Error: WebView not initialized.";
        clearPendingAttachment(webView, "navigation requested");

        String finalUrl = url;
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            if (url.startsWith("localhost") || url.startsWith("127.0.0.1")) {
                finalUrl = "http://" + url;
            } else {
                finalUrl = "https://" + url;
            }
        }

        final String urlToLoad = finalUrl;
        addBrowserLog("INFO", TAG, "Navigating to: " + urlToLoad);
        // loadUrl on the main handler: never block the caller (UI thread) on the CDP socket.
        mMainHandler.post(() -> webView.loadUrl(urlToLoad));
        return "Navigating to " + urlToLoad;
    }

    public String executeJs(final WebView webView, final String script) {
        if (webView == null) return "Error: WebView not initialized.";

        addBrowserLog("DEBUG", TAG, "Evaluating JS: " + script);
        try {
            JSONObject params = new JSONObject();
            params.put("expression", script);
            params.put("returnByValue", true);
            params.put("awaitPromise", true);
            params.put("userGesture", true);

            String cdpResult = CdpLocalClient.executeCdp(webView, "Runtime.evaluate", params);
            if (cdpResult != null && !cdpResult.startsWith("Native CDP Error:")) {
                try {
                    JSONObject response = new JSONObject(cdpResult);
                    if (response.has("result")) {
                        JSONObject resultObj = response.getJSONObject("result");
                        if (resultObj.has("exceptionDetails")) {
                            JSONObject exception = resultObj.getJSONObject("exceptionDetails");
                            return "Error executing JS: " + exception.optString("text", "JS Exception");
                        }
                        if (resultObj.has("result")) {
                            JSONObject valueObj = resultObj.getJSONObject("result");
                            if (valueObj.has("value")) {
                                return valueObj.optString("value");
                            } else if (valueObj.has("description")) {
                                return valueObj.optString("description");
                            } else if ("undefined".equals(valueObj.optString("type"))) {
                                return "undefined";
                            }
                        }
                    }
                } catch (Exception ignored) {}
                return cdpResult;
            }
        } catch (Exception e) {
            addBrowserLog("DEBUG", TAG, "CDP Runtime.evaluate fallback to native evaluateJavascript: " + e.getMessage());
        }

        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<String> resultRef = new AtomicReference<>("");

        mMainHandler.post(() -> {
            try {
                webView.evaluateJavascript(script, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        String res = value != null ? value : "";
                        addBrowserLog("DEBUG", TAG, "JS Result: " + res);
                        resultRef.set(res);
                        latch.countDown();
                    }
                });
            } catch (Exception e) {
                String errorMsg = "Error executing JS: " + e.getMessage();
                addBrowserLog("ERROR", TAG, errorMsg);
                resultRef.set(errorMsg);
                latch.countDown();
            }
        });

        try {
            if (latch.await(5, TimeUnit.SECONDS)) {
                return resultRef.get();
            } else {
                return "Error: JS execution timed out.";
            }
        } catch (InterruptedException e) {
            return "Error: JS execution interrupted.";
        }
    }

    public String click(final WebView webView, final String selector) {
        if (webView == null) return "Error: WebView not initialized.";

        addBrowserLog("INFO", TAG, "Clicking selector: " + selector);
        String script = "(function() { " +
                "  var el = document.querySelector('" + selector.replace("'", "\\'") + "'); " +
                "  if (!el) return 'Element not found: " + selector.replace("'", "\\'") + "'; " +
                "  el.click(); " +
                "  return 'Clicked successfully'; " +
                "})();";
        return executeJs(webView, script);
    }

    public String type(final WebView webView, final String selector, final String text) {
        if (webView == null) return "Error: WebView not initialized.";

        addBrowserLog("INFO", TAG, "Typing text into selector: " + selector);
        String escapedText = text.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n");
        String script = "(function() { " +
                "  var el = document.querySelector('" + selector.replace("'", "\\'") + "'); " +
                "  if (!el) return 'Element not found: " + selector.replace("'", "\\'") + "'; " +
                "  el.focus(); " +
                "  var nativeSetter = (Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype, 'value') || {}).set " +
                "    || (Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype, 'value') || {}).set; " +
                "  if (nativeSetter) { nativeSetter.call(el, '" + escapedText + "'); } else { el.value = '" + escapedText + "'; } " +
                "  el.dispatchEvent(new Event('input', { bubbles: true })); " +
                "  el.dispatchEvent(new Event('change', { bubbles: true })); " +
                "  return 'Text entered successfully'; " +
                "})();";
        return executeJs(webView, script);
    }

    public JSONObject takeScreenshot(final WebView webView, final Context context) {
        final JSONObject result = new JSONObject();
        if (webView == null) {
            try {
                result.put("status", "error");
                result.put("message", "WebView not initialized.");
            } catch (Exception ignored) {}
            return result;
        }

        final CountDownLatch latch = new CountDownLatch(1);

        mMainHandler.post(() -> {
            try {
                addBrowserLog("INFO", TAG, "Taking WebView screenshot.");
                int width = webView.getWidth();
                int height = webView.getHeight();
                if (width <= 0) width = 1080;
                if (height <= 0) height = 1920;

                if (webView.getWidth() <= 0 || webView.getHeight() <= 0) {
                    webView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                    webView.layout(0, 0, width, height);
                }

                Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bitmap);
                webView.draw(canvas);

                // Compress to fit ~64KB (base64 + JSON escaping) so the agent can actually read it.
                final int budget = 64 * 1024 - 512;
                float scale = 1f;
                byte[] byteArray = null;
                String base64Image = "";
                int[] qualities = {70, 50, 35};
                outer:
                while (true) {
                    int sw = Math.max(1, (int) (width * scale));
                    int sh = Math.max(1, (int) (height * scale));
                    Bitmap b = scale == 1f ? bitmap : Bitmap.createScaledBitmap(bitmap, sw, sh, true);
                    try {
                        for (int q : qualities) {
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            b.compress(Bitmap.CompressFormat.JPEG, q, bo);
                            byteArray = bo.toByteArray();
                            base64Image = Base64.encodeToString(byteArray, Base64.NO_WRAP);
                            int escaped = base64Image.length();
                            for (int i = 0; i < base64Image.length(); i++) if (base64Image.charAt(i) == '/') escaped++;
                            if (escaped <= budget) break outer;
                        }
                    } finally {
                        if (b != bitmap) b.recycle();
                    }
                    if (sw == 1 && sh == 1) break;
                    scale *= 0.8f;
                }
                bitmap.recycle();

                String filePath = "";
                if (context != null) {
                    File file = new File(context.getCacheDir(), "webview_screenshot_" + System.currentTimeMillis() + ".jpg");
                    FileOutputStream fos = new FileOutputStream(file);
                    fos.write(byteArray);
                    fos.close();
                    filePath = file.getAbsolutePath();
                }
                result.put("image_mime", "image/jpeg");


                result.put("status", "success");
                result.put("image_base64", base64Image);
                result.put("file_path", filePath);
                result.put("width", width);
                result.put("height", height);

            } catch (Exception e) {
                try {
                    result.put("status", "error");
                    result.put("message", e.getMessage());
                } catch (Exception ignored) {}
            } finally {
                latch.countDown();
            }
        });

        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {}

        return result;
    }

    /** Draws the WebView natively at the requested CSS size (no CDP). Returns encoded bytes or null. */
    private byte[] nativeSizedCapture(final WebView webView, final int width, final int height,
                                      final float deviceScale, final boolean jpeg, final int quality) {
        final byte[][] out = new byte[1][];
        final CountDownLatch latch = new CountDownLatch(1);
        mMainHandler.post(() -> {
            final int ol = webView.getLeft(), ot = webView.getTop(), or = webView.getRight(), ob = webView.getBottom();
            try {
                int pw = Math.max(1, Math.round(width * deviceScale));
                int ph = Math.max(1, Math.round(height * deviceScale));
                webView.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                webView.layout(0, 0, width, height);
                Bitmap bmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                c.scale(deviceScale, deviceScale);
                webView.draw(c);
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                bmp.compress(jpeg ? Bitmap.CompressFormat.JPEG : Bitmap.CompressFormat.PNG, jpeg ? quality : 100, bo);
                bmp.recycle();
                out[0] = bo.toByteArray();
            } catch (Throwable ignored) {
            } finally {
                try { webView.layout(ol, ot, or, ob); webView.requestLayout(); } catch (Throwable ignored) {}
                latch.countDown();
            }
        });
        try { latch.await(8, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return out[0];
    }


    /**
     * Capture a screenshot at an explicit viewport size via CDP (Emulation.setDeviceMetricsOverride +
     * Page.captureScreenshot). The full-resolution image is written to a file (outputPath, or the app
     * cache dir); the returned base64 is only a downscaled preview that fits the ~64KB tool budget.
     * The device-metrics override is always cleared afterwards.
     */
    public JSONObject takeScreenshotCdp(final WebView webView, final Context context, int width, int height,
                                        double deviceScale, boolean fullPage, String format, int quality,
                                        int waitMs, String outputPath, boolean mobile) {
        final JSONObject result = new JSONObject();
        try {
            if (webView == null) {
                result.put("status", "error");
                result.put("message", "WebView not initialized.");
                return result;
            }
            if (width < 100 || width > 8000 || height < 100 || height > 8000) {
                result.put("status", "error");
                result.put("message", "width/height must be between 100 and 8000.");
                return result;
            }
            if (deviceScale < 0.25) deviceScale = 0.25;
            if (deviceScale > 4) deviceScale = 4;
            boolean jpeg = "jpeg".equalsIgnoreCase(format) || "jpg".equalsIgnoreCase(format);
            if (quality < 1 || quality > 100) quality = 90;
            if (waitMs < 0) waitMs = 0;
            if (waitMs > 10000) waitMs = 10000;

            JSONObject m = new JSONObject();
            m.put("width", width);
            m.put("height", height);
            m.put("deviceScaleFactor", deviceScale);
            m.put("mobile", mobile);
            m.put("screenWidth", width);
            m.put("screenHeight", height);
            String setRes = CdpLocalClient.executeCdp(webView, "Emulation.setDeviceMetricsOverride", m);
            if (setRes == null || !setRes.trim().startsWith("{") || parseCdp(setRes, "Emulation.setDeviceMetricsOverride").has("error")) {
                result.put("status", "error");
                result.put("message", "Emulation.setDeviceMetricsOverride failed: " + setRes);
                return result;
            }

            try {
                if (waitMs > 0) {
                    try { Thread.sleep(waitMs); } catch (InterruptedException ignored) {}
                }
                JSONObject p = new JSONObject();
                p.put("format", jpeg ? "jpeg" : "png");
                if (jpeg) p.put("quality", quality);
                int capturedHeight = height;
                if (fullPage) {
                    String lm = CdpLocalClient.executeCdp(webView, "Page.getLayoutMetrics", new JSONObject());
                    JSONObject size = parseCdp(lm, "Page.getLayoutMetrics").optJSONObject("result");
                    size = size != null ? size.optJSONObject("cssContentSize") : null;
                    if (size != null && size.optDouble("height", 0) > 0) {
                        capturedHeight = (int) Math.min(16000, Math.ceil(size.optDouble("height")));
                        JSONObject clip = new JSONObject();
                        clip.put("x", 0);
                        clip.put("y", 0);
                        clip.put("width", width);
                        clip.put("height", capturedHeight);
                        clip.put("scale", 1);
                        p.put("clip", clip);
                        p.put("captureBeyondViewport", true);
                    }
                }
                String capRes = CdpLocalClient.executeCdp(webView, "Page.captureScreenshot", p);
                byte[] bytes = null;
                try {
                    JSONObject cap = parseCdp(capRes, "Page.captureScreenshot");
                    JSONObject capResult = cap.optJSONObject("result");
                    String data = capResult != null ? capResult.optString("data", "") : "";
                    if (!data.isEmpty()) bytes = Base64.decode(data, Base64.DEFAULT);
                } catch (Exception ignored) {}
                if (bytes == null) {
                    // CDP capture needs compositor frames, which a hidden WebView never produces.
                    // Fall back to drawing the view natively at the requested size.
                    bytes = nativeSizedCapture(webView, width, height, (float) deviceScale, jpeg, quality);
                    result.put("capture_mode", "native_fallback");
                }
                if (bytes == null) {
                    result.put("status", "error");
                    result.put("message", "Page.captureScreenshot failed and native fallback failed: " +
                            (capRes != null && capRes.length() > 300 ? capRes.substring(0, 300) : capRes));
                    return result;
                }


                File file;
                String ext = jpeg ? ".jpg" : ".png";
                if (outputPath != null && !outputPath.trim().isEmpty()) {
                    file = PathResolver.resolveFile(outputPath, context);
                } else {
                    file = new File(context != null ? context.getCacheDir() : new File("/data/local/tmp"),
                            "webview_shot_" + width + "x" + height + "_" + System.currentTimeMillis() + ext);
                }
                File parent = file.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                FileOutputStream fos = new FileOutputStream(file);
                fos.write(bytes);
                fos.close();

                // Downscaled JPEG preview that fits the ~64KB tool-result budget.
                Bitmap full = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                String previewB64 = "";
                if (full != null) {
                    final int budget = 64 * 1024 - 1024;
                    float scale = Math.min(1f, 720f / Math.max(1, full.getWidth()));
                    int[] qualities = {70, 50, 35};
                    outer:
                    while (true) {
                        int sw = Math.max(1, (int) (full.getWidth() * scale));
                        int sh = Math.max(1, (int) (full.getHeight() * scale));
                        Bitmap b = Bitmap.createScaledBitmap(full, sw, sh, true);
                        try {
                            for (int q : qualities) {
                                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                                b.compress(Bitmap.CompressFormat.JPEG, q, bo);
                                previewB64 = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
                                int escaped = previewB64.length();
                                for (int i = 0; i < previewB64.length(); i++) if (previewB64.charAt(i) == '/') escaped++;
                                if (escaped <= budget) break outer;
                            }
                        } finally {
                            if (b != full) b.recycle();
                        }
                        if (sw == 1 && sh == 1) break;
                        scale *= 0.8f;
                    }
                    result.put("pixel_width", full.getWidth());
                    result.put("pixel_height", full.getHeight());
                    full.recycle();
                }

                result.put("status", "success");
                result.put("image_mime", "image/jpeg");
                result.put("image_base64", previewB64);
                result.put("file_path", file.getAbsolutePath());
                result.put("file_mime", jpeg ? "image/jpeg" : "image/png");
                result.put("file_size_bytes", bytes.length);
                result.put("width", width);
                result.put("height", capturedHeight);
                result.put("device_scale_factor", deviceScale);
                result.put("note", "image_base64 is a downscaled preview; full-resolution image is at file_path.");
            } finally {
                try {
                    CdpLocalClient.executeCdp(webView, "Emulation.clearDeviceMetricsOverride", new JSONObject());
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            try {
                result.put("status", "error");
                result.put("message", String.valueOf(e.getMessage()));
            } catch (Exception ignored) {}
        }
        return result;
    }

    private static JSONObject parseCdp(String raw, String method) throws Exception {
        if (raw == null || !raw.trim().startsWith("{")) {
            throw new IllegalStateException(method + " failed: " + (raw == null ? "null" : (raw.length() > 300 ? raw.substring(0, 300) : raw)));
        }
        return new JSONObject(raw);
    }

    public void closeWebView(final WebView webView) {
        if (webView == null) return;
        clearPendingAttachment(webView, "webview closed");
        CdpLocalClient.closeSession(webView);
        mStateListeners.remove(webView);
        mMainHandler.post(() -> {
            try {
                webView.destroy();
            } catch (Exception ignored) {}
        });
    }

    public String attachFile(final Context context, final WebView webView, final String selector, final String filePath) {
        if (webView == null) return "Error: WebView not initialized.";
        if (filePath == null || filePath.trim().isEmpty()) {
            return "Error: File path is empty.";
        }

        File file = PathResolver.resolveFile(filePath, context);
        String resolvedPath = file.getAbsolutePath();
        if (!file.exists()) {
            return "Error: File not found: " + filePath + (resolvedPath.equals(filePath) ? "" : " (resolved: " + resolvedPath + ")");
        }

        Uri contentUri = null;
        if (context != null) {
            try {
                contentUri = FileProvider.getUriForFile(
                        context,
                        context.getPackageName() + ".fileprovider",
                        file);
            } catch (Exception e) {
                addBrowserLog("WARNING", TAG, "FileProvider error: " + e.getMessage() + ". Falling back to Uri.fromFile");
                contentUri = Uri.fromFile(file);
            }
        } else {
            contentUri = Uri.fromFile(file);
        }

        clearPendingAttachment(webView, "replaced");
        if (contentUri != null) {
            final Uri finalUri = contentUri;
            final Runnable timeoutRunnable = () -> {
                synchronized (BrowserManager.this) {
                    PendingAttachment existing = mPendingAttachments.get(webView);
                    if (existing != null && Objects.equals(existing.uri, finalUri)) {
                        mPendingAttachments.remove(webView);
                        addBrowserLog("WARNING", TAG, "Pending attachment timed out: " + finalUri);
                    }
                }
            };
            synchronized (this) {
                mPendingAttachments.put(webView, new PendingAttachment(finalUri, timeoutRunnable));
            }
            mMainHandler.postDelayed(timeoutRunnable, ATTACHMENT_TIMEOUT_MS);
        }

        addBrowserLog("INFO", TAG, "attachFile initiated. File: " + resolvedPath + ", Uri: " + contentUri + ", Selector: " + selector);

        String targetSelector = (selector != null && !selector.trim().isEmpty()) ? selector : "input[type='file']";
        addBrowserLog("INFO", TAG, "Executing native CDP click by selector on target selector: " + targetSelector);
        String cdpResult = CdpLocalClient.dispatchCdpClickBySelector(webView, targetSelector);
        addBrowserLog("INFO", TAG, "Initial CDP click result on '" + targetSelector + "': " + cdpResult);

        if (cdpResult != null && cdpResult.startsWith("Error")) {
            addBrowserLog("INFO", TAG, "CDP click returned error, attempting fallback JS click on: " + targetSelector);
            final String selEscaped = targetSelector.replace("'", "\\'");
            mMainHandler.post(() -> {
                try {
                    webView.evaluateJavascript(
                        "(function() { " +
                        "  var el = document.querySelector('" + selEscaped + "'); " +
                        "  if (el) { el.click(); return 'clicked'; } " +
                        "  return 'not_found'; " +
                        "})();", new ValueCallback<String>() {
                            @Override
                            public void onReceiveValue(String value) {
                                if (value == null || "null".equals(value) || value.contains("not_found")) {
                                    addBrowserLog("WARNING", TAG, "Fallback JS click failed to find element: " + targetSelector);
                                    clearPendingAttachment(webView, "element not found by fallback JS click");
                                }
                            }
                        });
                } catch (Exception e) {
                    addBrowserLog("WARNING", TAG, "Fallback JS click error: " + e.getMessage());
                    clearPendingAttachment(webView, "fallback JS click exception");
                }
            });
        }

        return "File attachment queued for '" + resolvedPath + "'. Native CDP click result: " + cdpResult;
    }

    public String uploadFile(final WebView webView, final String selector, final String filePath) {
        return attachFile(webView != null ? webView.getContext() : null, webView, selector, filePath);
    }

    public String executeCdpCommand(final WebView webView, final String method, final String paramsStr) {
        if (webView == null) return "Error: WebView not initialized.";
        addBrowserLog("INFO", TAG, "Executing CDP method: " + method + " with params: " + paramsStr);

        try {
            JSONObject params = new JSONObject(paramsStr != null && !paramsStr.trim().isEmpty() ? paramsStr : "{}");
            if ("Page.navigate".equalsIgnoreCase(method)) {
                String url = params.optString("url", "");
                return navigate(webView, url);
            } else if ("Page.reload".equalsIgnoreCase(method)) {
                mMainHandler.post(webView::reload);
                return "Page reload initiated via CDP.";
            } else {
                return CdpLocalClient.executeCdp(webView, method, params);
            }
        } catch (Exception e) {
            return "Error executing CDP command '" + method + "': " + e.getMessage();
        }
    }

}