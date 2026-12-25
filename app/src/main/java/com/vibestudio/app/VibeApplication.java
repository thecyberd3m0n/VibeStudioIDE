package com.vibestudio.app;

import android.app.Application;
import com.vibestudio.app.chat.provider.GithubCopilotAiProvider;
import com.vibestudio.app.logging.CrashHandler;
import com.vibestudio.app.lsp.LanguageServerManager;
import com.vibestudio.app.service.LogViewerService;

public class VibeApplication extends Application {

    private static VibeApplication sInstance;

    public static VibeApplication getInstance() {
        return sInstance;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;

        CrashHandler.getInstance().init(this);
        LogViewerService.getInstance().startLogcatCapture();
        GithubCopilotAiProvider.initEditorVersion(this);
        LanguageServerManager.getInstance().init(this);
    }
}
