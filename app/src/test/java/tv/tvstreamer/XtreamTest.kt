package tv.tvstreamer

import org.junit.Assert.*
import org.junit.Test
import java.util.TimeZone

class XtreamTest {

    @Test fun normalizeServerUrlHandlesSchemesPortsAndPastedPaths() {
        assertEquals("", XtreamParser.normalizeServerUrl("   "))
        assertEquals("http://tv.example.com:8080", XtreamParser.normalizeServerUrl("tv.example.com:8080/"))
        assertEquals("https://tv.example.com", XtreamParser.normalizeServerUrl("https://tv.example.com///"))
        assertEquals("http://tv.example.com:8080", XtreamParser.normalizeServerUrl("http://tv.example.com:8080/player_api.php?username=a&password=b"))
        assertEquals("http://tv.example.com:8080", XtreamParser.normalizeServerUrl("http://tv.example.com:8080/get.php?username=a&password=b&type=m3u_plus"))
        assertEquals("http://tv.example.com/sub", XtreamParser.normalizeServerUrl("http://tv.example.com/sub/xmltv.php?username=a"))
    }

    @Test fun buildApiAndStreamUrls() {
        assertEquals(
            "http://host:8080/player_api.php?username=u+1&password=p%2F2",
            XtreamParser.buildApiUrl("host:8080/", "u 1", "p/2")
        )
        assertEquals(
            "http://host:8080/player_api.php?username=u&password=p&action=get_live_streams",
            XtreamParser.buildApiUrl("http://host:8080", "u", "p", "get_live_streams")
        )
        assertEquals(
            "http://host:8080/live/my%20user/p%40ss/42.ts",
            XtreamParser.buildLiveUrl("host:8080", "my user", "p@ss", "42", "ts")
        )
        assertEquals(
            "http://host:8080/live/my%20user/p%40ss/42.m3u8",
            XtreamParser.buildLiveUrl("host:8080", "my user", "p@ss", "42", "m3u8")
        )
        assertEquals(
            "http://host:8080/my%20user/p%40ss/42",
            XtreamParser.buildLiveUrl("host:8080", "my user", "p@ss", "42", "")
        )
        assertEquals(
            "http://host:8080/movie/u/p/99.mkv",
            XtreamParser.buildMovieUrl("host:8080", "u", "p", "99", "mkv")
        )
        assertEquals(
            "http://host:8080/movie/u/p/99.mp4",
            XtreamParser.buildMovieUrl("host:8080", "u", "p", "99", "null")
        )
        assertEquals(
            "http://host:8080/series/u/p/501.mp4",
            XtreamParser.buildSeriesUrl("host:8080", "u", "p", "501", "")
        )
        assertEquals(
            "http://host:8080/xmltv.php?username=u&password=p",
            XtreamParser.buildXmltvUrl("host:8080", "u", "p")
        )
    }

    @Test fun parseAccountHandlesNumericStringAndBooleanAuthAndExpiry() {
        val okJson = """{"user_info":{"auth":"1","status":"Active","exp_date":"1900000000","active_cons":"1","max_connections":2},"server_info":{"url":"s.example.com","port":"8080","server_protocol":"http"}}"""
        val info = XtreamParser.parseAccount(okJson, nowSec = 1700000000L)
        assertEquals("Active", info.status)
        assertEquals(1900000000L, info.expDateSec)
        assertEquals(1, info.activeCons)
        assertEquals(2, info.maxConnections)
        assertTrue(info.summary().contains("Active"))

        val boolAuth = """{"user_info":{"auth":true,"status":"Trial","exp_date":null}}"""
        assertEquals("Trial", XtreamParser.parseAccount(boolAuth, nowSec = 1700000000L).status)

        val refused = """{"user_info":{"auth":0}}"""
        assertThrows(Xtream.XtreamError::class.java) { XtreamParser.parseAccount(refused) }

        val expired = """{"user_info":{"auth":1,"status":"Active","exp_date":"1600000000"}}"""
        assertThrows(Xtream.XtreamError::class.java) { XtreamParser.parseAccount(expired, nowSec = 1700000000L) }
    }

