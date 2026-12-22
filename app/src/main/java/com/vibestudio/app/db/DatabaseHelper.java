package com.vibestudio.app.db;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

public class DatabaseHelper extends SQLiteOpenHelper {

    public static final String DATABASE_NAME = "vibestudio.db";
    public static final int DATABASE_VERSION = 3;

    public static final String TABLE_API_KEYS = "api_keys";
    public static final String COLUMN_ID = "_id";
    public static final String COLUMN_PROVIDER = "provider";
    public static final String COLUMN_KEY_VALUE = "key_value";

    public static final String TABLE_SETTINGS = "settings";
    public static final String COLUMN_SETTING_KEY = "setting_key";
    public static final String COLUMN_SETTING_VALUE = "setting_value";

    public static final String TABLE_CHAT_SESSIONS = "chat_sessions";
    public static final String TABLE_CHAT_SESSION_PERMISSIONS = "chat_session_permissions";
    public static final String TABLE_CHAT_MESSAGES = "chat_messages";
    public static final String TABLE_CHAT_ATTACHMENTS = "chat_attachments";
    public static final String TABLE_CHAT_CHANGESETS = "chat_changesets";

    private static DatabaseHelper sInstance;
    private static Context sAppContext;

    public static synchronized DatabaseHelper getInstance(Context context) {
        Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        if (sInstance == null || sAppContext != appCtx) {
            sInstance = new DatabaseHelper(appCtx);
            sAppContext = appCtx;
        }
        return sInstance;
    }

