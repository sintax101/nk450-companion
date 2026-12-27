// SPDX-License-Identifier: AGPL-3.0-or-later
package com.nk450.companion.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nk450.companion.map.LatLon
import com.nk450.companion.map.Place
import com.nk450.companion.ride.TripLog
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

data class Trip(
    val id: Long, val start: Long, val end: Long, val meters: Double, val movingMs: Long, val maxMps: Double,
    val from: String?, val to: String?, val batteryStart: Int, val batteryEnd: Int, val charged: Boolean, val dash: Boolean,
) {
    val averageKmh get() = if (movingMs < 1_000) 0.0 else meters / (movingMs / 1000.0) * 3.6
}
data class TripPoint(val time: Long, val at: LatLon, val mps: Double)
/** A maintenance job. An interval of 0 means it is not used. */
data class Task(val id: Long, val name: String, val everyKm: Int, val everyDays: Int, val lastKm: Double, val lastTime: Long)
data class SavedPlace(val id: Long, val kind: String, val place: Place)

/** Everything the rider records. It stays in the app's private storage on this phone. */
class RideDb private constructor(private val context: Context) : SQLiteOpenHelper(context, NAME, null, 1), TripLog {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE trip(id INTEGER PRIMARY KEY, start INTEGER, stop INTEGER, meters REAL, moving INTEGER, max REAL, " +
            "from_name TEXT, to_name TEXT, batt_start INTEGER, batt_end INTEGER, charged INTEGER, dash INTEGER)")
        db.execSQL("CREATE TABLE point(trip INTEGER, t INTEGER, lat REAL, lon REAL, mps REAL)")
        db.execSQL("CREATE INDEX point_trip ON point(trip, t)")
        db.execSQL("CREATE TABLE fill(id INTEGER PRIMARY KEY, t INTEGER, odo REAL, liters REAL, cost REAL, full INTEGER)")
        db.execSQL("CREATE TABLE task(id INTEGER PRIMARY KEY, name TEXT, every_km INTEGER, every_days INTEGER, last_km REAL, last_t INTEGER)")
        db.execSQL("CREATE TABLE place(id INTEGER PRIMARY KEY, kind TEXT, name TEXT, detail TEXT, lat REAL, lon REAL, used INTEGER)")
        db.execSQL("CREATE TABLE meta(k TEXT PRIMARY KEY, v REAL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    private fun values(vararg v: Pair<String, Any?>) = ContentValues().apply {
        for ((k, x) in v) when (x) {
            null -> putNull(k); is Long -> put(k, x); is Int -> put(k, x); is Double -> put(k, x)
            is Boolean -> put(k, if (x) 1 else 0); else -> put(k, x.toString())
        }
    }
    private fun <T> list(sql: String, vararg args: String, row: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }

    // ---- single numbers ----

