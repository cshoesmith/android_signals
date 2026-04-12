package com.example.androidsignals

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

class SignalDatabaseHelper(context: Context) : SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    companion object {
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
        val createTable = ("CREATE TABLE $TABLE_SIGNALS ("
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
                + "UNIQUE($COL_LAT_GRID, $COL_LON_GRID))")
        db.execSafely(createTable)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSafely("DROP TABLE IF EXISTS $TABLE_SIGNALS")
        onCreate(db)
    }

    // Grid coordinates by multiplying truncating down to roughly 11m boxes (4 decimal places)
    private fun getGrid(value: Double): Int = (value * 10000).toInt()

    fun insertOrUpdateSignal(point: TrackedPoint) {
        val db = this.writableDatabase
        val latGrid = getGrid(point.latitude)
        val lonGrid = getGrid(point.longitude)
        val currentTime = System.currentTimeMillis()

        // Check if data already exists for this grid box
        val cursor = db.query(TABLE_SIGNALS, arrayOf(COL_WIFI, COL_CELL, COL_SAT, COL_WIFI_NET, COL_CELL_NET),
            "$COL_LAT_GRID=? AND $COL_LON_GRID=?", arrayOf(latGrid.toString(), lonGrid.toString()),
            null, null, null)

        var existing: Boolean = false
        var isDifferent = false

        if (cursor.moveToFirst()) {
            existing = true
            val oldWifi = if (cursor.isNull(0)) null else cursor.getInt(0)
            val oldCell = if (cursor.isNull(1)) null else cursor.getInt(1)
            val oldSat = if (cursor.isNull(2)) null else cursor.getInt(2)
            val oldWifiNet = if (cursor.isNull(3)) null else cursor.getString(3)
            val oldCellNet = if (cursor.isNull(4)) null else cursor.getString(4)

            // If ANY signal varies from the existing cache, we consider it different
            if (oldWifi != point.wifiStrength || oldCell != point.cellStrength || oldSat != point.satelliteStrength
                || oldWifiNet != point.wifiNetwork || oldCellNet != point.cellNetwork) {
                isDifferent = true
            }
        }
        cursor.close()

        if (!existing) {
            // New point
            val values = ContentValues().apply {
                put(COL_LAT_GRID, latGrid)
                put(COL_LON_GRID, lonGrid)
                put(COL_LAT, point.latitude)
                put(COL_LON, point.longitude)
                put(COL_WIFI, point.wifiStrength)
                put(COL_CELL, point.cellStrength)
                put(COL_SAT, point.satelliteStrength)
                put(COL_WIFI_NET, point.wifiNetwork)
                put(COL_CELL_NET, point.cellNetwork)
                put(COL_TIMESTAMP, currentTime)
            }
            db.insert(TABLE_SIGNALS, null, values)
            Log.d("SignalDB", "Inserted new point at grid $latGrid, $lonGrid")
        } else if (isDifferent) {
            // Updated point
            val values = ContentValues().apply {
                put(COL_LAT, point.latitude) // Update exact lat/lon too
                put(COL_LON, point.longitude)
                put(COL_WIFI, point.wifiStrength)
                put(COL_CELL, point.cellStrength)
                put(COL_SAT, point.satelliteStrength)
                put(COL_WIFI_NET, point.wifiNetwork)
                put(COL_CELL_NET, point.cellNetwork)
                put(COL_TIMESTAMP, currentTime)
            }
            db.update(TABLE_SIGNALS, values, "$COL_LAT_GRID=? AND $COL_LON_GRID=?", arrayOf(latGrid.toString(), lonGrid.toString()))
            Log.d("SignalDB", "Updated existing point at grid $latGrid, $lonGrid because signal changed")
        } else {
            // Same values. Do we want to just update timestamp? The prompt said "only update it if the value is different. This will deduplicate"
            // We just ignore the write completely to save IO
            Log.d("SignalDB", "Ignored existing point at grid $latGrid, $lonGrid (Identical Signals)")
        }
    }

    fun getAllPoints(): List<TrackedPoint> {
        val points = mutableListOf<TrackedPoint>()
        val query = "SELECT $COL_LAT, $COL_LON, $COL_WIFI, $COL_CELL, $COL_SAT, $COL_WIFI_NET, $COL_CELL_NET FROM $TABLE_SIGNALS"
        val db = this.readableDatabase
        val cursor = db.rawQuery(query, null)

        if (cursor.moveToFirst()) {
            do {
                val wifi = if (cursor.isNull(2)) null else cursor.getInt(2)
                val cell = if (cursor.isNull(3)) null else cursor.getInt(3)
                val sat = if (cursor.isNull(4)) null else cursor.getInt(4)
                val wifiNet = if (cursor.isNull(5)) null else cursor.getString(5)
                val cellNet = if (cursor.isNull(6)) null else cursor.getString(6)

                points.add(TrackedPoint(
                    latitude = cursor.getDouble(0),
                    longitude = cursor.getDouble(1),
                    wifiStrength = wifi,
                    cellStrength = cell,
                    satelliteStrength = sat,
                    wifiNetwork = wifiNet,
                    cellNetwork = cellNet
                ))
            } while (cursor.moveToNext())
        }
        cursor.close()
        return points
    }

    // Execute deletion of rows older than 30 days
    fun pruneOldData() {
        val db = this.writableDatabase
        val thirtyDaysInMillis = 30L * 24L * 60L * 60L * 1000L
        val thresholdTime = System.currentTimeMillis() - thirtyDaysInMillis
        val deletedCount = db.delete(TABLE_SIGNALS, "$COL_TIMESTAMP < ?", arrayOf(thresholdTime.toString()))
        Log.d("SignalDB", "Pruned $deletedCount records older than 30 days")
    }

    private fun SQLiteDatabase.execSafely(sql: String) {
        try {
            execSQL(sql)
        } catch (e: Exception) {
            Log.e("SignalDB", "SQL Error", e)
        }
    }
}
