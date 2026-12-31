package com.enve.app.widgets

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal enum class WidgetKind(val receiver: Class<*>) {
    COVER(CoverWidgetReceiver::class.java),
    SHELF(ShelfWidgetReceiver::class.java);

    companion object {
        fun of(context: Context, appWidgetId: Int): WidgetKind? {
            val provider = AppWidgetManager.getInstance(context).getAppWidgetInfo(appWidgetId)?.provider ?: return null
            if (provider.packageName != context.packageName) return null
            return entries.firstOrNull { it.receiver.name == provider.className }
        }
    }
}

@Serializable
internal data class CoverWidgetConfig(
    val pinnedKey: String? = null,
    val pinnedTitle: String? = null,
    val showProgress: Boolean = false,
    val showPercentage: Boolean = false,
    val showRemaining: Boolean = false,
    val showControls: Boolean = false,
    val showOpenPlayer: Boolean = false,
)

@Serializable
internal enum class ShelfWidgetContent { BOOKS, GOAL, HIGHLIGHT }

@Serializable
internal data class ShelfWidgetConfig(
    val pinnedKeys: List<String> = emptyList(),
    val content: ShelfWidgetContent = ShelfWidgetContent.BOOKS,
)

internal data class WidgetDemand(
    val covers: List<CoverWidgetConfig> = emptyList(),
    val shelves: List<ShelfWidgetConfig> = emptyList(),
) {
    private val bookShelves: List<ShelfWidgetConfig> get() = shelves.filter { it.content == ShelfWidgetContent.BOOKS }
    val isEmpty: Boolean get() = covers.isEmpty() && bookShelves.isEmpty()
    val needsCurrent: Boolean get() = covers.any { it.pinnedKey == null }
    val needsAutomaticShelf: Boolean get() = bookShelves.any { it.pinnedKeys.isEmpty() }
    val needsGoal: Boolean get() = shelves.any { it.content == ShelfWidgetContent.GOAL }
    val needsHighlight: Boolean get() = shelves.any { it.content == ShelfWidgetContent.HIGHLIGHT }
    val pinnedKeys: List<String> get() = (covers.mapNotNull { it.pinnedKey } + bookShelves.flatMap { it.pinnedKeys }).distinct()
}

internal object WidgetConfigStore {
    const val PREFS = "enve_widget_config"
    private const val PLACEMENTS = "placements"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun key(kind: WidgetKind, profileId: String, appWidgetId: Int) = "${kind.name.lowercase()}/$profileId/$appWidgetId"

    fun keysForWidgets(keys: Collection<String>, appWidgetIds: Set<Int>): List<String> = keys.filter { key ->
        WidgetKind.entries.any { key.startsWith("${it.name.lowercase()}/") } &&
            key.substringAfterLast('/').toIntOrNull()?.let { it in appWidgetIds } == true
    }

    fun decodeCover(value: String?): CoverWidgetConfig =
        value?.let { runCatching { json.decodeFromString(CoverWidgetConfig.serializer(), it) }.getOrNull() } ?: CoverWidgetConfig()

    fun decodeShelf(value: String?): ShelfWidgetConfig =
        value?.let { runCatching { json.decodeFromString(ShelfWidgetConfig.serializer(), it) }.getOrNull() }
            ?.let { it.copy(pinnedKeys = it.pinnedKeys.distinct().take(MAX_SHELF_BOOKS)) } ?: ShelfWidgetConfig()

    fun cover(context: Context, profileId: String?, appWidgetId: Int): CoverWidgetConfig =
        decodeCover(profileId?.let { prefs(context).getString(key(WidgetKind.COVER, it, appWidgetId), null) })

    fun shelf(context: Context, profileId: String?, appWidgetId: Int): ShelfWidgetConfig =
        decodeShelf(profileId?.let { prefs(context).getString(key(WidgetKind.SHELF, it, appWidgetId), null) })

    fun saveCover(context: Context, profileId: String, appWidgetId: Int, config: CoverWidgetConfig): Boolean =
        prefs(context).edit()
            .putString(key(WidgetKind.COVER, profileId, appWidgetId), json.encodeToString(CoverWidgetConfig.serializer(), config))
            .commit()

    fun saveShelf(context: Context, profileId: String, appWidgetId: Int, config: ShelfWidgetConfig): Boolean =
        prefs(context).edit()
            .putString(key(WidgetKind.SHELF, profileId, appWidgetId),
                json.encodeToString(ShelfWidgetConfig.serializer(), config.copy(pinnedKeys = config.pinnedKeys.distinct().take(MAX_SHELF_BOOKS))))
            .commit()

    fun remove(context: Context, appWidgetIds: IntArray) {
        val prefs = prefs(context)
        val editor = prefs.edit()
        keysForWidgets(prefs.all.keys, appWidgetIds.toSet()).forEach(editor::remove)
        editor.putLong(PLACEMENTS, System.nanoTime()).apply()
    }

    fun remappedKeys(keys: Collection<String>, mapping: Map<Int, Int>): Map<String, String> =
        keysForWidgets(keys, mapping.keys).associateWith { key ->
            "${key.substringBeforeLast('/')}/${mapping.getValue(key.substringAfterLast('/').toInt())}"
        }

    fun remap(context: Context, oldIds: IntArray, newIds: IntArray) {
        val prefs = prefs(context)
        val values = prefs.all
        val renamed = remappedKeys(values.keys, oldIds.zip(newIds).toMap())
        val editor = prefs.edit()
        renamed.keys.forEach(editor::remove)
        renamed.forEach { (old, new) -> (values[old] as? String)?.let { editor.putString(new, it) } }
        editor.putLong(PLACEMENTS, System.nanoTime()).apply()
    }

    fun all(context: Context): Map<String, *> = prefs(context).all.toMap()

    fun placementsChanged(context: Context) {
        prefs(context).edit().putLong(PLACEMENTS, System.nanoTime()).apply()
    }

    fun demand(context: Context, profileId: String): WidgetDemand {
        val manager = AppWidgetManager.getInstance(context)
        fun ids(kind: WidgetKind) = manager.getAppWidgetIds(ComponentName(context, kind.receiver))
        return WidgetDemand(
            covers = ids(WidgetKind.COVER).map { cover(context, profileId, it) },
            shelves = ids(WidgetKind.SHELF).map { shelf(context, profileId, it) },
        )
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
