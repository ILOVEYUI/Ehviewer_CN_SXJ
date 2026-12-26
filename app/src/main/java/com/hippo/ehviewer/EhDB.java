/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.hippo.ehviewer;

import static com.hippo.ehviewer.ui.fragment.AdvancedFragment.DB_LOADING;
import static com.hippo.ehviewer.ui.fragment.AdvancedFragment.LOADING_PROGRESS;
import static com.hippo.ehviewer.ui.fragment.AdvancedFragment.LOADING_STATUS;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Bundle;
import android.os.Handler;
import android.os.Message;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.hippo.ehviewer.client.data.GalleryInfo;
import com.hippo.ehviewer.client.data.ListUrlBuilder;
import com.hippo.ehviewer.dao.BookmarkInfo;
import com.hippo.ehviewer.download.ArchiveAccess;
import com.hippo.ehviewer.dao.BlackList;
import com.hippo.ehviewer.dao.BlackListDao;
import com.hippo.ehviewer.dao.DaoMaster;
import com.hippo.ehviewer.dao.DaoSession;
import com.hippo.ehviewer.dao.DownloadDirname;
import com.hippo.ehviewer.dao.DownloadDirnameDao;
import com.hippo.ehviewer.dao.DownloadInfo;
import com.hippo.ehviewer.dao.DownloadLabel;
import com.hippo.ehviewer.dao.DownloadLabelDao;
import com.hippo.ehviewer.dao.DownloadsDao;
import com.hippo.ehviewer.dao.Filter;
import com.hippo.ehviewer.dao.GalleryTags;
import com.hippo.ehviewer.dao.GalleryTagsDao;
import com.hippo.ehviewer.dao.HistoryDao;
import com.hippo.ehviewer.dao.HistoryInfo;
import com.hippo.ehviewer.dao.LocalFavoriteInfo;
import com.hippo.ehviewer.dao.LocalFavoritesDao;
import com.hippo.ehviewer.dao.QuickSearch;
import com.hippo.ehviewer.dao.QuickSearchDao;
import com.hippo.util.ExceptionUtils;
import com.hippo.util.SqlUtils;
import com.hippo.lib.yorozuya.IOUtils;
import com.hippo.lib.yorozuya.collect.SparseJLArray;

import org.greenrobot.greendao.AbstractDao;
import org.greenrobot.greendao.database.StandardDatabase;
import org.greenrobot.greendao.identityscope.IdentityScopeType;
import org.greenrobot.greendao.query.CloseableListIterator;
import org.greenrobot.greendao.query.LazyList;
import org.greenrobot.greendao.query.QueryBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Objects;

public class EhDB {

    private static final String TAG = EhDB.class.getSimpleName();

    public static int MAX_HISTORY_COUNT = 100;

    private static DaoSession sDaoSession;

    private static boolean sHasOldDB;
    private static boolean sNewDB;

    private static class DBOpenHelper extends DaoMaster.OpenHelper {

        public DBOpenHelper(Context context, String name, SQLiteDatabase.CursorFactory factory) {
            super(context, name, factory);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
            super.onCreate(db);
            sNewDB = true;
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            upgradeDB(db, oldVersion);
        }
    }

