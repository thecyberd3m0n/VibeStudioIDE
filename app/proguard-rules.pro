# WorkManager 2.9.1 (via Play Asset Delivery) bundles Room 2.5.0 whose consumer rules
# omit <init>() under R8 full mode, causing WorkManagerInitializer to crash at startup.
-keep class androidx.work.impl.WorkDatabase_Impl { <init>(); }
-keep class * extends androidx.work.InputMerger { <init>(); }
