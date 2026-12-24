package com.vibestudio.app.db;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;

import com.j256.ormlite.android.apptools.OrmLiteSqliteOpenHelper;
import com.j256.ormlite.dao.Dao;
import com.j256.ormlite.support.ConnectionSource;
import com.j256.ormlite.table.TableUtils;
import com.vibestudio.app.db.entities.ApiKey;
import com.vibestudio.app.db.entities.ChatAttachmentRow;
import com.vibestudio.app.db.entities.ChatChangesetRow;
import com.vibestudio.app.db.entities.ChatMessageRow;
import com.vibestudio.app.db.entities.ChatPermissionRow;
import com.vibestudio.app.db.entities.ChatSessionRow;
import com.vibestudio.app.db.entities.Setting;
import com.vibestudio.app.service.LogViewerService;

import java.sql.SQLException;

public class DatabaseHelper extends OrmLiteSqliteOpenHelper {

    private static final String TAG = "DatabaseHelper";
    public static final String DATABASE_NAME = "vibestudio.db";
    public static final int DATABASE_VERSION = 3;

    private static final Class<?>[] ENTITIES = {
            ApiKey.class,
            Setting.class,
            ChatSessionRow.class,
            ChatPermissionRow.class,
            ChatMessageRow.class,
            ChatAttachmentRow.class,
            ChatChangesetRow.class
    };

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
    public void onCreate(SQLiteDatabase db, ConnectionSource connectionSource) {
        createAllTables(connectionSource);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, ConnectionSource connectionSource, int oldVersion, int newVersion) {
        createAllTables(connectionSource);
    }

    private static void createAllTables(ConnectionSource connectionSource) {
        try {
            for (Class<?> entity : ENTITIES) {
                TableUtils.createTableIfNotExists(connectionSource, entity);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to initialize database tables", e);
        }
    }

    public <T, ID> Dao<T, ID> dao(Class<T> clazz) {
        try {
            return getDao(clazz);
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to obtain ORMLite DAO for " + clazz.getSimpleName(), e);
        }
    }

    public void saveApiKey(String provider, String key) {
        if (provider == null || key == null) return;
        try {
            Dao<ApiKey, Long> apiKeys = getDao(ApiKey.class);
            ApiKey existing = apiKeys.queryBuilder().where().eq("provider", provider).queryForFirst();
            if (existing != null) {
                existing.keyValue = key;
                apiKeys.update(existing);
            } else {
                apiKeys.create(new ApiKey(provider, key));
            }
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to save API key for " + provider, e);
        }
    }

    public String getApiKey(String provider) {
        if (provider == null) return null;
        try {
            ApiKey row = getDao(ApiKey.class)
                    .queryBuilder().where().eq("provider", provider).queryForFirst();
            return row != null ? row.keyValue : null;
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to read API key for " + provider, e);
            return null;
        }
    }

    public void setSetting(String key, String value) {
        if (key == null || value == null) return;
        try {
            Dao<Setting, Long> settings = getDao(Setting.class);
            Setting existing = settings.queryBuilder().where().eq("setting_key", key).queryForFirst();
            if (existing != null) {
                existing.value = value;
                settings.update(existing);
            } else {
                settings.create(new Setting(key, value));
            }
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to save setting " + key, e);
        }
    }

    public String getSetting(String key) {
        if (key == null) return null;
        try {
            Setting row = getDao(Setting.class)
                    .queryBuilder().where().eq("setting_key", key).queryForFirst();
            return row != null ? row.value : null;
        } catch (SQLException e) {
            LogViewerService.getInstance().e(TAG, "Failed to read setting " + key, e);
            return null;
        }
    }

    public boolean isEnvInitialized() {
        return "true".equals(getSetting("env_initialized"));
    }

    public void setEnvInitialized(boolean initialized) {
        setSetting("env_initialized", Boolean.toString(initialized));
    }
}
