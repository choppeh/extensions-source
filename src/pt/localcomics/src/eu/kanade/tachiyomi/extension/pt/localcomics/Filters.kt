package eu.kanade.tachiyomi.extension.pt.localcomics

import eu.kanade.tachiyomi.source.model.Filter

class SortFilter(defaultIndex: Int = 0) :
    Filter.Select<String>(
        "Ordenar por",
        SORT_OPTIONS.map { it.first }.toTypedArray(),
        defaultIndex,
    ) {
    val sortBy get() = SORT_OPTIONS[state].second

    companion object {
        private val SORT_OPTIONS = arrayOf(
            "Mais recentes" to "recent",
            "A-Z" to "az",
            "Z-A" to "za",
            "Maior tamanho" to "size_desc",
            "Menor tamanho" to "size_asc",
            "Mais capítulos" to "chapters_desc",
        )
    }
}

class NsfwFilter(defaultState: Boolean = true) : Filter.CheckBox("Incluir NSFW", defaultState)

class GenreCheckBox(name: String) : Filter.CheckBox(name)

class GenreFilter(genres: List<String>) : Filter.Group<GenreCheckBox>("Gêneros", genres.map(::GenreCheckBox))