    private static void upgradeDB(SQLiteDatabase db, int oldVersion) {
        switch (oldVersion) {
//            case 1: // 1 to 2, add FILTER
//                FilterDao.createTable(db, true);
            case 2: // 2 to 3, add ENABLE column to table FILTER
                db.execSQL("CREATE TABLE " + "\"FILTER2\" (" +
                        "\"_id\" INTEGER PRIMARY KEY ," +
                        "\"MODE\" INTEGER NOT NULL ," +
                        "\"TEXT\" TEXT," +
                        "\"ENABLE\" INTEGER);");
                db.execSQL("INSERT INTO \"FILTER2\" (" +
                        "_id, MODE, TEXT, ENABLE)" +
                        "SELECT _id, MODE, TEXT, 1 FROM [FILTER];");
                db.execSQL("DROP TABLE [FILTER]");
                db.execSQL("ALTER TABLE FILTER2 RENAME TO [FILTER]");
            case 3: // 3 to 4, add PAGE_FROM and PAGE_TO column to QUICK_SEARCH
                db.execSQL("CREATE TABLE " + "\"QUICK_SEARCH2\" (" +
                        "\"_id\" INTEGER PRIMARY KEY ," +
                        "\"NAME\" TEXT," +
                        "\"MODE\" INTEGER NOT NULL ," +
                        "\"CATEGORY\" INTEGER NOT NULL ," +
                        "\"KEYWORD\" TEXT," +
                        "\"ADVANCE_SEARCH\" INTEGER NOT NULL ," +
                        "\"MIN_RATING\" INTEGER NOT NULL ," +
                        "\"PAGE_FROM\" INTEGER NOT NULL ," +
                        "\"PAGE_TO\" INTEGER NOT NULL ," +
                        "\"TIME\" INTEGER NOT NULL );");
                db.execSQL("INSERT INTO \"QUICK_SEARCH2\" (" +
                        "_id, NAME, MODE, CATEGORY, KEYWORD, ADVANCE_SEARCH, MIN_RATING, PAGE_FROM, PAGE_TO, TIME)" +
                        "SELECT _id, NAME, MODE, CATEGORY, KEYWORD, ADVANCE_SEARCH, MIN_RATING, -1, -1, TIME FROM QUICK_SEARCH;");
                db.execSQL("DROP TABLE QUICK_SEARCH");
                db.execSQL("ALTER TABLE QUICK_SEARCH2 RENAME TO QUICK_SEARCH");
            case 4:
                db.execSQL("DROP TABLE IF EXISTS \"Black_List\"");
                db.execSQL("CREATE TABLE " + "\"Black_List\" (" + //
                        "\"_id\" INTEGER PRIMARY KEY AUTOINCREMENT ," + // 0: id
                        "\"BADGAYNAME\" TEXT," + // 1: badgayname
                        "\"REASON\" TEXT," + // 2: reason
                        "\"ANGRYWITH\" TEXT," + // 3: angrywith
                        "\"ADD_TIME\" TEXT," + // 4: add_time
                        "\"MODE\" INTEGER);");
            case 5:
                db.execSQL("DROP TABLE IF EXISTS \"Gallery_Tags\"");
                db.execSQL("CREATE TABLE " + "\"Gallery_Tags\" (" + //
                        "\"GID\" INTEGER PRIMARY KEY NOT NULL ," + // 0: gid
                        "\"ROWS\" TEXT," + // 1: rows
                        "\"ARTIST\" TEXT," + // 2: artist
                        "\"COSPLAYER\" TEXT," + // 3: cosplayer
                        "\"CHARACTER\" TEXT," + // 4: character
                        "\"FEMALE\" TEXT," + // 5: female
                        "\"GROUP\" TEXT," + // 6: group
                        "\"LANGUAGE\" TEXT," + // 7: language
                        "\"MALE\" TEXT," + // 8: male
                        "\"MISC\" TEXT," + // 9: misc
                        "\"MIXED\" TEXT," + // 10: mixed
                        "\"OTHER\" TEXT," + // 11: other
                        "\"PARODY\" TEXT," + // 12: parody
                        "\"RECLASS\" TEXT," + // 13: reclass
                        "\"CREATE_TIME\" INTEGER," + // 14: create_time
                        "\"UPDATE_TIME\" INTEGER);"); // 15: update_time
            case 6:
                if (!hasColumn(db, "DOWNLOADS", "ARCHIVE_URI")) {
                    db.execSQL("ALTER TABLE DOWNLOADS ADD COLUMN ARCHIVE_URI TEXT");
                }
            case 7:
                if (!hasColumn(db, "Gallery_Tags", "LOCATION")) {
                    db.execSQL("ALTER TABLE Gallery_Tags ADD COLUMN LOCATION TEXT");
                }
        }
    }

    private static boolean hasColumn(SQLiteDatabase db, String table, String column) {
        try (Cursor rows = db.rawQuery("PRAGMA table_info(" + table + ")", null)) {
            while (rows.moveToNext()) {
                if (column.equalsIgnoreCase(rows.getString(1))) return true;
            }
        }
        return false;
    }

    private static class OldDBHelper extends SQLiteOpenHelper {

        private static final String DB_NAME = "data";
        private static final int VERSION = 6;

        private static final String TABLE_GALLERY = "gallery";
        private static final String TABLE_LOCAL_FAVOURITE = "local_favourite";
        private static final String TABLE_TAG = "tag";
        private static final String TABLE_DOWNLOAD = "download";
        private static final String TABLE_HISTORY = "history";

        public OldDBHelper(Context context) {
            super(context, DB_NAME, null, VERSION);
        }

        @Override
        public void onCreate(SQLiteDatabase db) {
        }

