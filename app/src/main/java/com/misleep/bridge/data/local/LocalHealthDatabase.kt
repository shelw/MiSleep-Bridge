package com.misleep.bridge.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * New local master store for cloud health records. Existing ZIP summary,
 * Health Connect and sleep sync files are not migrated or replaced here.
 */
class LocalHealthDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE heart_rate_samples (
                source TEXT NOT NULL,
                ts INTEGER NOT NULL,
                bpm INTEGER NOT NULL,
                sid TEXT,
                tz_quarters INTEGER,
                update_time INTEGER,
                raw_json TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                fetched_at INTEGER NOT NULL,
                revised INTEGER NOT NULL DEFAULT 0,
                phone INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY(source, ts)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_hr_ts ON heart_rate_samples(ts)")
        db.execSQL(
            """
            CREATE TABLE workouts (
                source TEXT NOT NULL,
                start_ts INTEGER NOT NULL,
                end_ts INTEGER NOT NULL,
                sport_key TEXT NOT NULL,
                category TEXT NOT NULL,
                title TEXT NOT NULL,
                distance_m REAL,
                calories REAL,
                avg_hr INTEGER,
                max_hr INTEGER,
                min_hr INTEGER,
                steps INTEGER,
                avg_pace REAL,
                max_pace REAL,
                min_pace REAL,
                avg_cadence REAL,
                max_cadence REAL,
                max_speed REAL,
                avg_stride REAL,
                elevation_gain REAL,
                max_elevation REAL,
                min_elevation REAL,
                avg_elevation REAL,
                tz_quarters INTEGER,
                sid TEXT,
                raw_json TEXT NOT NULL,
                fingerprint TEXT NOT NULL,
                fetched_at INTEGER NOT NULL,
                revised INTEGER NOT NULL DEFAULT 0,
                gps_device_sid TEXT,
                gps_timestamp INTEGER,
                gps_tz_quarters INTEGER,
                gps_proto_type INTEGER,
                can_fetch_fds INTEGER NOT NULL DEFAULT 0,
                route_status TEXT NOT NULL DEFAULT 'none',
                route_error TEXT,
                raw_track_path TEXT,
                PRIMARY KEY(source, start_ts)
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_workout_start ON workouts(start_ts)")
        db.execSQL(
            """
            CREATE TABLE workout_route_points (
                source TEXT NOT NULL,
                start_ts INTEGER NOT NULL,
                seq INTEGER NOT NULL,
                time_sec INTEGER NOT NULL,
                latitude REAL NOT NULL,
                longitude REAL NOT NULL,
                altitude REAL,
                accuracy REAL,
                speed REAL,
                gps_source INTEGER,
                PRIMARY KEY(source, start_ts, seq)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE sync_cursors (
                source TEXT PRIMARY KEY,
                cursor TEXT,
                last_success INTEGER,
                last_attempt INTEGER,
                consecutive_failures INTEGER NOT NULL DEFAULT 0,
                next_retry_at INTEGER,
                last_error TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE track_configs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                center_lat REAL,
                center_lon REAL,
                radius_m REAL,
                lane_count INTEGER NOT NULL,
                lane_width_m REAL NOT NULL,
                orientation_deg REAL,
                lane1_length_m REAL NOT NULL,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE track_calibrations (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                workout_source TEXT NOT NULL,
                workout_start_ts INTEGER NOT NULL,
                track_id INTEGER,
                lane INTEGER NOT NULL,
                start_distance_m REAL NOT NULL,
                end_distance_m REAL NOT NULL,
                actual_distance_m REAL,
                lap_count REAL,
                scale REAL NOT NULL,
                rms_error_m REAL,
                confidence REAL,
                parameters_json TEXT NOT NULL,
                active INTEGER NOT NULL DEFAULT 1,
                created_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX idx_calibration_workout ON track_calibrations(workout_source, workout_start_ts)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the initial additive local store. Future versions must
        // add compatible migrations here; never drop existing user data.
    }

    fun closeCursor(cursor: Cursor?) {
        cursor?.close()
    }

    companion object {
        private const val DB_NAME = "misleep_local.db"
        private const val DB_VERSION = 1

        @Volatile
        private var instance: LocalHealthDatabase? = null

        /**
         * One helper per process. Every LocalHealthRepository used to create
         * its own SQLiteOpenHelper, so concurrent writers (cloud sync, BLE
         * heart rate, restore) could contend on the same database file.
         */
        fun getInstance(context: Context): LocalHealthDatabase {
            val app = context.applicationContext
            return instance ?: synchronized(this) {
                instance ?: LocalHealthDatabase(app).also { instance = it }
            }
        }
    }
}
