package com.vibestudio.app.chat.connection;

import android.content.Context;

import com.vibestudio.app.chat.router.AiRouter;

public class ModelConnectionManager {

    private static ModelConnectionManager sInstance;

    private ModelConnectionManager() {}

    public static synchronized ModelConnectionManager getInstance() {
        if (sInstance == null) {
            sInstance = new ModelConnectionManager();
        }
        return sInstance;
    }

    public String getApiKey(Context context) {
        if (context == null) return null;
        AiRouter router = AiRouter.getInstance();
        router.loadActiveProvider(context);
        return router.getActiveApiKey(context);
    }

    public boolean isConnectedAndConfigured(Context context) {
        String key = getApiKey(context);
        return key != null && !key.isEmpty();
    }

    public String getConnectionStatusMessage(Context context) {
        if (!isConnectedAndConfigured(context)) {
            return "API Key is not configured. Please connect a model provider in Settings → Models.";
        }
        AiRouter router = AiRouter.getInstance();
        String providerName = router.getActiveProviderName();
        String modelName = router.getActiveModelName(providerName);
        return (modelName != null && !modelName.isEmpty())
                ? "Connected to " + providerName + " (" + modelName + ")"
                : "Connected to " + providerName + " AI Provider";
    }
}
