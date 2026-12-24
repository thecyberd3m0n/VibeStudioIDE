package com.vibestudio.app.editor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;

/**
 * Contract implemented by language interpreters and code tools (e.g., LSP servers, AST tools,
 * runtime inspectors) to provide structured code outline symbols for the editor's contextual
 * navigation bar.
 */
public interface CodeOutlineProvider {

    enum SymbolKind {
        CLASS,
        INTERFACE,
        ENUM,
        STRUCT,
        FUNCTION,
        METHOD,
        PROPERTY,
        FIELD,
        CONSTANT,
        MODULE,
        NAMESPACE,
        SECTION,
        KEY,
        OTHER
    }

    final class Symbol {
        @NonNull public final String name;
        @NonNull public final SymbolKind kind;
        /** 0-based line index in the document. */
        public final int line;
        /** 0-based column index in the document. */
        public final int column;
        @Nullable public final String detail;
        @Nullable public final String containerName;

        public Symbol(@NonNull String name,
                      @NonNull SymbolKind kind,
                      int line,
                      int column,
                      @Nullable String detail,
                      @Nullable String containerName) {
            this.name = name;
            this.kind = kind;
            this.line = Math.max(0, line);
            this.column = Math.max(0, column);
            this.detail = detail;
            this.containerName = containerName;
        }

        public Symbol(@NonNull String name, @NonNull SymbolKind kind, int line) {
            this(name, kind, line, 0, null, null);
        }
    }

    interface Callback {
        void onOutlineLoaded(@NonNull List<Symbol> symbols);
    }

    /** Returns true if this interpreter/code tool can supply outline symbols for {@code filePath}. */
    boolean supports(@Nullable String filePath);

    /**
     * Extracts outline symbols for the given file using the backing interpreter or code tool and
     * delivers them to {@code callback} (may invoke synchronously or from a background thread).
     */
    void loadOutline(@NonNull String filePath,
                     @NonNull String content,
                     @NonNull Callback callback);
}
