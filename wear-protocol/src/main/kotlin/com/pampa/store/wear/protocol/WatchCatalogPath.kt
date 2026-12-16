package com.pampa.store.wear.protocol

/** I DataItem con lo stesso percorso si sovrascrivono su tutti i nodi. Il corpo resta un Catalog v1. */
object WatchCatalogPath {
    const val CAPABILITY = "catalog-per-watch"

    fun forWatch(watchInstallId: String, negotiated: Set<String>): String {
        require(WearIds.isValid(watchInstallId))
        require(Capabilities.CATALOG in negotiated)
        val root = Endpoint.CATALOG.path
        return if (CAPABILITY in negotiated) "$root/$watchInstallId" else root
    }
}
