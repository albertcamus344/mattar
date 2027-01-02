package com.mattar.app.features.tools

import android.net.Uri
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.core.net.toUri

internal val CropRectMapSaver: Saver<Map<Int, CropRectState>, ArrayList<String>> = Saver(
    save = { map ->
        ArrayList<String>(map.size).apply {
            map.forEach { (pageIndex, rect) ->
                add("$pageIndex|${rect.left}|${rect.top}|${rect.right}|${rect.bottom}")
            }
        }
    },
    restore = { saved ->
        buildMap {
            for (entry in saved) {
                val parts = entry.split('|')
                if (parts.size != 5) continue
                val pageIndex = parts[0].toIntOrNull() ?: continue
                val left = parts[1].toFloatOrNull() ?: continue
                val top = parts[2].toFloatOrNull() ?: continue
                val right = parts[3].toFloatOrNull() ?: continue
                val bottom = parts[4].toFloatOrNull() ?: continue
                put(pageIndex, CropRectState(left = left, top = top, right = right, bottom = bottom))
            }
        }
    },
)

internal val IntSnapshotStateListSaver: Saver<SnapshotStateList<Int>, ArrayList<Int>> = Saver(
    save = { list -> ArrayList(list) },
    restore = { saved ->
        mutableStateListOf<Int>().apply {
            addAll(saved)
        }
    },
)

internal val IntSetSaver: Saver<Set<Int>, ArrayList<Int>> = Saver(
    save = { set -> ArrayList(set) },
    restore = { saved -> saved.toSet() },
)

internal val UriQueueSaver: Saver<SnapshotStateList<Uri>, ArrayList<String>> = Saver(
    save = { list ->
        ArrayList<String>(list.size).apply {
            list.forEach { add(it.toString()) }
        }
    },
    restore = { saved ->
        mutableStateListOf<Uri>().apply {
            saved.forEach { add(it.toUri()) }
        }
    },
)

internal val MergeDocIdQueueSaver: Saver<SnapshotStateList<String>, ArrayList<String>> = Saver(
    save = { list -> ArrayList(list) },
    restore = { saved ->
        mutableStateListOf<String>().apply {
            addAll(saved)
        }
    },
)

internal fun <E : Enum<E>> enumNameSaver(
    entries: List<E>,
    fallback: E,
): Saver<E, String> = Saver(
    save = { it.name },
    restore = { name -> entries.firstOrNull { it.name == name } ?: fallback },
)
