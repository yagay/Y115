package github.zerorooot.nap511.y115

import github.zerorooot.nap511.data.model.OfflineTask
import java.util.Locale

/** Only server-confirmed successful tasks, preserving their original magnet URL when supplied. */
internal object CompletedMagnetEvidence {
    fun hashes(tasks: Iterable<OfflineTask>): Set<String> = buildSet {
        for(task in tasks) {
            if(task.status != 2 || task.url.isNotBlank()&&!task.url.startsWith("magnet:",true)) continue
            val serverHash = task.infoHash.lowercase(Locale.ROOT)
            if(!serverHash.matches(Regex("[0-9a-f]{40}"))) continue
            add(serverHash)
            // Explicit task-to-original-URL relation is server evidence, not filename matching.
            val original = MagnetIdentity.hash(task.url)
            if(original.isNotBlank()) add(original)
        }
    }
}
