package github.zerorooot.nap511.y115

import github.zerorooot.nap511.ui.model.SettingUiState

fun SettingUiState.cloudLayout()=CloudDirectoryLayout(magnetRootName,magnetTempName,magnetPlayedName,magnetSavedName,magnetSeedsName,magnetManualSaveCid,(offlineClassificationEnabled&&magnetLtxEnabled&&magnetClassifyTemp),(offlineClassificationEnabled&&magnetLtxEnabled&&magnetLtxArchive),magnetLtxMinMb,magnetLtxDir,magnetLtxConflict,magnetLtxLabel,magnetLtxKeywords,magnetLtxMaxMb)

val SettingUiState.effectiveLtxOnly get()=offlineClassificationEnabled&&magnetLtxEnabled&&magnetLtxOnly
