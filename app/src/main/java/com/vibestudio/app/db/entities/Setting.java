package com.vibestudio.app.db.entities;

import com.j256.ormlite.field.DatabaseField;
import com.j256.ormlite.table.DatabaseTable;

/**
 * ORMLite entity for the {@code settings} table.
 * Intentionally carries NO Gson {@code @Expose} annotations so device-local settings are never exported.
 */
@DatabaseTable(tableName = "settings")
public class Setting {
    @DatabaseField(columnName = "_id", generatedId = true)
    public long id;

    @DatabaseField(columnName = "setting_key", unique = true, canBeNull = false)
    public String key;

    @DatabaseField(columnName = "setting_value", canBeNull = false)
    public String value;

    public Setting() {}

    public Setting(String key, String value) {
        this.key = key;
        this.value = value;
    }
}
