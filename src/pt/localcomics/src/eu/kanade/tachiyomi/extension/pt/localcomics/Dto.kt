package eu.kanade.tachiyomi.extension.pt.localcomics

import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.utils.MarkdownDescription
import keiyoushi.utils.tryParseDateTime
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.format.DateTimeFormatter

@Serializable
class LoginResponseDto(
    @SerialName("access_token")
    val accessToken: String,
)

@Serializable
class SearchResponseDto(
    private val page: Int,
    @SerialName("total_pages")
    private val totalPages: Int,
    val data: List<ComicDto>,
) {
    val hasNextPage get() = page < totalPages
}

@Serializable
class ComicInfoMetadataDto(
    val summary: String?,
    val writer: String?,
    val year: String?,
    val status: String?,
)

@Serializable
class ComicDto(
    private val title: String,
    private val slug: String,
    private val metadata: ComicInfoMetadataDto?,
    @SerialName("genres_list")
    private val genresList: List<String> = emptyList(),
    @SerialName("cover_url")
    private val coverUrl: String?,
    @SerialName("is_nsfw")
    private val isNsfw: Boolean = false,
) {
    fun toSManga(baseUrl: String): SManga = SManga(
        url = slug,
        title = title,
        author = metadata?.writer?.takeUnless { it.isBlank() || it == "Desconhecido" || it == "Não informado" },
        description = MarkdownDescription.Builder()
            .info(metadata?.year?.takeUnless { it.isBlank() || it == "N/A" })
            .separator()
            .description(metadata?.summary?.takeUnless { it.isBlank() || it == "Sem sinopse disponível." })
            .build(),
        genres = (genresList + if (isNsfw) listOf("NSFW") else emptyList()).distinct(),
        status = parseStatus(metadata?.status),
        thumbnailUrl = coverUrl?.let { "$baseUrl$it" },
        contentRating = if (isNsfw) SManga.ContentRating.Adults else null,
    )

    private fun parseStatus(status: String?): SManga.Status = when (status?.trim()?.lowercase()) {
        "ongoing", "em andamento", "em lançamento", "ativo" -> SManga.Status.ONGOING
        "completed", "completo", "concluído", "concluido", "finalizado" -> SManga.Status.COMPLETED
        "licensed", "licenciado" -> SManga.Status.LICENSED
        "publishing finished", "publicação finalizada", "publicacao finalizada" -> SManga.Status.PUBLISHING_FINISHED
        "cancelled", "canceled", "cancelado" -> SManga.Status.CANCELLED
        "on hiatus", "hiatus", "em hiato", "hiato", "pausado" -> SManga.Status.ON_HIATUS
        else -> SManga.Status.UNKNOWN
    }
}

@Serializable
class ListChaptersResponseDto(
    val chapters: List<ChapterDto>,
)

@Serializable
class ChapterDto(
    private val filename: String,
    private val title: String?,
    private val scanlator: String?,
    @SerialName("modified_at")
    private val modifiedAt: String?,
) {
    fun toSChapter(comicSlug: String): SChapter = SChapter(
        url = filename,
        name = title?.takeIf { it.isNotBlank() } ?: filename.replace(CBZ_EXTENSION_REGEX, ""),
        scanlators = listOfNotNull(scanlator?.takeIf { it.isNotBlank() }),
        dateUpload = DATE_FORMATTER.tryParseDateTime(modifiedAt),
        memo = buildJsonObject {
            put("comic_slug", comicSlug)
        },
    )

    companion object {
        private val CBZ_EXTENSION_REGEX = """\.cbz$""".toRegex(RegexOption.IGNORE_CASE)
        private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