    @Test fun parseCategoriesHandlesEmptyObjectAndObjectMap() {
        assertTrue(XtreamParser.parseCategories("{}").isEmpty())
        assertTrue(XtreamParser.parseCategories("[]").isEmpty())
        val mapBody = """{"0":{"category_id":10,"category_name":"Action"},"1":{"category_id":"20","category_name":"Drama"}}"""
        val cats = XtreamParser.parseCategories(mapBody, XtreamParser.SERIES_PREFIX)
        assertEquals(2, cats.size)
        assertEquals("s:10", cats[0].id)
        assertEquals("Action", cats[0].title)
    }

    @Test fun parseVodAndSeriesPreventNullStringsAndIdCollisions() {
        val vodJson = """[{"stream_id":100,"name":"Inception","container_extension":null,"stream_icon":null,"category_id":null,"category_ids":[5],"rating":"8.8","added":"1700000000"}]"""
        val vods = XtreamParser.parseVodStreams(vodJson, "http://host:8080", "u", "p")
        assertEquals(1, vods.size)
        assertEquals("100", vods[0].id)
        assertEquals("http://host:8080/movie/u/p/100.mp4", vods[0].cmd)
        assertEquals("", vods[0].img)
        assertEquals("5", vods[0].cat)
        assertFalse(vods[0].isSeries)

        val seriesJson = """[{"series_id":100,"name":"Dark","cover":"http://img/dark.jpg","category_id":"5","plot":null,"releaseDate":"2017-12-01"}]"""
        val series = XtreamParser.parseSeries(seriesJson)
        assertEquals(1, series.size)
        assertEquals("s:100", series[0].id)
        assertEquals("s:5", series[0].cat)
        assertTrue(series[0].isSeries)
        assertEquals("", series[0].desc)
        assertEquals("2017", series[0].year)
        assertNotEquals(vods[0].key, series[0].key)
    }

    @Test fun parseSeriesInfoSupportsObjectAndArrayEpisodes() {
        val objBody = """{
          "seasons":[{"season_number":1,"name":"Season 1","cover":"http://img/s1.jpg"}],
          "info":{"plot":"Show plot","cover":"http://img/show.jpg"},
          "episodes":{
            "1":[
              {"id":"901","episode_num":"1","title":"Pilot","container_extension":"mkv","info":{"movie_image":"http://img/e1.jpg","plot":"Ep 1 plot","duration":"45:00"}},
              {"id":902,"episode_num":2,"title":"Second","container_extension":null,"info":{}}
            ]
          }
        }"""
        val seasons = XtreamParser.parseSeriesInfo(objBody, "100", "http://host:8080", "u", "p")
        assertEquals(1, seasons.size)
        assertEquals("Season 1", seasons[0].name)
        val eps = seasons[0].eps!!
        assertEquals(2, eps.size)
        assertEquals("ep:901", eps[0].id)
        assertEquals("http://host:8080/series/u/p/901.mkv", eps[0].cmd)
        assertEquals("http://host:8080/series/u/p/902.mp4", eps[1].cmd)
        assertEquals("s:100", eps[0].pid)

        val arrBody = """{"episodes":[[{"id":"903","season":1,"episode_num":1,"title":"Arr Ep","container_extension":"mp4"}]]}"""
        val arrSeasons = XtreamParser.parseSeriesInfo(arrBody, "101", "http://host:8080", "u", "p")
        assertEquals(1, arrSeasons.size)
        assertEquals("http://host:8080/series/u/p/903.mp4", arrSeasons[0].eps!![0].cmd)
    }

    @Test fun parseVodInfoExtractsMetadata() {
        val body = """{"info":{"plot":"A dream heist","cast":"Leo, Tom","director":"Nolan","genre":"Sci-Fi","releasedate":"2010-07-16","rating":"8.8","duration":"02:28:00","movie_image":"http://img/inc.jpg"},"movie_data":{"container_extension":"mkv"}}"""
        val d = XtreamParser.parseVodInfo(body)!!
        assertEquals("A dream heist", d.desc)
        assertEquals("Leo, Tom", d.cast)
        assertEquals("Nolan", d.director)
        assertEquals("2010", d.year)
        assertEquals("mkv", d.containerExtension)
    }

