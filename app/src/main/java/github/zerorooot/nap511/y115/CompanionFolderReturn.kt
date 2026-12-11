package github.zerorooot.nap511.y115

import androidx.compose.runtime.staticCompositionLocalOf

/** A linked folder is a temporary browsing root, not a new standalone app task. */
internal class CompanionFolderReturn(val rootCid: String, val close: () -> Unit) {
    fun shouldReturn(currentCid: String, path: List<String>, loading: Boolean): Boolean =
        currentCid == rootCid || currentCid == "0" || (!loading && rootCid !in path)
    companion object { const val EXTRA_ROOT = "y115_companion_folder_root" }
}

internal val LocalCompanionFolderReturn = staticCompositionLocalOf<CompanionFolderReturn?> { null }
