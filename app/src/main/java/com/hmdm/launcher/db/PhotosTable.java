/*
 * SPDX-FileCopyrightText: 2024-2026 Medulla / Natsu, http://www.medulla-tech.io
 * SPDX-License-Identifier: GPL-3.0-or-later
*/

package com.hmdm.launcher.db;

import android.annotation.SuppressLint;
import android.database.Cursor;
import android.database.SQLException;
import android.database.sqlite.SQLiteDatabase;

public class PhotosTable {

    private static final String CREATE_TABLE =
            "CREATE TABLE photos_uploaded (" +
                    "filePath TEXT PRIMARY KEY, " +
                    "fileSize INTEGER, " +
                    "modifiedTs INTEGER, " +
                    "uploadedTs INTEGER" +
                    ")";

    private static final String INSERT =
            "INSERT OR REPLACE INTO photos_uploaded(filePath, fileSize, modifiedTs, uploadedTs) " +
                    "VALUES (?, ?, ?, ?)";

    private static final String SELECT_BY_PATH =
            "SELECT fileSize, modifiedTs FROM photos_uploaded WHERE filePath=?";

    private static final String DELETE_OLD =
            "DELETE FROM photos_uploaded WHERE uploadedTs < ?";

    public static String getCreateTableSql() {
        return CREATE_TABLE;
    }

    /** Returns true if this exact file (path + size + modifiedTs) has already been uploaded. */
    @SuppressLint("Range")
    public static boolean isUploaded(SQLiteDatabase db, String filePath, long fileSize, long modifiedTs) {
        Cursor cursor = db.rawQuery(SELECT_BY_PATH, new String[]{filePath});
        try {
            if (cursor.moveToFirst()) {
                long storedSize = cursor.getLong(cursor.getColumnIndex("fileSize"));
                long storedTs   = cursor.getLong(cursor.getColumnIndex("modifiedTs"));
                return storedSize == fileSize && storedTs == modifiedTs;
            }
        } finally {
            cursor.close();
        }
        return false;
    }

    /** Record a successful upload. */
    public static void insert(SQLiteDatabase db, String filePath, long fileSize, long modifiedTs) {
        try {
            db.execSQL(INSERT, new Object[]{filePath, fileSize, modifiedTs, System.currentTimeMillis()});
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    /** Remove records older than {@code olderThanMs} milliseconds. */
    public static void pruneOld(SQLiteDatabase db, long olderThanMs) {
        try {
            db.execSQL(DELETE_OLD, new Object[]{System.currentTimeMillis() - olderThanMs});
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }
}