        @Override
        public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        }
    }

    public static void initialize(Context context) {
        sHasOldDB = context.getDatabasePath("data").exists();

        DBOpenHelper helper = new DBOpenHelper(
                context.getApplicationContext(), "eh.db", null);

        SQLiteDatabase db = helper.getWritableDatabase();
        DaoMaster daoMaster = new DaoMaster(db);

        sDaoSession = daoMaster.newSession();
        MAX_HISTORY_COUNT = Settings.getHistoryInfoSize();
    }

    public static boolean needMerge() {
        return sNewDB && sHasOldDB;
    }

    public static void mergeOldDB(Context context) {
        sNewDB = false;

        OldDBHelper oldDBHelper = new OldDBHelper(context);
        SQLiteDatabase oldDB;
        try {
            oldDB = oldDBHelper.getReadableDatabase();
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            return;
        }

        // Get GalleryInfo list
        SparseJLArray<GalleryInfo> map = new SparseJLArray<>();
        try {
            Cursor cursor = oldDB.rawQuery("select * from " + OldDBHelper.TABLE_GALLERY, null);
            if (cursor != null) {
                if (cursor.moveToFirst()) {
                    while (!cursor.isAfterLast()) {
                        GalleryInfo gi = new GalleryInfo();
                        gi.gid = cursor.getInt(0);
                        gi.token = cursor.getString(1);
                        gi.title = cursor.getString(2);
                        gi.posted = cursor.getString(3);
                        gi.category = cursor.getInt(4);
                        gi.thumb = cursor.getString(5);
                        gi.uploader = cursor.getString(6);
                        try {
                            // In 0.6.x version, NaN is stored
                            gi.rating = cursor.getFloat(7);
                        } catch (Throwable e) {
                            ExceptionUtils.throwIfFatal(e);
                            gi.rating = -1.0f;
                        }

                        map.put(gi.gid, gi);

                        cursor.moveToNext();
                    }
                }
                cursor.close();
            }
        } catch (Throwable i) {
            ExceptionUtils.throwIfFatal(i);
        }

        // Merge local favorites
        try {
            Cursor cursor = oldDB.rawQuery("select * from " + OldDBHelper.TABLE_LOCAL_FAVOURITE, null);
            if (cursor != null) {
                LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
                if (cursor.moveToFirst()) {
                    long i = 0L;
                    while (!cursor.isAfterLast()) {
                        // Get GalleryInfo first
                        long gid = cursor.getInt(0);
                        GalleryInfo gi = map.get(gid);
                        if (gi == null) {
                            Log.e(TAG, "Can't get GalleryInfo with gid: " + gid);
                            cursor.moveToNext();
                            continue;
                        }

                        LocalFavoriteInfo info = new LocalFavoriteInfo(gi);
                        info.setTime(i);
                        dao.insert(info);
                        cursor.moveToNext();
                        i++;
                    }
                }
                cursor.close();
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            // Ignore
        }


        // Merge quick search
        try {
            Cursor cursor = oldDB.rawQuery("select * from " + OldDBHelper.TABLE_TAG, null);
            if (cursor != null) {
                QuickSearchDao dao = sDaoSession.getQuickSearchDao();
                if (cursor.moveToFirst()) {
                    while (!cursor.isAfterLast()) {
                        QuickSearch quickSearch = new QuickSearch();

                        int mode = cursor.getInt(2);
                        String search = cursor.getString(4);
                        String tag = cursor.getString(7);
                        if (mode == ListUrlBuilder.MODE_UPLOADER && search != null &&
                                search.startsWith("uploader:")) {
                            search = search.substring("uploader:".length());
                        }

                        quickSearch.setTime((long) cursor.getInt(0));
                        quickSearch.setName(cursor.getString(1));
                        quickSearch.setMode(mode);
                        quickSearch.setCategory(cursor.getInt(3));
                        quickSearch.setKeyword(mode == ListUrlBuilder.MODE_TAG ? tag : search);
                        quickSearch.setAdvanceSearch(cursor.getInt(5));
                        quickSearch.setMinRating(cursor.getInt(6));

                        dao.insert(quickSearch);
                        cursor.moveToNext();
                    }
                }
                cursor.close();
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            // Ignore
        }

        // Merge download info
        try {
            Cursor cursor = oldDB.rawQuery("select * from " + OldDBHelper.TABLE_DOWNLOAD, null);
            if (cursor != null) {
                DownloadsDao dao = sDaoSession.getDownloadsDao();
                if (cursor.moveToFirst()) {
                    long i = 0L;
                    while (!cursor.isAfterLast()) {
                        // Get GalleryInfo first
                        long gid = cursor.getInt(0);
                        GalleryInfo gi = map.get(gid);
                        if (gi == null) {
                            Log.e(TAG, "Can't get GalleryInfo with gid: " + gid);
                            cursor.moveToNext();
                            continue;
                        }

                        DownloadInfo info = new DownloadInfo(gi);
                        int state = cursor.getInt(2);
                        int legacy = cursor.getInt(3);
                        if (state == DownloadInfo.STATE_FINISH && legacy > 0) {
                            state = DownloadInfo.STATE_FAILED;
                        }
                        info.setState(state);
                        info.setLegacy(legacy);
                        if (cursor.getColumnCount() == 5) {
                            info.setTime(cursor.getLong(4));
                        } else {
                            info.setTime(i);
                        }
                        dao.insert(info);
                        cursor.moveToNext();
                        i++;
                    }
                }
                cursor.close();
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            // Ignore
        }

        try {
            // Merge history info
            Cursor cursor = oldDB.rawQuery("select * from " + OldDBHelper.TABLE_HISTORY, null);
            if (cursor != null) {
                HistoryDao dao = sDaoSession.getHistoryDao();
                if (cursor.moveToFirst()) {
                    while (!cursor.isAfterLast()) {
                        // Get GalleryInfo first
                        long gid = cursor.getInt(0);
                        GalleryInfo gi = map.get(gid);
                        if (gi == null) {
                            Log.e(TAG, "Can't get GalleryInfo with gid: " + gid);
                            cursor.moveToNext();
                            continue;
                        }

                        HistoryInfo info = new HistoryInfo(gi);
                        info.setMode(cursor.getInt(1));
                        info.setTime(cursor.getLong(2));
                        dao.insert(info);
                        cursor.moveToNext();
                    }
                }
                cursor.close();
            }
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            // Ignore
        }

        try {
            oldDBHelper.close();
        } catch (Throwable e) {
            ExceptionUtils.throwIfFatal(e);
            // Ignore
        }
    }

    public static synchronized List<DownloadInfo> getAllDownloadInfo() {
        DownloadsDao dao = sDaoSession.getDownloadsDao();
        List<DownloadInfo> list;
        try {
            list = dao.queryBuilder().orderDesc(DownloadsDao.Properties.Time).list();
        } catch (SQLiteException failure) {
            SQLiteDatabase db = (SQLiteDatabase) sDaoSession.getDatabase().getRawDatabase();
            if (hasColumn(db, "DOWNLOADS", "ARCHIVE_URI")) throw failure;
            db.execSQL("ALTER TABLE DOWNLOADS ADD COLUMN ARCHIVE_URI TEXT");
            list = dao.queryBuilder().orderDesc(DownloadsDao.Properties.Time).list();
        }
        // Fix state
        for (DownloadInfo info : list) {
            if (info.state == DownloadInfo.STATE_WAIT || info.state == DownloadInfo.STATE_DOWNLOAD) {
                info.state = DownloadInfo.STATE_NONE;
            }
        }
        return list;
    }

    public static synchronized void moveDownloadInfo(List<DownloadInfo> infos, int fromPosition, int toPosition){
        if (fromPosition == toPosition) {
            return;
        }
        DownloadsDao dao = sDaoSession.getDownloadsDao();
        boolean reverse = fromPosition > toPosition;
        int offset = reverse ? toPosition : fromPosition;
        int limit = reverse ? fromPosition - toPosition + 1 : toPosition - fromPosition + 1;

        List<DownloadInfo> list = infos.subList(offset, offset + limit);

        int step = reverse ? 1 : -1;
        int start = reverse ? limit - 1 : 0;
        int end = reverse ? 0 : limit - 1;
        long toTime = list.get(end).time;
        for(int i = end; reverse ? i < start : i > start; i += step) {
            list.get(i).setTime(list.get(i + step).getTime());
        }
        list.get(start).setTime(toTime);
        dao.updateInTx(list);
    }

    // Insert or update
    public static synchronized void putDownloadInfo(DownloadInfo downloadInfo) {
        DownloadsDao dao = sDaoSession.getDownloadsDao();
        if (null != dao.load(downloadInfo.gid)) {
            // Update
            dao.update(downloadInfo);
        } else {
            // Insert
            dao.insert(downloadInfo);
        }
    }

    /** Parse and persist CSV downloads off the UI thread, then publish new rows on the main thread. */
    public static synchronized List<DownloadInfo> importDownloadList(List<GalleryInfo> records) {
        DaoSession session = new DaoMaster(sDaoSession.getDatabase()).newSession(IdentityScopeType.None);
        DownloadsDao dao = session.getDownloadsDao();
        List<DownloadInfo> added = new ArrayList<>();
        session.runInTx(() -> {
            for (GalleryInfo gallery : records) {
                if (dao.load(gallery.gid) != null) continue;
                DownloadInfo item = new DownloadInfo(gallery);
                item.time = System.currentTimeMillis();
                item.state = DownloadInfo.STATE_NONE;
                dao.insert(item);
                added.add(item);
            }
        });
        return added;
    }

    public static synchronized void updateArchiveLinks(java.util.Collection<DownloadInfo> items) {
        sDaoSession.getDownloadsDao().updateInTx(items);
    }

    public static synchronized void removeDownloadInfo(long gid) {
        sDaoSession.getDownloadsDao().deleteByKey(gid);
    }

    @Nullable
    public static synchronized String getDownloadDirname(long gid) {
        DownloadDirnameDao dao = sDaoSession.getDownloadDirnameDao();
        DownloadDirname raw = dao.load(gid);
        if (raw != null) {
            return raw.getDirname();
        } else {
            return null;
        }
    }

    /**
     * Insert or update
     */
    public static synchronized void putDownloadDirname(long gid, String dirname) {
        DownloadDirnameDao dao = sDaoSession.getDownloadDirnameDao();
        DownloadDirname raw = dao.load(gid);
        if (raw != null) { // Update
            raw.setDirname(dirname);
            dao.update(raw);
        } else { // Insert
            raw = new DownloadDirname();
            raw.setGid(gid);
            raw.setDirname(dirname);
            dao.insert(raw);
        }
    }

    public static synchronized void removeDownloadDirname(long gid) {
        DownloadDirnameDao dao = sDaoSession.getDownloadDirnameDao();
        dao.deleteByKey(gid);
    }

    public static synchronized void updateDownloadDirname(long removeGid, long newGid, String dirname) {
        DownloadDirnameDao dao = sDaoSession.getDownloadDirnameDao();
        dao.deleteByKey(removeGid);
        DownloadDirname raw = dao.load(newGid);
        if (raw != null) { // Update
            raw.setDirname(dirname);
            dao.update(raw);
        } else { // Insert
            raw = new DownloadDirname();
            raw.setGid(newGid);
            raw.setDirname(dirname);
            dao.insert(raw);
        }
    }

    public static synchronized void clearDownloadDirname() {
        DownloadDirnameDao dao = sDaoSession.getDownloadDirnameDao();
        dao.deleteAll();
    }

    @NonNull
    public static synchronized List<DownloadLabel> getAllDownloadLabelList() {
        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();
        return dao.queryBuilder().orderAsc(DownloadLabelDao.Properties.Time).list();
    }

    public static synchronized DownloadLabel addDownloadLabel(String label) {
        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();

        QueryBuilder<DownloadLabel> queryBuilder = dao.queryBuilder().where(DownloadLabelDao.Properties.Label.eq(label));
        List<DownloadLabel> result = queryBuilder.list();
        if (!result.isEmpty()) {
            return result.get(0);
        }

        DownloadLabel raw = new DownloadLabel();
        raw.setLabel(label);
        raw.setTime(System.currentTimeMillis());
        raw.setId(dao.insert(raw));
        return raw;
    }

    public static synchronized DownloadLabel addDownloadLabel(DownloadLabel raw) {
        // Reset id
        raw.setId(null);
        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();
        DownloadLabel label = dao.load(raw.getId());
        if (label != null) {
            return label;
        }
        raw.setId(dao.insert(raw));
        return raw;
    }

    public static synchronized void updateDownloadLabel(DownloadLabel raw) {
        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();
        dao.update(raw);
    }

    public static synchronized void moveDownloadLabel(int fromPosition, int toPosition) {
        if (fromPosition == toPosition) {
            return;
        }

        boolean reverse = fromPosition > toPosition;
        int offset = reverse ? toPosition : fromPosition;
        int limit = reverse ? fromPosition - toPosition + 1 : toPosition - fromPosition + 1;

        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();
        List<DownloadLabel> list = dao.queryBuilder().orderAsc(DownloadLabelDao.Properties.Time)
                .offset(offset).limit(limit).list();

        int step = reverse ? 1 : -1;
        int start = reverse ? limit - 1 : 0;
        int end = reverse ? 0 : limit - 1;
        long toTime = list.get(end).getTime();
        for (int i = end; reverse ? i < start : i > start; i += step) {
            list.get(i).setTime(list.get(i + step).getTime());
        }
        list.get(start).setTime(toTime);

        dao.updateInTx(list);
    }

    public static synchronized void removeDownloadLabel(DownloadLabel raw) {
        DownloadLabelDao dao = sDaoSession.getDownloadLabelDao();
        dao.delete(raw);
    }

    public static synchronized List<GalleryInfo> getAllLocalFavorites() {
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        List<LocalFavoriteInfo> list = dao.queryBuilder().orderDesc(LocalFavoritesDao.Properties.Time).list();
        List<GalleryInfo> result = new ArrayList<>();
        result.addAll(list);
        return result;
    }

    public static synchronized List<GalleryInfo> searchLocalFavorites(String query) {
        query = SqlUtils.sqlEscapeString("%" + query + "%");
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        List<LocalFavoriteInfo> list = dao.queryBuilder().orderDesc(LocalFavoritesDao.Properties.Time)
                .where(LocalFavoritesDao.Properties.Title.like(query)).list();
        return new ArrayList<>(list);
    }

    public static synchronized GalleryInfo searchLocalFavorites(long query) {
        //        query = SqlUtils.sqlEscapeString("%" + query+ "%");
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        List<LocalFavoriteInfo> list = dao.queryBuilder().orderDesc(LocalFavoritesDao.Properties.Time)
                .where(LocalFavoritesDao.Properties.Gid.eq(query)).list();
        return list.get(0);
    }

    public static synchronized void removeLocalFavorites(long gid) {
        sDaoSession.getLocalFavoritesDao().deleteByKey(gid);
    }

    public static synchronized void removeLocalFavorites(long[] gidArray) {
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        for (long gid : gidArray) {
            dao.deleteByKey(gid);
        }
    }

    public static synchronized boolean containLocalFavorites(long gid) {
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        return null != dao.load(gid);
    }

    public static synchronized void putLocalFavorite(GalleryInfo galleryInfo) {
        LocalFavoritesDao dao = sDaoSession.getLocalFavoritesDao();
        if (null == dao.load(galleryInfo.gid)) {
            LocalFavoriteInfo info;
            if (galleryInfo instanceof LocalFavoriteInfo) {
                info = (LocalFavoriteInfo) galleryInfo;
            } else {
                info = new LocalFavoriteInfo(galleryInfo);
                info.time = System.currentTimeMillis();
            }
            dao.insert(info);
        }
    }

    public static synchronized void putLocalFavorites(List<GalleryInfo> galleryInfoList) {
        for (GalleryInfo gi : galleryInfoList) {
            putLocalFavorite(gi);
        }
    }


    public static synchronized List<BlackList> getAllBlackList() {
        BlackListDao dao = sDaoSession.getBlackListDao();
        return dao.queryBuilder().orderAsc(BlackListDao.Properties.Add_time).list();
    }

    public static synchronized boolean inBlackList(String Badgayname) {
        BlackListDao dao = sDaoSession.getBlackListDao();
        return dao.queryRaw("where Badgayname ='" + Badgayname + "'").size() != 0;
    }

    public static synchronized void insertBlackList(BlackList blackList) {
        BlackListDao dao = sDaoSession.getBlackListDao();
        blackList.id = null;
        if (blackList.badgayname == null) {
            return;
        }
        dao.insert(blackList);
    }

    public static synchronized void updateBlackList(BlackList blackList) {
        BlackListDao dao = sDaoSession.getBlackListDao();
        dao.update(blackList);
    }

    public static synchronized void deleteBlackList(BlackList blackList) {
        BlackListDao dao = sDaoSession.getBlackListDao();
        dao.delete(blackList);
    }

    public static synchronized List<GalleryTags> getAllGalleryTags() {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        return dao.queryBuilder().orderAsc(GalleryTagsDao.Properties.Gid).list();
    }

    public static synchronized boolean inGalleryTags(long gid) {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        return dao.queryRaw("where gid =" + gid).size() != 0;
    }

    public static synchronized GalleryTags queryGalleryTags(long gid) {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        List<GalleryTags> list = dao.queryRaw("where gid =" + gid);
        if (list.isEmpty()) {
            return null;
        }
        return list.get(0);
    }

    public static synchronized void insertGalleryTags(GalleryTags galleryTags) {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        galleryTags.create_time = new Date();
        galleryTags.update_time = galleryTags.create_time;
        dao.insert(galleryTags);
    }

    public static synchronized void updateGalleryTags(GalleryTags galleryTags) {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        galleryTags.update_time = new Date();
        dao.update(galleryTags);
    }

    public static synchronized void deleteGalleryTags(GalleryTags galleryTags) {
        GalleryTagsDao dao = sDaoSession.getGalleryTagsDao();
        dao.delete(galleryTags);
    }

    public static synchronized List<QuickSearch> getAllQuickSearch() {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        return dao.queryBuilder().orderAsc(QuickSearchDao.Properties.Time).list();
    }

    public static synchronized void insertQuickSearch(QuickSearch quickSearch) {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        quickSearch.id = null;
        if (quickSearch.time==0L){
            quickSearch.time = System.currentTimeMillis();
        }
        quickSearch.id = dao.insert(quickSearch);
    }

    public static synchronized void insertQuickSearchList(List<QuickSearch> quickSearchList) {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        for (int i = 0; i < quickSearchList.size(); i++) {
            QuickSearch search = quickSearchList.get(i);
            search.id = null;
            search.time = System.currentTimeMillis();
            search.id = dao.insert(search);
        }
    }

    public static synchronized void takeOverQuickSearchList(List<QuickSearch> quickSearchList) {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        List<QuickSearch> allList = dao.queryBuilder().orderAsc(QuickSearchDao.Properties.Time).list();
        for (int i = 0; i < quickSearchList.size(); i++) {
            QuickSearch newSearch = quickSearchList.get(i);
            if (newSearch == null) {
                continue;
            }
            boolean insert = true;
            for (int j = 0; j < allList.size(); j++) {
                QuickSearch exist = allList.get(j);
                if (exist != null && Objects.equals(exist.keyword, newSearch.keyword)) {
                    insert = false;
                    break;
                }
            }
            if (insert) {
                newSearch.id = null;
                newSearch.time = System.currentTimeMillis();
                newSearch.id = dao.insert(newSearch);
            }
        }
    }

    public static synchronized void updateQuickSearch(QuickSearch quickSearch) {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        dao.update(quickSearch);
    }

    public static synchronized void deleteQuickSearch(QuickSearch quickSearch) {
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
        dao.delete(quickSearch);
    }

    /**
     * 快速搜索项移动方法
     * 用于调整快速搜索项的顺序，通过时间戳来实现位置调整
     *
     * @param fromPosition 起始位置
     * @param toPosition   目标位置
     */
    public static synchronized void moveQuickSearch(int fromPosition, int toPosition) {
    // 如果起始位置和目标位置相同，则直接返回
        if (fromPosition == toPosition) {
            return;
        }

    // 判断是否需要反向移动
        boolean reverse = fromPosition > toPosition;
    // 计算偏移量，用于查询数据库时的起始位置
        int offset = reverse ? toPosition : fromPosition;
    // 计算需要移动的项目数量
        int limit = reverse ? fromPosition - toPosition + 1 : toPosition - fromPosition + 1;

    // 获取QuickSearchDao对象
        QuickSearchDao dao = sDaoSession.getQuickSearchDao();
    // 查询需要移动的搜索项列表，按时间升序排列
        List<QuickSearch> list = dao.queryBuilder().orderAsc(QuickSearchDao.Properties.Time)
                .offset(offset).limit(limit).list();

    // 设置移动方向和起始、结束位置
        int step = reverse ? 1 : -1;
        int start = reverse ? limit - 1 : 0;
        int end = reverse ? 0 : limit - 1;
    // 获取目标位置的时间戳
        long toTime = list.get(end).getTime();
    // 遍历列表，交换相邻项的时间戳，实现位置移动
        for (int i = end; reverse ? i < start : i > start; i += step) {
            list.get(i).setTime(list.get(i + step).getTime());
        }
    // 将起始项的时间设置为目标时间
        list.get(start).setTime(toTime);

    // 在事务中更新所有更改
        dao.updateInTx(list);
    }

    public static synchronized LazyList<HistoryInfo> getHistoryLazyList() {
        return sDaoSession.getHistoryDao().queryBuilder().orderDesc(HistoryDao.Properties.Time).listLazy();
    }

    public static synchronized void putHistoryInfo(GalleryInfo galleryInfo) {
        HistoryDao dao = sDaoSession.getHistoryDao();
        HistoryInfo info = dao.load(galleryInfo.gid);
        if (null != info) {
            // Update time
            info.time = System.currentTimeMillis();
            dao.update(info);
        } else {
            // New history
            info = new HistoryInfo(galleryInfo);
            info.time = System.currentTimeMillis();
            dao.insert(info);
            List<HistoryInfo> list;
            if (MAX_HISTORY_COUNT < 1) {
                list = dao.queryBuilder().orderDesc(HistoryDao.Properties.Time)
                        .limit(-1).offset(100).list();
            } else {
                list = dao.queryBuilder().orderDesc(HistoryDao.Properties.Time)
                        .limit(-1).offset(MAX_HISTORY_COUNT).list();
            }
            dao.deleteInTx(list);
        }
    }

    public static synchronized void putHistoryInfo(List<HistoryInfo> historyInfoList) {
        HistoryDao dao = sDaoSession.getHistoryDao();
        for (HistoryInfo info : historyInfoList) {
            if (null == dao.load(info.gid)) {
                dao.insert(info);
            }
        }

        List<HistoryInfo> list = dao.queryBuilder().orderDesc(HistoryDao.Properties.Time)
                .limit(-1).offset(MAX_HISTORY_COUNT).list();
        dao.deleteInTx(list);
    }

    public static synchronized void deleteHistoryInfo(HistoryInfo info) {
        HistoryDao dao = sDaoSession.getHistoryDao();
        dao.delete(info);
    }

    public static synchronized void clearHistoryInfo() {
        HistoryDao dao = sDaoSession.getHistoryDao();
        dao.deleteAll();
    }

    public static synchronized List<Filter> getAllFilter() {
        return sDaoSession.getFilterDao().queryBuilder().list();
    }

    public static synchronized void addFilter(Filter filter) {
        filter.setId(null);
        filter.setId(sDaoSession.getFilterDao().insert(filter));
    }

    public static synchronized void deleteFilter(Filter filter) {
        sDaoSession.getFilterDao().delete(filter);
    }

    public static synchronized void triggerFilter(Filter filter) {
        filter.setEnable(!filter.enable);
        sDaoSession.getFilterDao().update(filter);
    }

    private static <T> void copyDao(AbstractDao<T, ?> from, AbstractDao<T, ?> to) {
        try (CloseableListIterator<T> rows = from.queryBuilder().listIterator()) {
            while (rows.hasNext()) to.insert(rows.next());
        } catch (IOException e) {
            throw new IllegalStateException("Cannot copy " + from.getTablename(), e);
        }
        if (from.count() != to.count()) throw new IllegalStateException("Incomplete " + from.getTablename());
    }

    private static void copyTables(DaoSession from, DaoSession to) {
        copyDao(from.getDownloadsDao(), to.getDownloadsDao());
        copyDao(from.getDownloadLabelDao(), to.getDownloadLabelDao());
        copyDao(from.getDownloadDirnameDao(), to.getDownloadDirnameDao());
        copyDao(from.getHistoryDao(), to.getHistoryDao());
        copyDao(from.getQuickSearchDao(), to.getQuickSearchDao());
        copyDao(from.getLocalFavoritesDao(), to.getLocalFavoritesDao());
        copyDao(from.getBookmarksBao(), to.getBookmarksBao());
        copyDao(from.getFilterDao(), to.getFilterDao());
        copyDao(from.getBlackListDao(), to.getBlackListDao());
        copyDao(from.getGalleryTagsDao(), to.getGalleryTagsDao());
    }

    private static void copyBackup(InputStream source, File destination) throws IOException {
        if (source == null) throw new IOException("Cannot open backup");
        try (InputStream in = source; FileOutputStream out = new FileOutputStream(destination)) {
            if (IOUtils.copy(in, out) == 0) throw new IOException("Empty backup");
            out.getFD().sync();
        }
    }

    private static void validateBackup(SQLiteDatabase db, DaoSession session) throws IOException {
        try (Cursor c = db.rawQuery("PRAGMA quick_check", null)) {
            if (!c.moveToFirst() || !"ok".equals(c.getString(0))) throw new IOException("Invalid backup");
        }
        for (AbstractDao<?, ?> dao : session.getAllDaos()) {
            try (Cursor columns = db.rawQuery("SELECT * FROM " + dao.getTablename() + " LIMIT 0", null)) {
                for (String name : dao.getAllColumns()) columns.getColumnIndexOrThrow(name);
            }
        }
    }

    public static synchronized boolean exportDB(Context context, File file) {
        File scratch = null;
        File pending = null;
        try {
            scratch = File.createTempFile("eh-export-", ".db", context.getCacheDir());
            try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(scratch, null)) {
                DaoMaster.createAllTables(new StandardDatabase(db), false);
                db.setVersion(DaoMaster.SCHEMA_VERSION);
                DaoSession dest = new DaoMaster(db).newSession(IdentityScopeType.None);
                DaoSession source = new DaoMaster(sDaoSession.getDatabase()).newSession(IdentityScopeType.None);
                dest.runInTx(() -> copyTables(source, dest));
            }
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(scratch.getPath(), null, SQLiteDatabase.OPEN_READONLY)) {
                validateBackup(db, new DaoMaster(db).newSession(IdentityScopeType.None));
            }
            pending = File.createTempFile("eh-export-", ".part", file.getAbsoluteFile().getParentFile());
            copyBackup(new FileInputStream(scratch), pending);
            return pending.length() == scratch.length() && pending.renameTo(file);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Cannot export database", e);
            return false;
        } finally {
            if (scratch != null) SQLiteDatabase.deleteDatabase(scratch);
            if (pending != null && pending.exists() && !pending.delete()) Log.w(TAG, "Cannot clean backup temp");
        }
    }

    /** Merge only missing records. Existing local downloads keep their directory and status. */
    private static void mergeBackup(DaoSession source, DaoSession dest, Handler handler,
                                    List<DownloadLabel> labels, List<DownloadInfo> downloads) {
        Set<String> knownLabels = new HashSet<>();
        for (DownloadLabel label : dest.getDownloadLabelDao().loadAll()) knownLabels.add(label.getLabel());
        for (DownloadLabel label : source.getDownloadLabelDao().loadAll()) {
            if (label.getLabel() != null && knownLabels.add(label.getLabel())) {
                label.setId(null);
                dest.getDownloadLabelDao().insert(label);
                labels.add(label);
            }
        }
        Set<String> archiveUris = new HashSet<>();
        for (DownloadInfo item : dest.getDownloadsDao().loadAll()) {
            if (item.archiveUri != null) archiveUris.add(ArchiveAccess.key(item.archiveUri));
        }
        Set<Long> skipped = new HashSet<>();
        for (DownloadInfo item : source.getDownloadsDao().loadAll()) {
            if (dest.getDownloadsDao().load(item.gid) != null ||
                    (item.archiveUri != null && !archiveUris.add(ArchiveAccess.key(item.archiveUri)))) {
                skipped.add(item.gid);
                continue;
            }
            if (item.state == DownloadInfo.STATE_WAIT || item.state == DownloadInfo.STATE_DOWNLOAD) {
                item.state = DownloadInfo.STATE_NONE;
            }
            if (!knownLabels.contains(item.label)) item.label = null;
            dest.getDownloadsDao().insert(item);
            downloads.add(item);
        }
        sendImportProgress(handler, 50);
        for (DownloadDirname mapping : source.getDownloadDirnameDao().loadAll()) {
            long gid = mapping.getGid();
            if (!skipped.contains(gid) && dest.getDownloadDirnameDao().load(gid) == null) {
                dest.getDownloadDirnameDao().insert(mapping);
            }
        }
        for (HistoryInfo item : source.getHistoryDao().loadAll()) {
            if (dest.getHistoryDao().load(item.gid) == null) dest.getHistoryDao().insert(item);
        }
        Set<String> names = new HashSet<>();
        for (QuickSearch q : dest.getQuickSearchDao().loadAll()) names.add(q.name);
        for (QuickSearch q : source.getQuickSearchDao().loadAll()) {
            if (names.add(q.name)) {
                q.id = null;
                dest.getQuickSearchDao().insert(q);
            }
        }
        for (LocalFavoriteInfo item : source.getLocalFavoritesDao().loadAll()) {
            if (dest.getLocalFavoritesDao().load(item.gid) == null) dest.getLocalFavoritesDao().insert(item);
        }
        for (BookmarkInfo item : source.getBookmarksBao().loadAll()) {
            if (dest.getBookmarksBao().load(item.gid) == null) dest.getBookmarksBao().insert(item);
        }
        sendImportProgress(handler, 90);
        Set<Filter> filters = new HashSet<>(dest.getFilterDao().loadAll());
        for (Filter filter : source.getFilterDao().loadAll()) {
            if (filters.add(filter)) {
                filter.setId(null);
                dest.getFilterDao().insert(filter);
            }
        }
        Set<String> blocked = new HashSet<>();
        for (BlackList b : dest.getBlackListDao().loadAll()) blocked.add(b.badgayname);
        for (BlackList b : source.getBlackListDao().loadAll()) {
            if (b.badgayname != null && blocked.add(b.badgayname)) {
                b.id = null;
                dest.getBlackListDao().insert(b);
            }
        }
        for (GalleryTags tags : source.getGalleryTagsDao().loadAll()) {
            if (dest.getGalleryTagsDao().load(tags.gid) == null) dest.getGalleryTagsDao().insert(tags);
        }
    }

    /** Always upgrade a private copy, and never publish in-memory rows before the transaction commits. */
    public static String importDB(Context context, File file, Handler handler) {
        return importDB(context, Uri.fromFile(file), handler);
    }

    public static synchronized String importDB(Context context, Uri uri, Handler handler) {
        File scratch = null;
        List<DownloadLabel> labels = new ArrayList<>();
        List<DownloadInfo> downloads = new ArrayList<>();
        try {
            scratch = File.createTempFile("eh-import-", ".db", context.getCacheDir());
            copyBackup(context.getContentResolver().openInputStream(uri), scratch);
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(scratch.getPath(), null, SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                int version = db.getVersion();
                if (version < 2 || version > DaoMaster.SCHEMA_VERSION) throw new IOException("Unknown schema");
                if (version < DaoMaster.SCHEMA_VERSION) {
                    upgradeDB(db, version);
                    db.setVersion(DaoMaster.SCHEMA_VERSION);
                }
                DaoSession source = new DaoMaster(db).newSession(IdentityScopeType.None);
                validateBackup(db, source);
                sendImportProgress(handler, 10);
                DaoSession dest = new DaoMaster(sDaoSession.getDatabase()).newSession(IdentityScopeType.None);
                dest.runInTx(() -> mergeBackup(source, dest, handler, labels, downloads));
                sDaoSession.clear();
            }
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "Cannot import database", e);
            return context.getString(R.string.cant_read_the_file);
        } finally {
            if (scratch != null) SQLiteDatabase.deleteDatabase(scratch);
        }
        // Never truncate a larger backup to a fresh install's 100-row default.
        long historySize = sDaoSession.getHistoryDao().count();
        if (historySize > MAX_HISTORY_COUNT) {
            int limit = (int) Math.min(Integer.MAX_VALUE, historySize);
            for (String choice : context.getResources().getStringArray(R.array.history_info_size_entry_values)) {
                int candidate = Integer.parseInt(choice);
                if (candidate >= historySize) {
                    limit = candidate;
                    break;
                }
            }
            MAX_HISTORY_COUNT = limit;
            Settings.setHistoryInfoSize(limit);
        }
        com.hippo.ehviewer.client.EhFilter filter = com.hippo.ehviewer.client.EhEngine.sEhFilter;
        if (filter != null) {
            List<Filter> filters = getAllFilter();
            handler.post(() -> filter.replaceFilters(filters));
        }
        if (!labels.isEmpty() || !downloads.isEmpty()) {
            Context app = context.getApplicationContext();
            handler.post(() -> EhApplication.getDownloadManager(app).onDatabaseImported(labels, downloads));
        }
        return null;
    }

    private static void sendImportProgress(Handler handler, int progress) {
        Message message = new Message();
        Bundle bundle = new Bundle();
        bundle.putInt(LOADING_PROGRESS, progress);
        bundle.putInt(LOADING_STATUS, DB_LOADING);
        message.setData(bundle);
        handler.sendMessage(message);
    }
}
