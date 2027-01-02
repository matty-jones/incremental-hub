package com.example.hub.games

/**
 * Resolves the production [GameAdapter] for a registered [adapterId].
 */
object GameAdapters {
    fun create(adapterId: String): GameAdapter? = when (adapterId) {
        "shark-incremental-adapter" -> SharkIncrementalAdapter()
        "fe000000-adapter" -> Fe000000Adapter()
        "trimps-adapter" -> TrimpsAdapter()
        "synergism-adapter" -> SynergismAdapter()
        "ethereal-farm-adapter" -> EtherealFarmAdapter()
        "silicon-beryllium-deus-adapter" -> SiliconBerylliumDeusAdapter()
        else -> null
    }
}
