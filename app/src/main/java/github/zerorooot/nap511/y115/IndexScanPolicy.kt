package github.zerorooot.nap511.y115

/** Routine verification never performs an unbounded historical discovery. */
internal object IndexScanPolicy {
    const val DEFAULT_PARALLELISM=4
    const val MAX_PARALLELISM=10
    fun parallelism(value:Int)=value.coerceIn(1,MAX_PARALLELISM)
    fun historyBudget(manualRebuild:Boolean,configuredPages:Int):Int =
        if(manualRebuild) MagnetRoutePolicy.historyPageLimit(configuredPages) else 0

    fun progressTotal(serverPages:Int,budget:Int):Int =
        if(serverPages>0) serverPages.coerceAtMost(budget) else budget

    fun pendingCount(targets:Set<String>,matches:Map<String,Set<String>>):Int =
        targets.count{matches[it]?.size!=1}
}