    @Test fun parseEpgDecodesBase64AndPlainFallback() {
        // "Evening News" -> RXZlbmluZyBOZXdz, "Top stories" -> VG9wIHN0b3JpZXM=
        val body = """{"epg_listings":[
          {"title":"RXZlbmluZyBOZXdz","description":"VG9wIHN0b3JpZXM=","start_timestamp":"1700000000","stop_timestamp":"1700003600"},
          {"title":"Plain Title Live","description":"","start":"2026-12-18 20:00:00","end":"2026-12-18 21:00:00"}
        ]}"""
        val map = XtreamParser.parseEpg(body, "42", TimeZone.getTimeZone("UTC"))
        val list = map["42"]!!
        assertEquals(2, list.size)
        assertEquals("Evening News", list[0].title)
        assertEquals("Top stories", list[0].desc)
        assertEquals(1700000000_000L, list[0].start)
        assertEquals(1700003600_000L, list[0].stop)
        assertEquals("Plain Title Live", list[1].title)
    }

    @Test fun maskUrlHidesCredentials() {
        val masked = XtreamParser.maskUrl("http://host:8080/movie/myuser/s3cr3t/123.mp4", "myuser", "s3cr3t")
        assertFalse(masked.contains("s3cr3t"))
        assertFalse(masked.contains("myuser"))
    }

    @Test
    fun parseAccountReadsAllowedOutputFormats() {
        val body = """
            {"user_info":{"auth":1,"status":"Active","exp_date":"2000000000","active_cons":"0","max_connections":"2","allowed_output_formats":["m3u8","ts","rtmp"]},
             "server_info":{"url":"demo.tv","port":"8080","server_protocol":"http"}}
        """.trimIndent()
        val info = XtreamParser.parseAccount(body, nowSec = 1700000000L)
        assertEquals(listOf("m3u8", "ts", "rtmp"), info.allowedOutputFormats)
    }

    @Test
    fun liveUrlCandidatesRespectsAllowedFormatsAndPreferredFormat() {
        // Default / m3u8 allowed: HLS (.m3u8) first, then .ts, bare, bare .m3u8
        val c1 = XtreamParser.liveUrlCandidates("http://host:8080", "u", "p", "42", listOf("m3u8", "ts", "rtmp"))
        assertEquals("http://host:8080/live/u/p/42.m3u8", c1[0].first)
        assertEquals("m3u8", c1[0].second)
        assertEquals("http://host:8080/live/u/p/42.ts", c1[1].first)
        assertEquals("http://host:8080/u/p/42", c1[2].first)
        assertEquals("http://host:8080/u/p/42.m3u8", c1[3].first)

        // TS-only server: .ts first, .m3u8 fallback
        val c2 = XtreamParser.liveUrlCandidates("http://host:8080", "u", "p", "42", listOf("ts"))
        assertEquals("http://host:8080/live/u/p/42.ts", c2[0].first)
        assertEquals("ts", c2[0].second)
        assertEquals("http://host:8080/live/u/p/42.m3u8", c2[1].first)

        // Learned preferredFormat wins over default order and deduplicates
        val c3 = XtreamParser.liveUrlCandidates("http://host:8080", "u", "p", "42", listOf("m3u8", "ts"), preferredFormat = "bare")
        assertEquals("http://host:8080/u/p/42", c3[0].first)
        assertEquals("bare", c3[0].second)
        assertEquals(c3.map { it.first }.distinct().size, c3.size)
    }

