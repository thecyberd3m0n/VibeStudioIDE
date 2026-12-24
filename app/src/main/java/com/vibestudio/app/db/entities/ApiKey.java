package com.vibestudio.app.db.entities;

import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;

/**
 * ORMLite entity for the {@code api_keys} table.
 * Intentionally carries NO Gson {@code @Expose} annotations so credentials are never exported.
 */
@DatabaseTable(tableName = "api_keys")
public class ApiKey {
    @DatabaseField(columnName = "_id", generatedId = true)
    public long id;

    @DatabaseField(columnName = "provider", unique = true, canBeNull = false)
    public String provider;

    @DatabaseField(columnName = "key_value", canBeNull = false)
    public String keyValue;

    public ApiKey() {}

    public ApiKey(String provider, String keyValue) {
        this.provider = provider;
        this.keyValue = keyValue;
    }
}
