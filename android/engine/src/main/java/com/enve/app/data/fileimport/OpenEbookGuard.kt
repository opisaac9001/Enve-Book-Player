package com.enve.app.data.fileimport

import com.enve.core.data.local.ProfileStorageLocations

object OpenEbookGuard {
    private val holds = HashMap<String, Int>()

    fun hold(locations: ProfileStorageLocations, bookId: String): AutoCloseable {
        val key = key(locations, bookId)
        synchronized(holds) { holds[key] = (holds[key] ?: 0) + 1 }
        var released = false
        return AutoCloseable {
            synchronized(holds) {
                if (released) return@AutoCloseable
                released = true
                val remaining = (holds[key] ?: 1) - 1
                if (remaining <= 0) holds.remove(key) else holds[key] = remaining
            }
        }
    }

    fun isOpen(locations: ProfileStorageLocations, bookId: String): Boolean =
        synchronized(holds) { key(locations, bookId) in holds }

    internal fun commitIfClosed(locations: ProfileStorageLocations, bookId: String, move: () -> Unit) {
        synchronized(holds) {
            check(key(locations, bookId) !in holds) { "Close the book before it is updated." }
            move()
        }
    }

    private fun key(locations: ProfileStorageLocations, bookId: String) = "${locations.filesDirectory.absolutePath}\n$bookId"
}