    fun number(key: String): Double? = list("SELECT v FROM meta WHERE k=?", key) { it.getDouble(0) }.firstOrNull()
    fun setNumber(key: String, value: Double?) {
        if (value == null) writableDatabase.delete("meta", "k=?", arrayOf(key))
        else writableDatabase.insertWithOnConflict("meta", null, values("k" to key, "v" to value), SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Odometer reading typed in by the rider plus everything recorded since then. */
    fun odometerKm(): Double? = number("odo")?.let { it + (number("total") ?: 0.0) - (number("odo_total") ?: 0.0) }
    fun setOdometer(km: Double) { setNumber("odo_total", number("total") ?: 0.0); setNumber("odo", km) }
    var tankLiters: Double?
        get() = number("tank")
        set(v) = setNumber("tank", v)

    // ---- trips ----

    override fun begin(time: Long, battery: Int): Long = writableDatabase.insertOrThrow("trip", null, values("start" to time, "stop" to time,
        "meters" to 0.0, "moving" to 0L, "max" to 0.0, "batt_start" to battery, "batt_end" to battery, "charged" to 0, "dash" to 0))
    override fun point(trip: Long, time: Long, at: LatLon, mps: Double) {
        writableDatabase.insertOrThrow("point", null, values("trip" to trip, "t" to time, "lat" to at.lat, "lon" to at.lon, "mps" to mps))
    }
    override fun update(trip: Long, time: Long, meters: Double, movingMs: Long, maxMps: Double, battery: Int, charged: Boolean, dash: Boolean) {
        val before = list("SELECT meters FROM trip WHERE id=?", "$trip") { it.getDouble(0) }.firstOrNull() ?: return
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.update("trip", values("stop" to time, "meters" to meters, "moving" to movingMs, "max" to maxMps, "batt_end" to battery,
                "charged" to charged, "dash" to dash), "id=?", arrayOf("$trip"))
            setNumber("total", (number("total") ?: 0.0) + (meters - before) / 1000)
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }
    override fun delete(trip: Long) {
        writableDatabase.delete("point", "trip=?", arrayOf("$trip"))
        writableDatabase.delete("trip", "id=?", arrayOf("$trip"))
    }
    /** After a crash or a forced stop, very short leftovers are removed. */
    fun tidy() = list("SELECT id FROM trip WHERE meters < ${com.nk450.companion.ride.TripRecorder.MIN_TRIP_M}") { it.getLong(0) }.forEach(::delete)

    fun trips(): List<Trip> = list("SELECT id,start,stop,meters,moving,max,from_name,to_name,batt_start,batt_end,charged,dash FROM trip ORDER BY start DESC") {
        Trip(it.getLong(0), it.getLong(1), it.getLong(2), it.getDouble(3), it.getLong(4), it.getDouble(5), it.getString(6), it.getString(7),
            it.getInt(8), it.getInt(9), it.getInt(10) == 1, it.getInt(11) == 1)
    }
    fun points(trip: Long): List<TripPoint> = list("SELECT t,lat,lon,mps FROM point WHERE trip=? ORDER BY t", "$trip") {
        TripPoint(it.getLong(0), LatLon(it.getDouble(1), it.getDouble(2)), it.getDouble(3))
    }
    fun nameTrip(trip: Long, from: String, to: String) { writableDatabase.update("trip", values("from_name" to from, "to_name" to to), "id=?", arrayOf("$trip")) }

    // ---- fuel ----

    fun fills(): List<Fill> = list("SELECT id,t,odo,liters,cost,full FROM fill ORDER BY odo") {
        Fill(it.getLong(0), it.getLong(1), it.getDouble(2), it.getDouble(3), it.getDouble(4), it.getInt(5) == 1)
    }
    fun addFill(f: Fill) { writableDatabase.insertOrThrow("fill", null, values("t" to f.time, "odo" to f.odoKm, "liters" to f.liters, "cost" to f.cost, "full" to f.full)) }
    fun deleteFill(id: Long) { writableDatabase.delete("fill", "id=?", arrayOf("$id")) }

    // ---- maintenance ----

    fun tasks(): List<Task> = list("SELECT id,name,every_km,every_days,last_km,last_t FROM task ORDER BY name") {
        Task(it.getLong(0), it.getString(1), it.getInt(2), it.getInt(3), it.getDouble(4), it.getLong(5))
    }
    fun saveTask(t: Task) {
        val v = values("name" to t.name, "every_km" to t.everyKm, "every_days" to t.everyDays, "last_km" to t.lastKm, "last_t" to t.lastTime)
        if (t.id == 0L) writableDatabase.insertOrThrow("task", null, v) else writableDatabase.update("task", v, "id=?", arrayOf("${t.id}"))
    }
    fun deleteTask(id: Long) { writableDatabase.delete("task", "id=?", arrayOf("$id")) }

    // ---- places ----

    fun places(): List<SavedPlace> = list("SELECT id,kind,name,detail,lat,lon FROM place ORDER BY used DESC") {
        SavedPlace(it.getLong(0), it.getString(1), Place(it.getString(2), it.getString(3), LatLon(it.getDouble(4), it.getDouble(5))))
    }
    /** Home and work exist once. The list of recent places keeps the last ten. */
    fun savePlace(kind: String, p: Place, now: Long = System.currentTimeMillis()) {
        val db = writableDatabase
        if (kind == HOME || kind == WORK) db.delete("place", "kind=?", arrayOf(kind))
        else for (old in places()) if (old.kind == kind && com.nk450.companion.map.MapMath.distance(old.place.at, p.at) < 30) deletePlace(old.id)
        db.insertOrThrow("place", null, values("kind" to kind, "name" to p.name, "detail" to p.detail, "lat" to p.at.lat, "lon" to p.at.lon, "used" to now))
        places().filter { it.kind == RECENT }.drop(10).forEach { deletePlace(it.id) }
    }
    fun deletePlace(id: Long) { writableDatabase.delete("place", "id=?", arrayOf("$id")) }

    // ---- backup ----

    fun backup(out: OutputStream) {
        writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
        context.getDatabasePath(NAME).inputStream().use { it.copyTo(out) }
    }

    companion object {
        private const val NAME = "rides.db"
        const val HOME = "home"; const val WORK = "work"; const val FAVORITE = "favorite"; const val RECENT = "recent"
        @Volatile private var one: RideDb? = null
        fun get(c: Context): RideDb = one ?: synchronized(this) { one ?: RideDb(c.applicationContext).also { one = it } }

        /** Replaces all records with a backup. The old file stays until the new one is known to be good. */
        fun restore(c: Context, input: InputStream) = synchronized(this) {
            val fresh = File(c.cacheDir, "restore.db")
            try {
                fresh.outputStream().use { input.copyTo(it) }
                val trips = try {
                    SQLiteDatabase.openDatabase(fresh.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                        if (db.version != 1) throw IOException("made by a different app version")
                        for (t in listOf("point", "fill", "task", "place", "meta")) db.rawQuery("SELECT count(*) FROM $t", null).use { it.moveToFirst() }
                        db.rawQuery("SELECT count(*) FROM trip", null).use { it.moveToFirst(); it.getInt(0) }
                    }
                } catch (e: android.database.SQLException) { throw IOException("not an NK450 backup", e) }
                one?.close(); one = null
                val target = c.getDatabasePath(NAME)
                target.parentFile?.mkdirs()
                SQLiteDatabase.deleteDatabase(target)
                fresh.copyTo(target, overwrite = true)
                trips
            } finally { fresh.delete() }
        }
    }
}
