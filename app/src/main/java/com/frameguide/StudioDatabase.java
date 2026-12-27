package com.frameguide;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.*;
import java.util.List;

@Database(entities = StudioDatabase.Entry.class, version = 1, exportSchema = true)
public abstract class StudioDatabase extends RoomDatabase {
    @Entity(tableName = "templates")
    public static class Entry {
        @PrimaryKey(autoGenerate = true) public long id;
        @NonNull public String title = "";
        @NonNull public String category = "";
        public boolean favorite;
        public long created;
        public int version;
        @NonNull public String geometry = "";
        // 同行存储可选小图，事务回滚和删除时不会遗留独立文件。
        public byte[] thumbnail;
    }

    @Dao
    public interface Library {
        @Query("SELECT id,title,category,favorite,created,version,geometry,NULL AS thumbnail FROM templates ORDER BY favorite DESC,created DESC")
        List<Entry> list();
        @Query("SELECT * FROM templates WHERE id=:id") Entry load(long id);
        @Insert long insert(Entry entry);
        @Query("UPDATE templates SET favorite=NOT favorite WHERE id=:id") void toggle(long id);
        @Query("DELETE FROM templates WHERE id=:id") void remove(long id);
        @Query("DELETE FROM templates") void clear();
    }

    public abstract Library library();
    private static StudioDatabase instance;
    public static synchronized Library open(Context context) {
        if (instance == null) {
            instance = Room.databaseBuilder(context.getApplicationContext(), StudioDatabase.class,
                    "frameguide.db").build();
        }
        return instance.library();
    }
}
