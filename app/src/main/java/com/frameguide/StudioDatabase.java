package com.frameguide;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.room.*;
import androidx.room.migration.Migration;
import androidx.sqlite.db.SupportSQLiteDatabase;
import java.util.List;

@Database(entities = {StudioDatabase.Entry.class, StudioDatabase.RecipeRow.class}, version = 2, exportSchema = true)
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

    @Entity(tableName = "recipes")
    public static class RecipeRow {
        @PrimaryKey(autoGenerate = true) public long id;
        @NonNull public String title = "";
        public boolean favorite;
        public long created;
        public int version;
        @NonNull public String payload = "";
    }

    public static final Migration MIGRATION_1_2 = new Migration(1, 2) {
        @Override public void migrate(@NonNull SupportSQLiteDatabase db) {
            db.execSQL("CREATE TABLE recipes (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "title TEXT NOT NULL, favorite INTEGER NOT NULL, created INTEGER NOT NULL, " +
                    "version INTEGER NOT NULL, payload TEXT NOT NULL)");
        }
    };

    @Dao
    public interface Library {
        @Query("SELECT id,title,category,favorite,created,version,geometry,NULL AS thumbnail FROM templates ORDER BY favorite DESC,created DESC")
        List<Entry> list();
        @Query("SELECT * FROM templates WHERE id=:id") Entry load(long id);
        @Query("SELECT id,title,category,favorite,created,version,geometry,NULL AS thumbnail FROM templates WHERE id=:id")
        Entry withoutPhoto(long id);
        @Insert long insert(Entry entry);
        @Query("UPDATE templates SET favorite=NOT favorite WHERE id=:id") void toggle(long id);
        @Query("DELETE FROM templates WHERE id=:id") void remove(long id);
        @Query("DELETE FROM templates") void clear();

        @Query("SELECT * FROM recipes ORDER BY favorite DESC, created DESC, id DESC")
        List<RecipeRow> recipes();
        @Insert long addRecipe(RecipeRow entry);
        @Query("UPDATE recipes SET title=:name,version=:version,payload=:payload WHERE id=:id")
        int editRecipe(long id, String name, int version, String payload);
        @Query("UPDATE recipes SET favorite=NOT favorite WHERE id=:id") void favoriteRecipe(long id);
        @Query("DELETE FROM recipes WHERE id=:id") void deleteRecipe(long id);
    }

    public abstract Library library();
    private static StudioDatabase instance;
    public static Library open(Context context) { return database(context).library(); }
    public static synchronized StudioDatabase database(Context context) {
        if (instance == null) {
            instance = Room.databaseBuilder(context.getApplicationContext(), StudioDatabase.class,
                    "frameguide.db").addMigrations(MIGRATION_1_2).build();
        }
        return instance;
    }
}
