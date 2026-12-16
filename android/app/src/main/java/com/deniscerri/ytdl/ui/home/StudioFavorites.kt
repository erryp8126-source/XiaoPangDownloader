package com.deniscerri.ytdl.ui.home

internal data class StudioFavorite(val target: String, val name: String, val added: Long)

internal object StudioFavorites {
    // Preserve extraction codes alongside cloud links. A different code or query
    // can point at a different resource, so only identical targets are duplicates.
    fun target(route: LinkRouter.Result): String? = when (route) {
        is LinkRouter.Result.YtDlp -> route.url
        is LinkRouter.Result.Yunx -> route.text
        is LinkRouter.Result.Invalid -> null
    }

    fun save(items: List<StudioFavorite>, link: StudioFavorite): List<StudioFavorite> =
        listOf(link) + items.filterNot { it.target == link.target }

    fun matches(name: String, source: String, query: String): Boolean =
        query.trim().split(Regex("\\s+")).all { term ->
            name.contains(term, ignoreCase = true) || source.contains(term, ignoreCase = true)
        }
}
