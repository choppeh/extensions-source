package eu.kanade.tachiyomi.extension.pt.localcomics

import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.UnmeteredSource
import eu.kanade.tachiyomi.source.model.FilterList
import keiyoushi.annotation.Source
import keiyoushi.network.Fetch
import keiyoushi.network.get
import keiyoushi.source.KeiSource
import keiyoushi.source.model.MangasPage
import keiyoushi.source.model.Page
import keiyoushi.source.model.SChapter
import keiyoushi.source.model.SManga
import keiyoushi.source.model.SMangaUpdate
import keiyoushi.utils.firstInstanceOrNull
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.stringOrNull
import keiyoushi.utils.toJsonElement
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

@Source
abstract class LocalComics :
    KeiSource(),
    ConfigurableSource,
    UnmeteredSource {

    private val apiUrl get() = "$baseUrl/api".toHttpUrl()

    private val preferences by getPreferencesLazy()

    private val username get() = preferences.getString(USERNAME_PREF, "").orEmpty()

    private val password get() = preferences.getString(PASSWORD_PREF, "").orEmpty()

    private val includeNsfw get() = preferences.getBoolean(INCLUDE_NSFW_PREF, true)

    private var token: String
        get() = preferences.getString(TOKEN_PREF, "").orEmpty()
        set(value) {
            preferences.edit().putString(TOKEN_PREF, value).apply()
        }

    override fun OkHttpClient.Builder.configureClient(): OkHttpClient.Builder = addInterceptor(::authIntercept)

    private fun authIntercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val targetBaseUrl = baseUrl.toHttpUrl()

        if (
            request.url.host != targetBaseUrl.host ||
            request.url.port != targetBaseUrl.port ||
            !request.url.encodedPath.startsWith("/api/") ||
            request.url.encodedPath == LOGIN_PATH
        ) {
            return chain.proceed(request)
        }

        val usedToken = loginIfNeeded()
        val response = chain.proceed(request.withToken(usedToken))

        if (response.code != 401) {
            return response
        }

        response.close()
        val renewedToken = loginIfNeeded(rejectedToken = usedToken)
        return chain.proceed(request.withToken(renewedToken))
    }

    private fun Request.withToken(token: String) = newBuilder().header("Authorization", "Bearer $token").build()

    // Concurrent requests wait here, so a token renewed by another thread is reused instead of logging in again.
    @Synchronized
    private fun loginIfNeeded(rejectedToken: String? = null): String {
        val current = token
        if (current.isNotEmpty() && current != rejectedToken) return current

        return login()
    }

    private fun login(): String {
        val loginUser = username
        val loginPassword = password

        if (loginUser.isEmpty() || loginPassword.isEmpty()) {
            throw IOException(MISSING_CREDENTIALS_ERROR)
        }

        val body = FormBody.Builder()
            .add("username", loginUser)
            .add("password", loginPassword)
            .build()

        val request = Request.Builder()
            .url("$baseUrl$LOGIN_PATH")
            .post(body)
            .build()

        val accessToken = client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException(if (response.code == 401) LOGIN_FAILED_ERROR else "HTTP ${response.code}")
            }
            try {
                response.parseAs<LoginResponseDto>().accessToken
            } catch (_: SerializationException) {
                throw IOException(LOGIN_INVALID_RESPONSE_ERROR)
            }
        }

        token = accessToken
        return accessToken
    }

    private fun clearSession() {
        token = ""
    }

    override suspend fun getPopularMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SortFilter(defaultIndex = 1)))

    override suspend fun getLatestMangaList(page: Int): MangasPage = getSearchMangaList(page, "", FilterList(SortFilter(defaultIndex = 0)))

    override suspend fun getSearchMangaList(page: Int, query: String, filters: FilterList): MangasPage {
        val sort = filters.firstInstanceOrNull<SortFilter>()?.sortBy ?: "recent"
        val nsfw = filters.firstInstanceOrNull<NsfwFilter>()?.state ?: includeNsfw
        val selectedGenres = filters.firstInstanceOrNull<GenreFilter>()
            ?.state
            ?.filter { it.state }
            ?.map { it.name }
            .orEmpty()

        val url = apiUrl.newBuilder()
            .addPathSegment("search")
            .addQueryParameter("sort_by", sort)
            .addQueryParameter("page", page.toString())
            .addQueryParameter("per_page", PER_PAGE.toString())
            .addQueryParameter("include_nsfw", nsfw.toString())
            .apply {
                if (query.isNotBlank()) addQueryParameter("title", query)
                selectedGenres.forEach { addQueryParameter("genres", it) }
            }
            .build()

        val dto = client.get(url, Fetch.XHR).parseAs<SearchResponseDto>()
        return MangasPage(dto.data.map { it.toSManga(baseUrl) }, dto.hasNextPage)
    }

    override suspend fun getMangaByUrl(url: HttpUrl): SManga? {
        val targetBaseUrl = baseUrl.toHttpUrl()
        if (url.host != targetBaseUrl.host || url.port != targetBaseUrl.port) return null

        val segments = url.pathSegments.filter { it.isNotEmpty() }
        val slug = when {
            segments.getOrNull(0) == "comics" -> segments.getOrNull(1)
            segments.getOrNull(0) == "api" && segments.getOrNull(1) == "comics" -> segments.getOrNull(2)
            else -> null
        } ?: return null

        client.get(comicDetailsUrl(slug), Fetch.XHR, ensureSuccess = false).use { response ->
            if (response.code == 404) return null
            return response.parseAs<ComicDto>().toSManga(baseUrl).apply { initialized = true }
        }
    }

    override fun getMangaUrl(manga: SManga): String = "$baseUrl/comics/${manga.url}/details"

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        val detailsDeferred = if (fetchDetails) {
            async { client.get(comicDetailsUrl(manga.url), Fetch.XHR).parseAs<ComicDto>().toSManga(baseUrl) }
        } else {
            null
        }
        val chaptersDeferred = if (fetchChapters) {
            async {
                client.get(comicChaptersUrl(manga.url), Fetch.XHR)
                    .parseAs<ListChaptersResponseDto>()
                    .chapters
                    .map { it.toSChapter(manga.url) }
            }
        } else {
            null
        }

        SMangaUpdate(
            manga = detailsDeferred?.await() ?: manga,
            chapters = chaptersDeferred?.await() ?: chapters,
        )
    }

    override fun getChapterUrl(chapter: SChapter): String {
        val comicSlug = chapter.memo["comic_slug"]?.stringOrNull ?: return super.getChapterUrl(chapter)
        return "$baseUrl/comics/$comicSlug/chapters/${chapter.url}"
    }

    override suspend fun getPageList(chapter: SChapter): List<Page> {
        val comicSlug = chapter.memo["comic_slug"]?.stringOrNull
            ?: throw IOException("Slug do quadrinho não encontrado")

        val url = apiUrl.newBuilder()
            .addPathSegment("comics")
            .addPathSegment(comicSlug)
            .addPathSegment("chapters")
            .addPathSegment(chapter.url)
            .build()

        val pagePaths = client.get(url, Fetch.XHR).parseAs<List<String>>()
        return pagePaths.mapIndexed { index, path ->
            Page(index, imageUrl = "$baseUrl$path")
        }
    }

    override val supportsFilterFetching get() = true

    override suspend fun fetchFilterData(): JsonElement {
        val url = apiUrl.newBuilder()
            .addPathSegment("genres")
            .addQueryParameter("include_nsfw", includeNsfw.toString())
            .build()

        return client.get(url, Fetch.XHR)
            .parseAs<List<String>>()
            .sorted()
            .toJsonElement()
    }

    override fun getFilterList(data: JsonElement?): FilterList = FilterList(
        listOfNotNull(
            SortFilter(),
            NsfwFilter(includeNsfw),
            data?.parseAs<List<String>>()?.takeIf { it.isNotEmpty() }?.let(::GenreFilter),
        ),
    )

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        EditTextPreference(screen.context).apply {
            key = USERNAME_PREF
            title = "Usuário"
            summary = "Usuário da conta usada para acessar o servidor LocalComics"
            setDefaultValue("")
            setOnPreferenceChangeListener { _, _ ->
                clearSession()
                true
            }
        }.also(screen::addPreference)

        EditTextPreference(screen.context).apply {
            key = PASSWORD_PREF
            title = "Senha"
            summary = "Senha da conta usada para acessar o servidor LocalComics"
            setDefaultValue("")
            setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            setOnPreferenceChangeListener { _, _ ->
                clearSession()
                true
            }
        }.also(screen::addPreference)

        SwitchPreferenceCompat(screen.context).apply {
            key = INCLUDE_NSFW_PREF
            title = "Mostrar conteúdo NSFW"
            summary = "Inclui quadrinhos marcados como NSFW nas listagens"
            setDefaultValue(true)
        }.also(screen::addPreference)
    }

    private fun comicDetailsUrl(slug: String) = apiUrl.newBuilder()
        .addPathSegment("comics")
        .addPathSegment(slug)
        .addPathSegment("details")
        .build()

    private fun comicChaptersUrl(slug: String) = apiUrl.newBuilder()
        .addPathSegment("comics")
        .addPathSegment(slug)
        .addPathSegment("chapters")
        .build()

    companion object {
        private const val LOGIN_PATH = "/api/auth/login"
        private const val PER_PAGE = 20

        private const val USERNAME_PREF = "username"
        private const val PASSWORD_PREF = "password"
        private const val INCLUDE_NSFW_PREF = "include_nsfw"
        private const val TOKEN_PREF = "token"

        private const val MISSING_CREDENTIALS_ERROR =
            "Configure usuário e senha nas preferências da extensão"
        private const val LOGIN_FAILED_ERROR =
            "Falha no login. Verifique o usuário e a senha nas preferências da extensão."
        private const val LOGIN_INVALID_RESPONSE_ERROR =
            "Falha no login. Não foi possível ler a resposta do servidor."
    }
}
