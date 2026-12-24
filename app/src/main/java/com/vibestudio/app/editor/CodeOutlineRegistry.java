package com.vibestudio.app.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Registry of {@link CodeOutlineProvider} implementations supplied by language interpreters and
 * code tools.
 */
public final class CodeOutlineRegistry {

    private static final List<CodeOutlineProvider> PROVIDERS = new CopyOnWriteArrayList<>();

    private CodeOutlineRegistry() {}

    public static void register(@NonNull CodeOutlineProvider provider) {
        if (!PROVIDERS.contains(provider)) {
            PROVIDERS.add(provider);
        }
    }

    public static void unregister(@NonNull CodeOutlineProvider provider) {
        PROVIDERS.remove(provider);
    }

    public static void clear() {
        PROVIDERS.clear();
    }

    @Nullable
    public static CodeOutlineProvider findProvider(@Nullable String filePath) {
        if (filePath == null || filePath.isEmpty()) return null;
        for (CodeOutlineProvider provider : PROVIDERS) {
            if (provider.supports(filePath)) {
                return provider;
            }
        }
        return null;
    }

    /**
     * Dispatches outline loading to the first registered provider supporting {@code filePath}.
     * Returns true if a provider handled the request, or false after delivering an empty list.
     */
    public static boolean loadOutline(@Nullable String filePath,
                                      @NonNull String content,
                                      @NonNull CodeOutlineProvider.Callback callback) {
        if (filePath == null || filePath.isEmpty()) {
            callback.onOutlineLoaded(Collections.emptyList());
            return false;
        }
        CodeOutlineProvider provider = findProvider(filePath);
        if (provider == null) {
            callback.onOutlineLoaded(Collections.emptyList());
            return false;
        }
        provider.loadOutline(filePath, content, callback);
        return true;
    }
}