    public DatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_API_KEYS + " (" +
                COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                COLUMN_PROVIDER + " TEXT UNIQUE NOT NULL, " +
                COLUMN_KEY_VALUE + " TEXT NOT NULL" +
                ");");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_SETTINGS + " (" +
                COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                COLUMN_SETTING_KEY + " TEXT UNIQUE NOT NULL, " +
                COLUMN_SETTING_VALUE + " TEXT NOT NULL" +
                ");");

        createChatHistoryTables(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 2) {
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_API_KEYS + " (" +
                    COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    COLUMN_PROVIDER + " TEXT UNIQUE NOT NULL, " +
                    COLUMN_KEY_VALUE + " TEXT NOT NULL" +
                    ");");
            db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_SETTINGS + " (" +
                    COLUMN_ID + " INTEGER PRIMARY KEY AUTOINCREMENT, " +
                    COLUMN_SETTING_KEY + " TEXT UNIQUE NOT NULL, " +
                    COLUMN_SETTING_VALUE + " TEXT NOT NULL" +
                    ");");
        }
        if (oldVersion < 3) {
            createChatHistoryTables(db);
        }
    }

    private static void createChatHistoryTables(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_CHAT_SESSIONS + " (" +
                "id TEXT PRIMARY KEY, " +
                "title TEXT, " +
                "workspace_path TEXT, " +
                "active_agent_name TEXT, " +
                "loaded_skills_json TEXT NOT NULL DEFAULT '[]', " +
                "last_tool_name TEXT, " +
                "last_provider TEXT, " +
                "last_model TEXT, " +
                "status TEXT NOT NULL DEFAULT 'IDLE', " +
                "created_at INTEGER NOT NULL, " +
                "updated_at INTEGER NOT NULL" +
                ");");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_sessions_updated ON " + TABLE_CHAT_SESSIONS + "(updated_at DESC);");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_CHAT_SESSION_PERMISSIONS + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "session_id TEXT NOT NULL REFERENCES " + TABLE_CHAT_SESSIONS + "(id) ON DELETE CASCADE, " +
                "permission_type TEXT NOT NULL, " +
                "target TEXT NOT NULL DEFAULT '', " +
                "granted INTEGER NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "UNIQUE(session_id, permission_type, target)" +
                ");");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_permissions_session ON " + TABLE_CHAT_SESSION_PERMISSIONS + "(session_id);");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_CHAT_MESSAGES + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "session_id TEXT NOT NULL REFERENCES " + TABLE_CHAT_SESSIONS + "(id) ON DELETE CASCADE, " +
                "seq INTEGER NOT NULL, " +
                "role TEXT NOT NULL, " +
                "provider_name TEXT, " +
                "model_id TEXT, " +
                "text TEXT, " +
                "is_user INTEGER NOT NULL, " +
                "type TEXT NOT NULL, " +
                "tool_name TEXT, " +
                "tool_args_json TEXT, " +
                "call_id TEXT, " +
                "turn_id TEXT, " +
                "call_state TEXT, " +
                "call_state_kind TEXT, " +
                "created_at INTEGER NOT NULL, " +
                "UNIQUE(session_id, seq)" +
                ");");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_messages_session_seq ON " + TABLE_CHAT_MESSAGES + "(session_id, seq);");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_CHAT_ATTACHMENTS + " (" +
                "id TEXT PRIMARY KEY, " +
                "message_id INTEGER NOT NULL REFERENCES " + TABLE_CHAT_MESSAGES + "(id) ON DELETE CASCADE, " +
                "session_id TEXT NOT NULL REFERENCES " + TABLE_CHAT_SESSIONS + "(id) ON DELETE CASCADE, " +
                "ordinal INTEGER NOT NULL, " +
                "name TEXT NOT NULL, " +
                "mime_type TEXT NOT NULL, " +
                "attachment_type TEXT NOT NULL, " +
                "relative_path TEXT NOT NULL, " +
                "byte_size INTEGER NOT NULL" +
                ");");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_attachments_message ON " + TABLE_CHAT_ATTACHMENTS + "(message_id, ordinal);");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_attachments_session ON " + TABLE_CHAT_ATTACHMENTS + "(session_id);");

        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_CHAT_CHANGESETS + " (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT, " +
                "session_id TEXT NOT NULL REFERENCES " + TABLE_CHAT_SESSIONS + "(id) ON DELETE CASCADE, " +
                "file_path TEXT NOT NULL, " +
                "change_type TEXT NOT NULL, " +
                "backup_path TEXT NOT NULL, " +
                "created_at INTEGER NOT NULL, " +
                "UNIQUE(session_id, file_path)" +
                ");");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_chat_changesets_session ON " + TABLE_CHAT_CHANGESETS + "(session_id);");
    }

    public void saveApiKey(String provider, String key) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COLUMN_PROVIDER, provider);
        values.put(COLUMN_KEY_VALUE, key);

        int rows = db.update(TABLE_API_KEYS, values, COLUMN_PROVIDER + "=?", new String[]{provider});
        if (rows == 0) {
            db.insert(TABLE_API_KEYS, null, values);
        }
    }

    public String getApiKey(String provider) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.query(TABLE_API_KEYS, new String[]{COLUMN_KEY_VALUE},
                COLUMN_PROVIDER + "=?", new String[]{provider},
                null, null, null);

        String key = null;
        if (cursor != null) {
            if (cursor.moveToFirst()) {
                key = cursor.getString(0);
            }
            cursor.close();
        }
        return key;
    }

    public void setSetting(String key, String value) {
        SQLiteDatabase db = this.getWritableDatabase();
        ContentValues values = new ContentValues();
        values.put(COLUMN_SETTING_KEY, key);
        values.put(COLUMN_SETTING_VALUE, value);

        int rows = db.update(TABLE_SETTINGS, values, COLUMN_SETTING_KEY + "=?", new String[]{key});
        if (rows == 0) {
            db.insert(TABLE_SETTINGS, null, values);
        }
    }

    public String getSetting(String key) {
        SQLiteDatabase db = this.getReadableDatabase();
        Cursor cursor = db.query(TABLE_SETTINGS, new String[]{COLUMN_SETTING_VALUE},
                COLUMN_SETTING_KEY + "=?", new String[]{key},
                null, null, null);

        String val = null;
        if (cursor != null) {
            if (cursor.moveToFirst()) {
                val = cursor.getString(0);
            }
            cursor.close();
        }
        return val;
    }

    public boolean isEnvInitialized() {
        String initialized = getSetting("env_initialized");
        return "true".equals(initialized);
    }

    public void setEnvInitialized(boolean initialized) {
        setSetting("env_initialized", initialized ? "true" : "false");
    }
}
