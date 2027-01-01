package com.example.androidsignals

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

class SignalDatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
        private const val TAG = "SignalDB"
        private const val DATABASE_NAME = "signals_cache.db"
        private const val DATABASE_VERSION = 2
        private const val TABLE_SIGNALS = "tracked_signals"

        private const val COL_ID = "id"
        private const val COL_LAT_GRID = "lat_grid"
        private const val COL_LON_GRID = "lon_grid"
        private const val COL_LAT = "lat"
        private const val COL_LON = "lon"
        private const val COL_WIFI = "wifi"
        private const val COL_CELL = "cell"
        private const val COL_SAT = "sat"
        private const val COL_WIFI_NET = "wifi_net"
        private const val COL_CELL_NET = "cell_net"
        private const val COL_TIMESTAMP = "timestamp"
    }

    override fun onCreate(db: SQLiteDatabase) {
        val createTable = (
            "CREATE TABLE $TABLE_SIGNALS ("
                + "$COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,"
                + "$COL_LAT_GRID INTEGER,"
                + "$COL_LON_GRID INTEGER,"
                + "$COL_LAT REAL,"
                + "$COL_LON REAL,"
                + "$COL_WIFI INTEGER,"
                + "$COL_CELL INTEGER,"
                + "$COL_SAT INTEGER,"
                + "$COL_WIFI_NET TEXT,"
                + "$COL_CELL_NET TEXT,"
                + "$COL_TIMESTAMP INTEGER,"
                + "UNIQUE($COL_LAT_GRID, $COL_LON_GRID))"
            )
        db.execSafely(createTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSafely("DROP TABLE IF EXISTS $TABLE_SIGNALS")
        onCreate(db)
    }

    /**
     * Inserts or merges a reading into its ~11 m grid cell.
     * Returns the persisted merged [TrackedPoint] if a write occurred, or null if identical.
     */
    @Synchronized
    fun insertOrUpdateSignal(point: TrackedPoint): TrackedPoint? {
        val db = writableDatabase
        val gridKey = point.gridKey()

        val existing = db.query(
            TABLE_SIGNALS,
            arrayOf(COL_LAT, COL_LON, COL_WIFI, COL_CELL, COL_SAT, COL_WIFI_NET, COL_CELL_NET, COL_TIMESTAMP),
            "$COL_LAT_GRID=? AND $COL_LON_GRID=?",
            arrayOf(gridKey.latGrid.toString(), gridKey.lonGrid.toString()),
            null,
            null,
            null
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                TrackedPoint(
                    latitude = cursor.getDouble(0),
                    longitude = cursor.getDouble(1),
                    wifiStrength = if (cursor.isNull(2)) null else cursor.getInt(2),
                    cellStrength = if (cursor.isNull(3)) null else cursor.getInt(3),
                    satelliteStrength = if (cursor.isNull(4)) null else cursor.getInt(4),
                    wifiNetwork = if (cursor.isNull(5)) null else cursor.getString(5),
                    cellNetwork = if (cursor.isNull(6)) null else cursor.getString(6),
                    timestampMillis = if (cursor.isNull(7)) System.currentTimeMillis() else cursor.getLong(7)
                )
            } else {
                null
            }
        }

        val merged = mergeTrackedPoint(existing, point) ?: return null

        val values = ContentValues().apply {
            put(COL_LAT_GRID, gridKey.latGrid)
            put(COL_LON_GRID, gridKey.lonGrid)
            put(COL_LAT, merged.latitude)
            put(COL_LON, merged.longitude)
            put(COL_WIFI, merged.wifiStrength)
            put(COL_CELL, merged.cellStrength)
            put(COL_SAT, merged.satelliteStrength)
            put(COL_WIFI_NET, merged.wifiNetwork)
            put(COL_CELL_NET, merged.cellNetwork)
            put(COL_TIMESTAMP, merged.timestampMillis)
        }

        if (existing == null) {
            db.insert(TABLE_SIGNALS, null, values)
        } else {
            db.update(
                TABLE_SIGNALS,
                values,
                "$COL_LAT_GRID=? AND $COL_LON_GRID=?",
                arrayOf(gridKey.latGrid.toString(), gridKey.lonGrid.toString())
            )
        }
        return merged
    }

    @Synchronized
    fun getAllPoints(): List<TrackedPoint> {
        val points = mutableListOf<TrackedPoint>()
        val query = "SELECT $COL_LAT, $COL_LON, $COL_WIFI, $COL_CELL, $COL_SAT, $COL_WIFI_NET, $COL_CELL_NET, $COL_TIMESTAMP " +
            "FROM $TABLE_SIGNALS ORDER BY $COL_TIMESTAMP ASC"
        val db = readableDatabase
        db.rawQuery(query, null).use { cursor ->
            if (cursor.moveToFirst()) {
                do {
                    points.add(
                        TrackedPoint(
                            latitude = cursor.getDouble(0),
                            longitude = cursor.getDouble(1),
                            wifiStrength = if (cursor.isNull(2)) null else cursor.getInt(2),
                            cellStrength = if (cursor.isNull(3)) null else cursor.getInt(3),
                            satelliteStrength = if (cursor.isNull(4)) null else cursor.getInt(4),
                            wifiNetwork = if (cursor.isNull(5)) null else cursor.getString(5),
                            cellNetwork = if (cursor.isNull(6)) null else cursor.getString(6),
                            timestampMillis = if (cursor.isNull(7)) System.currentTimeMillis() else cursor.getLong(7)
                        )
                    )
                } while (cursor.moveToNext())
            }
        }
        return points
    }

    @Synchronized
    fun clearAllPoints() {
        val deleted = writableDatabase.delete(TABLE_SIGNALS, null, null)
        Log.d(TAG, "Cleared $deleted signal records")
    }

    @Synchronized
    fun pruneOldData() {
        val thirtyDaysInMillis = 30L * 24L * 60L * 60L * 1000L
        val thresholdTime = System.currentTimeMillis() - thirtyDaysInMillis
        val deletedCount = writableDatabase.delete(
            TABLE_SIGNALS,
            "$COL_TIMESTAMP < ?",
            arrayOf(thresholdTime.toString())
        )
        Log.d(TAG, "Pruned $deletedCount records older than 30 days")
    }

    private fun SQLiteDatabase.execSafely(sql: String) {
        try {
            execSQL(sql)
        } catch (e: Exception) {
            Log.e(TAG, "SQL Error", e)
        }
    }
}
