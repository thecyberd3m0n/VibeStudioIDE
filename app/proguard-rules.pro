# WorkManager 2.9.1 (via Play Asset Delivery) bundles Room 2.5.0 whose consumer rules
# omit <init>() under R8 full mode, causing WorkManagerInitializer to crash at startup.
-keep class androidx.work.impl.WorkDatabase_Impl { <init>(); }
-keep class * extends androidx.work.InputMerger { <init>(); }

# SnakeYAML calls Class.getPackage().getName() in static initializers (TypeDescription,
# PropertySubstitute). R8 repackaging makes getPackage() null -> ExceptionInInitializerError
# when parsing skill/agent frontmatter (issue #46).
-keep class org.yaml.snakeyaml.** { *; }
-dontwarn org.yaml.snakeyaml.**

# ORMLite reflects on @DatabaseTable entities, @DatabaseField fields, no-arg constructors, and enum constants.
-keepattributes *Annotation*,Signature
-keep class com.j256.ormlite.** { *; }
-keepclassmembers class com.j256.ormlite.** { *; }
-keep enum com.j256.ormlite.** { *; }
-keep @com.j256.ormlite.table.DatabaseTable class * { *; }
-keepclassmembers class * {
    @com.j256.ormlite.field.DatabaseField *;
    @com.j256.ormlite.field.ForeignCollectionField *;
}
-keep enum com.vibestudio.app.chat.history.ChatSessionRecord$Status { *; }
-keep enum com.vibestudio.app.chat.model.ChatMessage$MessageType { *; }
-keep enum com.vibestudio.app.chat.model.ChatAttachment$AttachmentType { *; }
-keep enum com.vibestudio.app.chat.safety.WorkspaceChangesetTracker$ChangeType { *; }
-dontwarn com.j256.ormlite.**

# Gson reflects on @SerializedName / @Expose fields and no-arg constructors (backup manifest & chat export).
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keep class com.vibestudio.app.db.entities.ChatBackupPayload { *; }
-keep class com.vibestudio.app.backup.UserDataBackupManager$BackupManifest { *; }

# Eclipse LSP4J uses runtime reflection + dynamic proxies for JSON-RPC @JsonRequest/@JsonNotification
# service interfaces and Gson adapters on protocol message DTOs.
-keepattributes *Annotation*,Signature,Exceptions,InnerClasses
-keep class org.eclipse.lsp4j.** { *; }
-keep interface org.eclipse.lsp4j.** { *; }
-keepclassmembers class * implements org.eclipse.lsp4j.services.LanguageClient { *; }
-dontwarn org.eclipse.lsp4j.**