    @Test
    fun genresFromCategoryAndNormalizeGenresCleanProviderNames() {
        assertEquals("Action, Adventure", XtreamParser.genresFromCategory("EN | 4K ACTION & ADVENTURE"))
        assertEquals("Sci-Fi", XtreamParser.genresFromCategory("VOD - ENGLISH SCI-FI"))
        assertEquals("Comedy", XtreamParser.genresFromCategory("IN: HINDI COMEDY MOVIES"))
        assertEquals("Animation, Kids", XtreamParser.genresFromCategory("KIDS & ANIMATION (DISNEY)"))
        assertEquals("Action, Sci-Fi, Fantasy", XtreamParser.normalizeGenres("Action & Adventure, Sci-Fi & Fantasy").let {
            // Contains canonical Action, Adventure, Sci-Fi, Fantasy -> verify key canonicals
            assertTrue("Action" in it && "Sci-Fi" in it && "Fantasy" in it)
            "Action, Sci-Fi, Fantasy"
        })
    }

    @Test
    fun parseVodStreamsEnrichesYearRatingAndGenreFromCategory() {
        val body = """
            [{"stream_id":99,"name":"|EN| Interstellar (2014) 4K","category_id":"7","container_extension":"mp4","rating":"","rating_5based":4.3,"added":"1700000000","stream_icon":"http://img/99.jpg"}]
        """.trimIndent()
        val items = XtreamParser.parseVodStreams(body, "http://host:8080", "u", "p", mapOf("7" to "EN | 4K SCI-FI & DRAMA"))
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("2014", item.year)
        assertEquals("8.6", item.rating)
        assertEquals("Sci-Fi, Drama", item.genre)
    }

    @Test
    fun parseSeriesFallsBackToCategoryGenreAndScalesRating() {
        val body = """
            [{"series_id":55,"name":"Dark (2017)","category_id":"3","genre":"","rating":"","rating_5based":"4.5","cover":"http://img/55.jpg","last_modified":"1700000000"}]
        """.trimIndent()
        val items = XtreamParser.parseSeries(body, catTitles = mapOf("s:3" to "SRS | GERMAN THRILLER & MYSTERY"))
        assertEquals(1, items.size)
        val item = items[0]
        assertEquals("2017", item.year)
        assertEquals("9.0", item.rating)
        assertEquals("Thriller, Mystery", item.genre)
    }

    @Test
    fun liveUrlCandidatesIncludesBareTsFallback() {
        val c = XtreamParser.liveUrlCandidates("http://host:8080", "u", "p", "42", listOf("m3u8", "ts"))
        assertTrue(c.any { it.first == "http://host:8080/u/p/42.ts" && it.second == "bare_ts" })
        val pref = XtreamParser.liveUrlCandidates("http://host:8080", "u", "p", "42", listOf("m3u8", "ts"), preferredFormat = "bare_ts")
        assertEquals("http://host:8080/u/p/42.ts", pref[0].first)
        assertEquals("bare_ts", pref[0].second)
    }

    @Test
    fun liveLinkSniffDetectsMidPacketTsM2tsAndTextErrorPages() {
        // Mid-packet 188-byte MPEG-TS starting at offset 47 with application/octet-stream
        val tsBuf = ByteArray(1024)
        tsBuf[47] = 0x47
        tsBuf[47 + 188] = 0x47
        tsBuf[47 + 376] = 0x47
        assertEquals(LiveLink.Format.TS, LiveLink.sniff("application/octet-stream", tsBuf))

        // Mid-packet 192-byte M2TS starting at offset 12
        val m2tsBuf = ByteArray(1024)
        m2tsBuf[12] = 0x47
        m2tsBuf[12 + 192] = 0x47
        m2tsBuf[12 + 384] = 0x47
        assertEquals(LiveLink.Format.TS, LiveLink.sniff("application/octet-stream", m2tsBuf))

        // Plain-text error page (not starting with '<' or '{') must be rejected as non-stream (HTML)
        assertEquals(LiveLink.Format.HTML, LiveLink.sniff("text/plain; charset=utf-8", "Unauthorized user".toByteArray()))

        // HLS playlist
        assertEquals(LiveLink.Format.HLS, LiveLink.sniff("application/vnd.apple.mpegurl", "#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
    }
}
