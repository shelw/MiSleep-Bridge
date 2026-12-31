package com.misleep.bridge.health

/** All read/write permissions currently required by the all-health test bridge. */
object AllHealthPermissions {
    /** Extra Health Connect permission required to write an ExerciseSessionRecord with a route. */
    const val ROUTE_WRITE = "android.permission.health.WRITE_EXERCISE_ROUTE"

    val required: Set<String> = AllHealthType.entries
        .flatMap { listOf(it.readPermission, it.writePermission) }
        .toSet()

    val sleepOnly: Set<String> = setOf(
        "android.permission.health.READ_SLEEP",
        "android.permission.health.WRITE_SLEEP"
    )
}
