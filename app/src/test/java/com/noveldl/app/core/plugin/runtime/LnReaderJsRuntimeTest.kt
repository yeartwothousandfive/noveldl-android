package com.noveldl.app.core.plugin.runtime

import com.noveldl.app.core.network.StaticUserAgentProvider
import com.noveldl.app.core.plugin.model.PluginFilterCodec
import com.noveldl.app.core.plugin.model.PluginFilterDefinition
import com.noveldl.app.core.plugin.model.PluginFilterValue
import com.noveldl.app.core.plugin.model.PluginRuntimeException
import com.noveldl.app.core.plugin.model.PopularNovelsOptions
import com.noveldl.app.core.plugin.storage.InMemoryPluginKeyValueStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LnReaderJsRuntimeTest {

    private lateinit var server: MockWebServer
    private lateinit var store: InMemoryPluginKeyValueStore
    private lateinit var runtime: LnReaderJsRuntime

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        explicitNulls = false
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = InMemoryPluginKeyValueStore()
        runtime = LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = store,
            json = json,
            dispatcher = Dispatchers.IO,
            allowPrivateNetworkHosts = true,
        )
    }

    @After
    fun tearDown() {
        runBlocking {
            runtime.closeCachedSessions()
        }
        server.shutdown()
    }

    @Test
    fun cheerioPluginEndToEndExecutesAllLnReaderMethods() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/popular?page=1&sort=latest" -> MockResponse().setBody(
                        """
                        <html><body>
                          <div class="novel-card">
                            <a href="/novel/star-forge">Star Forge</a>
                            <img data-src="/img/star.jpg" />
                          </div>
                          <div class="novel-card">
                            <a href="https://cdn.example.com/novel/void">Void Walker</a>
                            <img data-src="https://cdn.example.com/void.png" />
                          </div>
                        </body></html>
                        """.trimIndent(),
                    )

                    "/search?q=Star%20Forge&page=1" -> MockResponse().setBody(
                        """
                        <html><body>
                          <div class="novel-card">
                            <a href="/novel/star-forge">Star Forge</a>
                            <img data-src="/img/star.jpg" />
                          </div>
                        </body></html>
                        """.trimIndent(),
                    )

                    "/novel/star-forge" -> MockResponse().setBody(
                        """
                        <html><body>
                          <h1 class="title">Star Forge</h1>
                          <span class="author">A. Writer</span>
                          <span class="status">Ongoing</span>
                          <div class="genres"><a>Sci-Fi</a><a>Adventure</a></div>
                          <div class="summary"><p>A blacksmith forges stars.</p></div>
                          <ul class="chapters">
                            <li><a href="/novel/star-forge/ch-1">Chapter 1: Spark</a></li>
                            <li><a href="/novel/star-forge/ch-2">Chapter 2: Flame</a></li>
                          </ul>
                        </body></html>
                        """.trimIndent(),
                    )

                    "/novel/star-forge?page=2" -> MockResponse().setBody(
                        """
                        <html><body>
                          <ul class="chapters">
                            <li><a href="/novel/star-forge/ch-3">Chapter 3: Nova</a></li>
                          </ul>
                        </body></html>
                        """.trimIndent(),
                    )

                    "/novel/star-forge/ch-1" -> MockResponse().setBody(
                        """
                        <html><body>
                          <article class="chapter-body">
                            <div class="ad-banner">Buy coins now!</div>
                            <p>First paragraph of the tale.</p>
                            <p>Second paragraph &amp; more.</p>
                          </article>
                        </body></html>
                        """.trimIndent(),
                    )

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val pluginScript = """
            const { load } = require('cheerio');
            const { fetchText } = require('@libs/fetch');
            const { NovelStatus } = require('@libs/novelStatus');
            const { isUrlAbsolute } = require('@libs/isAbsoluteUrl');
            const { encode } = require('urlencode');
            const dayjs = require('dayjs');

            class SampleCheerioPlugin {
              constructor() {
                this.id = 'sample-cheerio';
                this.name = 'Sample Cheerio Source';
                this.version = '1.2.3';
                this.site = '$baseUrl';
                this.icon = 'src/en/sample/icon.png';
              }

              _parseCards(html) {
                const ${'$'} = load(html);
                const list = [];
                ${'$'}('.novel-card').each((_, el) => {
                  const card = ${'$'}(el);
                  const link = card.find('a');
                  const coverRaw = card.find('img').attr('data-src') || '';
                  list.push({
                    name: link.text().trim(),
                    path: link.attr('href'),
                    cover: isUrlAbsolute(coverRaw) ? coverRaw : (this.site + coverRaw),
                  });
                });
                return list;
              }

              async popularNovels(pageNo, options) {
                const sort = options && options.showLatestNovels ? 'latest' : 'popular';
                const html = await fetchText(this.site + '/popular?page=' + pageNo + '&sort=' + sort);
                return this._parseCards(html);
              }

              async searchNovels(term, pageNo) {
                const html = await fetchText(this.site + '/search?q=' + encode(term) + '&page=' + pageNo);
                return this._parseCards(html);
              }

              async parseNovel(novelPath) {
                const html = await fetchText(this.site + novelPath);
                const ${'$'} = load(html);
                const genres = ${'$'}('.genres a').map((_, el) => ${'$'}(el).text().trim()).get().join(', ');
                const chapters = [];
                ${'$'}('.chapters li a').each((idx, el) => {
                  chapters.push({
                    name: ${'$'}(el).text().trim(),
                    path: ${'$'}(el).attr('href'),
                    chapterNumber: idx + 1,
                    releaseTime: dayjs('2026-01-15T00:00:00Z').format('YYYY-MM-DD'),
                  });
                });
                return {
                  name: ${'$'}('h1.title').text().trim(),
                  path: novelPath,
                  author: ${'$'}('.author').text().trim(),
                  status: ${'$'}('.status').text().trim() === 'Ongoing' ? NovelStatus.Ongoing : NovelStatus.Unknown,
                  genres: genres,
                  summary: ${'$'}('.summary').text().trim(),
                  totalPages: 2,
                  chapters: chapters,
                };
              }

              async parsePage(novelPath, page) {
                const html = await fetchText(this.site + novelPath + '?page=' + page);
                const ${'$'} = load(html);
                const chapters = ${'$'}('.chapters li a').map((_, el) => ({
                  name: ${'$'}(el).text().trim(),
                  path: ${'$'}(el).attr('href'),
                })).get();
                return { chapters };
              }

              async parseChapter(chapterPath) {
                const html = await fetchText(this.site + chapterPath);
                const ${'$'} = load(html);
                ${'$'}('.ad-banner').remove();
                return ${'$'}('.chapter-body').html().trim();
              }
            }

            exports.default = new SampleCheerioPlugin();
        """.trimIndent()

        runtime.openSession("sample-cheerio", pluginScript).use { session ->
            assertEquals("sample-cheerio", session.metadata.id)
            assertEquals("Sample Cheerio Source", session.metadata.name)
            assertEquals("1.2.3", session.metadata.version)
            assertTrue(session.metadata.hasParsePage)

            val popular = session.popularNovels(1, PopularNovelsOptions(showLatestNovels = true))
            assertEquals(2, popular.size)
            assertEquals("Star Forge", popular[0].name)
            assertEquals("/novel/star-forge", popular[0].path)
            assertEquals("$baseUrl/img/star.jpg", popular[0].cover)
            assertEquals("https://cdn.example.com/void.png", popular[1].cover)

            val search = session.searchNovels("Star Forge", 1)
            assertEquals(1, search.size)
            assertEquals("Star Forge", search[0].name)

            val novel = session.parseNovel("/novel/star-forge")
            assertEquals("Star Forge", novel.name)
            assertEquals("A. Writer", novel.author)
            assertEquals("Ongoing", novel.status)
            assertEquals("Sci-Fi, Adventure", novel.genres)
            assertEquals("A blacksmith forges stars.", novel.summary)
            assertEquals(2, novel.totalPages)
            assertEquals(2, novel.chapters.size)
            assertEquals("Chapter 1: Spark", novel.chapters[0].name)
            assertEquals("2026-01-15", novel.chapters[0].releaseTime)

            val page2 = session.parsePage("/novel/star-forge", "2")
            assertEquals(1, page2.chapters.size)
            assertEquals("Chapter 3: Nova", page2.chapters[0].name)

            val chapterHtml = session.parseChapter("/novel/star-forge/ch-1")
            assertFalse(chapterHtml.contains("Buy coins now!"))
            assertTrue(chapterHtml.contains("First paragraph of the tale."))
            assertTrue(chapterHtml.contains("Second paragraph &amp; more."))

            val resolved = session.resolveUrl("/novel/star-forge", isNovel = true)
            assertEquals("$baseUrl/novel/star-forge", resolved)
        }
    }

    @Test
    fun htmlParser2AndPluginStorageWorkCorrectly() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse().setBody(
                """
                <!DOCTYPE html>
                <html><body>
                  <div class="content">
                    <p>Hello &mdash; &ldquo;World&rdquo; &amp; Friends!</p>
                    <script>var ignored = "<p>not chapter</p>";</script>
                    <p>Line two.</p>
                  </div>
                </body></html>
                """.trimIndent(),
            ),
        )

        val pluginScript = """
            const { Parser } = require('htmlparser2');
            const { fetchText } = require('@libs/fetch');
            const { storage } = require('@libs/storage');

            class StreamingPlugin {
              constructor() {
                this.id = 'streaming-demo';
                this.name = 'Streaming Demo';
                this.version = '1.0.0';
                this.site = '$baseUrl';
                this.icon = '';
              }

              async parseChapter(chapterPath) {
                const html = await fetchText(this.site + chapterPath);
                const paragraphs = [];
                let inContent = false;
                let inP = false;
                let current = '';

                const parser = new Parser({
                  onopentag(name, attribs) {
                    if (name === 'div' && attribs.class === 'content') inContent = true;
                    if (inContent && name === 'p') {
                      inP = true;
                      current = '';
                    }
                  },
                  ontext(text) {
                    if (inP) current += text;
                  },
                  onclosetag(name) {
                    if (name === 'p' && inP) {
                      paragraphs.push('<p>' + current + '</p>');
                      inP = false;
                    }
                    if (name === 'div' && inContent) inContent = false;
                  },
                });
                parser.write(html);
                parser.end();

                const count = (storage.get('reads') || 0) + 1;
                storage.set('reads', count);
                return paragraphs.join('\n') + '<!--reads:' + count + '-->';
              }
            }

            exports.default = new StreamingPlugin();
        """.trimIndent()

        val result = runtime.parseChapter("streaming-demo", pluginScript, "/ch/1")
        assertTrue(result.contains("<p>Hello \u2014 \u201CWorld\u201D & Friends!</p>"))
        assertTrue(result.contains("<p>Line two.</p>"))
        assertFalse(result.contains("not chapter"))
        assertTrue(result.contains("<!--reads:1-->"))
        assertEquals("1", store.get("streaming-demo", "storage", "reads"))
    }

    @Test
    fun pluginErrorSurfacesCloudflareChallengeMetadata() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("<html><head><title>Just a moment...</title></head><body>cf-turnstile</body></html>"),
        )

        val pluginScript = """
            const { fetchApi } = require('@libs/fetch');
            const { checkResponse, assertNoChallenge } = require('@libs/pluginError');

            exports.default = {
              id: 'cf-test',
              name: 'CF Test',
              version: '1.0.0',
              site: '$baseUrl',
              icon: '',
              async parseChapter(path) {
                const res = await fetchApi(this.site + path);
                checkResponse(res);
                const html = await res.text();
                assertNoChallenge(html, res.url);
                return html;
              }
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.parseChapter("cf-test", pluginScript, "/protected")
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertEquals(403, thrown!!.httpStatus)
        assertTrue(thrown.isCloudflareChallenge)
    }

    @Test
    fun fetchBridgeBlocksNonHttpSchemes() = runBlocking {
        val pluginScript = """
            const { fetchApi } = require('@libs/fetch');
            exports.default = {
              id: 'ssrf-test',
              name: 'SSRF Test',
              version: '1.0.0',
              site: 'https://example.com',
              icon: '',
              async parseChapter() {
                await fetchApi('file:///etc/passwd');
                return 'should-not-succeed';
              }
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.parseChapter("ssrf-test", pluginScript, "/x")
        } catch (e: PluginRuntimeException) {
            thrown = e
        }
        assertTrue(thrown != null)
        assertTrue(thrown!!.message!!.contains("http://", ignoreCase = true))
    }

    @Test
    fun fetchTextSwallowedCloudflare403StillSurfacesChallengeException() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("server", "cloudflare")
                .addHeader("cf-mitigated", "challenge")
                .setBody("<html><head><title>Just a moment...</title></head><body>cf-turnstile</body></html>"),
        )

        val pluginScript = """
            const { fetchText } = require('@libs/fetch');
            const { load } = require('cheerio');

            exports.default = {
              id: 'legacy-fetchtext',
              name: 'Legacy FetchText Plugin',
              version: '1.0.0',
              site: '$baseUrl',
              icon: '',
              async popularNovels(pageNo) {
                const html = await fetchText(this.site + '/popular?page=' + pageNo);
                const ${'$'} = load(html);
                return ${'$'}('.novel').map((_, el) => ({
                  name: ${'$'}(el).text(),
                  path: ${'$'}(el).attr('href') || '',
                })).get();
              }
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.popularNovels(
                "legacy-fetchtext",
                pluginScript,
                pageNo = 1,
            )
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected Cloudflare PluginRuntimeException", thrown != null)
        assertTrue(thrown!!.isCloudflareChallenge)
        assertEquals(403, thrown.httpStatus)
        assertEquals("$baseUrl/popular?page=1", thrown.url)
    }

    @Test
    fun popularNovelsPopulatesPluginDefaultFiltersAndMergesOverridesWithoutMutatingDefaults() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/api/series?sort=popular&limit=20&offset=0" -> MockResponse().setBody(
                        """{"data":[{"title":"Default Sort Novel","slug":"default-sort","cover_url":"https://cdn.example.com/1.jpg"}]}""",
                    )
                    "/api/series?sort=update&limit=20&offset=0" -> MockResponse().setBody(
                        """{"data":[{"title":"Latest Novel","slug":"latest-novel","cover_url":"https://cdn.example.com/2.jpg"}]}""",
                    )
                    "/api/series?sort=rating&status=ongoing&genres=action%2Cfantasy&limit=20&offset=0" -> MockResponse().setBody(
                        """{"data":[{"title":"Filtered Novel","slug":"filtered-novel","cover_url":"https://cdn.example.com/3.jpg"}]}""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val pluginScript = """
            const { fetchApi } = require('@libs/fetch');
            const { FilterTypes } = require('@libs/filterInputs');

            class FilterAwarePlugin {
              constructor() {
                this.id = 'filter-aware';
                this.name = 'Filter Aware';
                this.version = '1.0.0';
                this.site = '$baseUrl';
                this.icon = '';
                this.filters = {
                  sort: {
                    type: FilterTypes.Picker,
                    label: 'Sort by',
                    value: 'popular',
                    options: [
                      { label: 'Popular', value: 'popular' },
                      { label: 'Rating', value: 'rating' },
                    ],
                  },
                  status: {
                    type: FilterTypes.Picker,
                    label: 'Status',
                    value: '',
                    options: [{ label: 'All', value: '' }, { label: 'Ongoing', value: 'ongoing' }],
                  },
                  genres: {
                    type: FilterTypes.CheckboxGroup,
                    label: 'Genres',
                    value: [],
                    options: [{ label: 'Action', value: 'action' }, { label: 'Fantasy', value: 'fantasy' }],
                  },
                };
              }

              async popularNovels(pageNo, { showLatestNovels, filters }) {
                const params = new URLSearchParams({
                  sort: showLatestNovels ? 'update' : filters.sort.value,
                });
                if (filters.status.value) params.set('status', filters.status.value);
                if (filters.genres.value.length) params.set('genres', filters.genres.value.join(','));
                params.set('limit', '20');
                params.set('offset', String(20 * (pageNo - 1)));
                // Mutate passed filter array to verify plugin defaults are isolated by cloning.
                filters.genres.value.push('mutated');

                const res = await fetchApi(this.site + '/api/series?' + params.toString());
                const body = await res.json();
                return (body.data || []).map((item) => ({
                  name: item.title,
                  path: 'novels/' + item.slug,
                  cover: item.cover_url,
                }));
              }
            }

            exports.default = new FilterAwarePlugin();
        """.trimIndent()

        runtime.openSession("filter-aware", pluginScript).use { session ->
            assertTrue(session.metadata.hasFilters)

            // Default options (filtersJson = null) must populate plugin.filters defaults.
            val popular = session.popularNovels(1, PopularNovelsOptions(showLatestNovels = false))
            assertEquals(1, popular.size)
            assertEquals("Default Sort Novel", popular[0].name)

            // Latest mode should still see clean, unmutated plugin defaults.
            val latest = session.popularNovels(1, PopularNovelsOptions(showLatestNovels = true))
            assertEquals(1, latest.size)
            assertEquals("Latest Novel", latest[0].name)

            // Partial filter overrides should merge over plugin defaults.
            val filtered = session.popularNovels(
                1,
                PopularNovelsOptions(
                    showLatestNovels = false,
                    filtersJson = """{"sort":{"value":"rating"},"status":{"value":"ongoing"},"genres":{"value":["action","fantasy"]}}""",
                ),
            )
            assertEquals(1, filtered.size)
            assertEquals("Filtered Novel", filtered[0].name)
        }
    }

    @Test
    fun jsErrorsPreserveStackTraceSeparatelyFromMessage() = runBlocking {
        val pluginScript = """
            exports.default = {
              id: 'boom-plugin',
              name: 'Boom Plugin',
              version: '1.0.0',
              site: 'https://example.com',
              icon: '',
              async popularNovels() {
                throw new TypeError('simulated boom');
              }
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.popularNovels(
                "boom-plugin",
                pluginScript,
                pageNo = 1,
            )
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertTrue(
            "Expected concise single-line message, got: ${thrown!!.message}",
            thrown.message!!.contains("simulated boom") && !thrown.message!!.contains("\n"),
        )
        assertTrue("Expected non-blank JS stack trace", !thrown.jsStack.isNullOrBlank())
        assertTrue("Expected JS frame in stack trace", thrown.jsStack!!.contains("popularNovels"))
    }

    @Test
    fun responseJsonOnHtml404AllowsPluginTryCatchAndIncludesHttpStatus() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.path) {
                    "/trending?page=1" -> MockResponse()
                        .setResponseCode(404)
                        .setHeader("Content-Type", "text/html; charset=utf-8")
                        .setBody("<!DOCTYPE html><html><body><h1>404 Not Found</h1></body></html>")

                    "/genre/fantasy/1" -> MockResponse()
                        .setHeader("Content-Type", "application/json")
                        .setBody("""{"stories":[{"title":"Chronicles of Mist","id":"42"}]}""")

                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        // Mirrors compiled TypeScript __awaiter/try-catch around response.json() plus genre picker filter.
        val pluginScript = """
            const { fetchApi } = require('@libs/fetch');
            const { FilterTypes } = require('@libs/filterInputs');

            class GenreCatalogPlugin {
              constructor() {
                this.id = 'genre-catalog';
                this.name = 'Genre Catalog';
                this.version = '1.0.0';
                this.site = '$baseUrl';
                this.icon = '';
                this.filters = {
                  genres: {
                    type: FilterTypes.Picker,
                    label: 'Genre',
                    value: '',
                    options: [
                      { label: 'Fantasy', value: 'fantasy' },
                      { label: 'Mystery', value: 'mystery' },
                    ],
                  },
                };
              }

              async popularNovels(pageNo, { filters }) {
                const genre = filters && filters.genres && filters.genres.value;
                const url = genre
                  ? this.site + '/genre/' + genre + '/' + pageNo
                  : this.site + '/trending?page=' + pageNo;
                const res = await fetchApi(url);
                let data;
                try {
                  data = await res.json();
                } catch (_err) {
                  throw new Error('Failed to load novels, try opening in webview.');
                }
                return (data.stories || []).map((s) => ({
                  name: s.title,
                  path: 'story/' + s.id,
                  cover: '',
                }));
              }
            }

            exports.default = new GenreCatalogPlugin();
        """.trimIndent()

        runtime.openSession("genre-catalog", pluginScript).use { session ->
            // 1. Default route returns HTML 404; plugin's catch block must execute cleanly and HTTP 404 is attached.
            var thrown: PluginRuntimeException? = null
            try {
                session.popularNovels(1)
            } catch (e: PluginRuntimeException) {
                thrown = e
            }
            assertTrue("Expected PluginRuntimeException", thrown != null)
            assertEquals(404, thrown!!.httpStatus)
            assertEquals("$baseUrl/trending?page=1", thrown.url)
            assertTrue(
                "Expected plugin catch message with HTTP 404 hint, got: ${thrown.message}",
                thrown.message!!.contains("Failed to load novels") && thrown.message!!.contains("HTTP 404"),
            )

            // 2. Reading plugin filters and applying a Picker override switches to the working genre endpoint.
            val defs = session.getFilters()
            assertEquals(1, defs.size)
            val genreDef = defs.first() as PluginFilterDefinition.Picker
            assertEquals("genres", genreDef.key)
            assertEquals("", genreDef.defaultValue)

            val filterValues = PluginFilterCodec.defaultValues(defs) +
                ("genres" to PluginFilterValue.Text("fantasy"))
            val filtersJson = PluginFilterCodec.toFiltersJson(defs, filterValues)
            val novels = session.popularNovels(1, PopularNovelsOptions(filtersJson = filtersJson))
            assertEquals(1, novels.size)
            assertEquals("Chronicles of Mist", novels[0].name)
        }
    }

    @Test
    fun uncaughtResponseJsonOnHtml404SurfacesHttpStatusAndHtmlHint() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse()
                    .setResponseCode(404)
                    .setHeader("Content-Type", "text/html")
                    .setBody("<html><body>Not found</body></html>")
            }
        }

        val pluginScript = """
            const { fetchApi } = require('@libs/fetch');
            exports.default = {
              id: 'uncaught-json',
              name: 'Uncaught Json',
              version: '1.0.0',
              site: '$baseUrl',
              icon: '',
              async popularNovels() {
                const res = await fetchApi(this.site + '/missing');
                return await res.json();
              },
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.popularNovels(
                "uncaught-json",
                pluginScript,
                pageNo = 1,
            )
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertEquals(404, thrown!!.httpStatus)
        assertEquals("$baseUrl/missing", thrown.url)
        assertTrue(
            "Expected HTTP 404 HTML hint, got: ${thrown.message}",
            thrown.message!!.contains("HTTP 404") && thrown.message!!.contains("HTML"),
        )
    }

    @Test
    fun nullRejectionInPluginProducesFallbackErrorMessage() = runBlocking {
        val pluginScript = """
            exports.default = {
              id: 'null-reject',
              name: 'Null Reject',
              version: '1.0.0',
              site: 'https://example.com',
              icon: '',
              async popularNovels() {
                throw null;
              },
            };
        """.trimIndent()

        var thrown: PluginRuntimeException? = null
        try {
            runtime.popularNovels(
                "null-reject",
                pluginScript,
                pageNo = 1,
            )
        } catch (e: PluginRuntimeException) {
            thrown = e
        }

        assertTrue("Expected PluginRuntimeException", thrown != null)
        assertEquals("Plugin execution failed", thrown!!.message)
    }

    @Test
    fun openSessionLoadsUnsignedPluginScript() = runBlocking {
        val pluginScript = """
            exports.default = {
              id: 'unsigned-plugin',
              name: 'Unsigned Plugin',
              version: '1.0.0',
              site: 'https://example.com',
              icon: '',
            };
        """.trimIndent()

        runtime.openSession("unsigned-plugin", pluginScript).use { session ->
            assertEquals("unsigned-plugin", session.metadata.id)
            assertEquals("Unsigned Plugin", session.metadata.name)
        }
    }

    @Test
    fun cachedSessionsSurviveLruEvictionWithRealQuickJsHost() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"items":[{"name":"Result $path","path":"$path","cover":""}]}""")
            }
        }

        fun makePlugin(id: String): String = """
            const { fetchApi } = require('@libs/fetch');
            exports.default = {
              id: '$id',
              name: 'Plugin $id',
              version: '1.0.0',
              site: '$baseUrl',
              icon: '',
              async searchNovels(term, pageNo) {
                const res = await fetchApi(this.site + '/$id?q=' + encodeURIComponent(term) + '&p=' + pageNo);
                const data = await res.json();
                return data.items || [];
              }
            };
        """.trimIndent()

        val lruRuntime = LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = InMemoryPluginKeyValueStore(),
            json = json,
            dispatcher = Dispatchers.IO,
            hostFactory = QuickJsHostFactory,
            maxCachedSessions = 2,
            allowPrivateNetworkHosts = true,
        )

        try {
            val r1 = lruRuntime.searchNovels("p1", makePlugin("p1"), "alpha", 1)
            assertEquals(1, r1.size)

            val r2 = lruRuntime.searchNovels("p2", makePlugin("p2"), "alpha", 1)
            assertEquals(1, r2.size)

            // Adding p3 evicts and closes p1; surviving p2 and new p3 must keep working.
            val r3 = lruRuntime.searchNovels("p3", makePlugin("p3"), "alpha", 1)
            assertEquals(1, r3.size)

            val r2Again = lruRuntime.searchNovels("p2", makePlugin("p2"), "beta", 1)
            assertEquals(1, r2Again.size)
            assertTrue(r2Again.first().name.contains("/p2?q=beta"))

            val r3Again = lruRuntime.searchNovels("p3", makePlugin("p3"), "gamma", 1)
            assertEquals(1, r3Again.size)
            assertTrue(r3Again.first().name.contains("/p3?q=gamma"))

            lruRuntime.closeCachedSessions()

            val r1AfterClear = lruRuntime.searchNovels("p1", makePlugin("p1"), "delta", 1)
            assertEquals(1, r1AfterClear.size)
            assertTrue(r1AfterClear.first().name.contains("/p1?q=delta"))
        } finally {
            lruRuntime.closeCachedSessions()
        }
    }

    @Test
    fun concurrentMultiPluginSearchesSurviveEvictionAcrossRounds() = runBlocking {
        val baseUrl = server.url("").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody("""{"items":[{"name":"Hit $path","path":"$path","cover":""}]}""")
            }
        }

        val pluginIds = listOf("p1", "p2", "p3", "p4", "p5", "p6")
        val scripts = pluginIds.associateWith { id ->
            """
            const { fetchApi } = require('@libs/fetch');
            exports.default = {
              id: '$id',
              name: 'Plugin $id',
              version: '1.0.0',
              site: '$baseUrl',
              icon: '',
              async searchNovels(term, pageNo) {
                const res = await fetchApi(this.site + '/$id?q=' + encodeURIComponent(term) + '&p=' + pageNo);
                const data = await res.json();
                return data.items || [];
              }
            };
            """.trimIndent()
        }

        val sharedRuntime = LnReaderJsRuntime(
            okHttpClient = OkHttpClient.Builder().build(),
            userAgentProvider = StaticUserAgentProvider("NovelDL-Test-Agent/1.0"),
            keyValueStore = InMemoryPluginKeyValueStore(),
            json = json,
            dispatcher = Dispatchers.IO,
            hostFactory = QuickJsHostFactory,
            maxCachedSessions = 4,
            allowPrivateNetworkHosts = true,
        )

        try {
            val semaphore = Semaphore(3)
            for (round in 1..3) {
                val outcomes = coroutineScope {
                    pluginIds.map { id ->
                        async(Dispatchers.IO) {
                            semaphore.withPermit {
                                id to sharedRuntime.searchNovels(id, scripts.getValue(id), "round$round", 1)
                            }
                        }
                    }.awaitAll()
                }
                assertEquals(6, outcomes.size)
                for ((id, items) in outcomes) {
                    assertEquals("Expected 1 hit for $id in round $round", 1, items.size)
                    assertTrue(items.first().name.contains("/$id?q=round$round"))
                }
            }
        } finally {
            sharedRuntime.closeCachedSessions()
        }
    }
}
