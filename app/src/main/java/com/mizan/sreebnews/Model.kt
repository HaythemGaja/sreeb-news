package com.mizan.sreebnews

enum class Level { LOCAL, NATIONAL, WORLD }

data class Source(
    val id: String,
    val name: String,
    val channelId: String,
    val language: String, // en | ar | de | fr | tr | hi | ur
    val country: String,  // ISO code of the source's home country
    val level: Level,
    val region: String = "", // state/city for LOCAL sources
    val topics: List<String> = emptyList(),
)

data class Country(
    val code: String, val nameEn: String, val nameAr: String, val flag: String,
    val primaryLang: String, val googleHl: String, val googleCeidLang: String,
)

object Countries {
    val all = listOf(
        Country("US", "United States", "أمريكا", "🇺🇸", "en", "en-US", "en"),
        Country("LY", "Libya", "ليبيا", "🇱🇾", "ar", "ar", "ar"),
        Country("EG", "Egypt", "مصر", "🇪🇬", "ar", "ar-EG", "ar"),
        Country("SA", "Saudi Arabia", "السعودية", "🇸🇦", "ar", "ar-SA", "ar"),
        Country("AE", "UAE", "الإمارات", "🇦🇪", "ar", "ar-AE", "ar"),
        Country("QA", "Qatar", "قطر", "🇶🇦", "ar", "ar-QA", "ar"),
        Country("GB", "United Kingdom", "بريطانيا", "🇬🇧", "en", "en-GB", "en"),
        Country("CA", "Canada", "كندا", "🇨🇦", "en", "en-CA", "en"),
        Country("DE", "Germany", "ألمانيا", "🇩🇪", "de", "de", "de"),
        Country("FR", "France", "فرنسا", "🇫🇷", "fr", "fr", "fr"),
        Country("TR", "Turkey", "تركيا", "🇹🇷", "tr", "tr", "tr"),
        Country("IN", "India", "الهند", "🇮🇳", "en", "en-IN", "en"),
        Country("PK", "Pakistan", "باكستان", "🇵🇰", "ur", "en-PK", "en"),
    )
    fun byCode(code: String): Country =
        all.firstOrNull { it.code == code.uppercase() } ?: all[0]
    fun isKnown(code: String) = all.any { it.code == code.uppercase() }
}

val LanguageNames = mapOf(
    "en" to "English", "ar" to "العربية Arabic", "de" to "Deutsch",
    "fr" to "Français", "tr" to "Türkçe", "hi" to "हिन्दी Hindi", "ur" to "اردو Urdu",
)

/** Official YouTube channels only. Every channelId verified by fetching its
 *  public feed and matching the author name (v1.0 set 2026-12-17; v1.1
 *  country/local additions also 2026-12-17, UULF form checked, zero-entry
 *  feeds dropped). */
object Catalog {
    val sources = listOf(
        // Local Indiana (US)
        Source("wthr", "WTHR Indianapolis", "UCSFLs1nwzqSC3Tq6cXhJkLg", "en", "US", Level.LOCAL, "Indiana", listOf("local", "weather")),
        Source("wrtv", "WRTV Indianapolis", "UC5CbqugkJZVLeqr6F6GFrrA", "en", "US", Level.LOCAL, "Indiana", listOf("local")),
        Source("fox59", "FOX59 News", "UCktceZtn0Kxd53qjjM2KzqA", "en", "US", Level.LOCAL, "Indiana", listOf("local")),
        Source("wish", "WISH-TV", "UCKe4Fry0MyvT_SRrmn0_MiQ", "en", "US", Level.LOCAL, "Indiana", listOf("local")),
        // US national (v1.0)
        Source("abc", "ABC News", "UCBi2mrWuNuyYy4gbM6fU18Q", "en", "US", Level.NATIONAL, "", listOf("national", "world")),
        Source("cbs", "CBS News", "UC8p1vwvWtl6T73JiExfWs1g", "en", "US", Level.NATIONAL, "", listOf("national", "world")),
        Source("nbc", "NBC News", "UCeY0bbntWzzVIaj2z3QigXg", "en", "US", Level.NATIONAL, "", listOf("national", "world")),
        Source("ap", "Associated Press", "UC52X5wxOL_s5yw0dQk7NtgA", "en", "US", Level.NATIONAL, "", listOf("national", "world")),
        Source("reuters", "Reuters", "UChqUTb7kYRX8-EiaN3XFrSQ", "en", "US", Level.NATIONAL, "", listOf("world", "business")),
        Source("bloomberg", "Bloomberg Television", "UCIALMKvObZNtJ6AmdCLP7Lg", "en", "US", Level.NATIONAL, "", listOf("business")),
        Source("scripps", "Scripps News", "UCTln5ss6h6L_xNfMeujfPbg", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("livenow", "LiveNOW from FOX", "UCyEUZXhmHr2rXGVHqX4gt7g", "en", "US", Level.NATIONAL, "", listOf("national")),
        // Libya national (v1.0)
        Source("ahrar", "ليبيا الأحرار", "UCVSdMOzC-V1baALMe5HaKiQ", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("alwasat", "بوابة الوسط", "UCpkgTuHMutI-6TeIeBoHFvw", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("tv218", "218TV", "UCJaQYZQ8X3wOWtNDT6Wn3Rg", "ar", "LY", Level.NATIONAL, "", listOf("national", "entertainment")),
        // World English
        Source("bbc", "BBC News", "UC16niRr50-MSBwiO3YDb3RA", "en", "GB", Level.WORLD, "", listOf("world")),
        Source("aje", "Al Jazeera English", "UCNye-wNBqNL5ZzHSJj3l8Bg", "en", "QA", Level.WORLD, "", listOf("world")),
        Source("dw", "DW News", "UCknLrEdhRCp1aegoMqRaCZg", "en", "DE", Level.WORLD, "", listOf("world", "tech")),
        Source("f24en", "FRANCE 24 English", "UCQfwfsi5VrQ8yKZ-UWmAEFg", "en", "FR", Level.WORLD, "", listOf("world")),
        Source("euronews", "Euronews", "UCSrZ3UV4jOidv8ppoVuvW9Q", "en", "BE", Level.WORLD, "", listOf("world")),
        Source("sky", "Sky News", "UCoMdktPbSTixAyNGwb-UYkQ", "en", "GB", Level.WORLD, "", listOf("world")),
        Source("trt", "TRT World", "UC7fWeaHhqgM4Ry-RMpM2YYw", "en", "TR", Level.WORLD, "", listOf("world")),
        // World Arabic
        Source("aja", "الجزيرة", "UCfiwzLy-8yKzIbsmZTzxDgw", "ar", "QA", Level.WORLD, "", listOf("world")),
        Source("skyar", "سكاي نيوز عربية", "UCIJXOvggjKtCagMfxvcCzAA", "ar", "AE", Level.WORLD, "", listOf("world", "business")),
        Source("f24ar", "فرانس 24", "UCdTyuXgmJkG_O8_75eqej-w", "ar", "FR", Level.WORLD, "", listOf("world")),
        Source("dwar", "DW عربية", "UC30ditU5JI16o5NbFsHde_Q", "ar", "DE", Level.WORLD, "", listOf("world", "tech")),
        Source("arabiya", "العربية", "UCahpxixMCwoANAftn6IxkTg", "ar", "SA", Level.WORLD, "", listOf("world", "business")),
        // v1.1 country local + national additions (verified 2026-12-17)
        Source("pix11", "PIX11 News", "UCnWi59TPymx0_qt7PX3VeNA", "en", "US", Level.LOCAL, "New York", listOf("local")),
        Source("abc7ny", "ABC7 New York", "UCrlIS7z20CnVaCrMvdkig_g", "en", "US", Level.LOCAL, "New York", listOf("local")),
        Source("abc7la", "ABC7 Los Angeles", "UCVxBA3Cbu3pm8w8gEIoMEog", "en", "US", Level.LOCAL, "California", listOf("local")),
        Source("khou", "KHOU 11 Houston", "UCXwRxm0zS0jBNTMOVI6xZJw", "en", "US", Level.LOCAL, "Texas", listOf("local")),
        Source("wsvn", "WSVN Miami", "UC0IyiKpx7Oirfbqelu3WFJA", "en", "US", Level.LOCAL, "Florida", listOf("local")),
        Source("wsb", "WSB-TV Atlanta", "UCPsSnSR7ymSE8on3wafNbqg", "en", "US", Level.LOCAL, "Georgia", listOf("local")),
        Source("king5", "KING 5 Seattle", "UCp1KrVaZDZ7BOI_QBuTWWmg", "en", "US", Level.LOCAL, "Washington", listOf("local")),
        Source("azfamily", "Arizona's Family Phoenix", "UCIrgpHvUm1FMtv-C1xwkJtw", "en", "US", Level.LOCAL, "Arizona", listOf("local")),
        Source("wcvb", "WCVB Boston", "UC72UssJ1DNQcakZXm-B2-zw", "en", "US", Level.LOCAL, "Massachusetts", listOf("local")),
        Source("wgn", "WGN News Chicago", "UCDrLGkZTcNCshOLiKi5NtEw", "en", "US", Level.LOCAL, "Illinois", listOf("local")),
        Source("ktla", "KTLA 5 Los Angeles", "UCinjnmQEwCddOudyCC1v7qA", "en", "US", Level.LOCAL, "California", listOf("local")),
        Source("wfaa", "WFAA Dallas", "UCBu0KdNokE4MqdkacvH37_A", "en", "US", Level.LOCAL, "Texas", listOf("local")),
        Source("9news", "9NEWS Denver", "UC72nbKQLSDyiSARhg0Ywj4w", "en", "US", Level.LOCAL, "Colorado", listOf("local")),
        Source("abc7chi", "ABC7 Chicago", "UC_vFLohxs5PkAxlk7Y6jEtw", "en", "US", Level.LOCAL, "Illinois", listOf("local")),
        Source("pbs", "PBS NewsHour", "UC6ZFN9Tx6xh-skXCuRHCDpQ", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("npr", "NPR", "UCJnS2EsPfv46u1JR8cnD0NA", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("foxnews", "Fox News", "UCXIJgqnII2ZOINSWNOGFThA", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("newsnation", "NewsNation", "UCCjG8NtOig0USdrT5D1FpxQ", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("cspan", "C-SPAN", "UCb--64Gl51jIEVE-GLDAVTg", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("msnbc", "MS NOW (MSNBC)", "UCaXkIU1QidjPwiAYu6GcHjg", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("cnn", "CNN", "UCupvZG-5ko_eiXAupbDfxWw", "en", "US", Level.NATIONAL, "", listOf("national")),
        Source("libya24", "ليبيا 24", "UCStaAwagl_niLP3W7MMta8A", "ar", "LY", Level.NATIONAL, "", listOf("national")),
        // v1.30 Libya additions (Haythem's list 2026-12-19; every @handle
        // resolved to channelId + public feed checked, no API key).
        // Skipped: @218tvNet (already tv218), @LibyaAlAhrartv (resolves to
        // a stale 2-video "Shoof" channel, not the active ليبيا الأحرار
        // already in catalog as ahrar), @tanasuhtvlive2457 + @LibyaTVchannel
        // (feed has 0 entries, UULF 404 — dead).
        Source("almasar", "تلفزيون المسار Al-Masar TV", "UCYUd-dJzFiS3-QR7VRphagQ", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("salamly", "Salam Network سلام", "UCpAMBOuGfAbQpX2zzbi2f4Q", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("wasat", "Wasat TV قناة الوسط", "UCTjGk6smzE1z4P_nI8dUqJw", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("alhadath", "قناة ليبيا الحدث Libya Alhadath", "UCm0dWiQIYWpWu13Q2qrQQzw", "ar", "LY", Level.NATIONAL, "", listOf("national", "world")),
        Source("mostakbal", "ليبيا المستقبل Libya Al-Mustaqbal", "UCb1PxrraQSKx78fjZ6JdTAQ", "ar", "LY", Level.NATIONAL, "", listOf("national")),
        Source("tanasuh", "مؤسسة التناصح Tanasuh", "UCiMemo8nv212HYqeLt0VHZg", "ar", "LY", Level.NATIONAL, "", listOf("national", "culture")),
        Source("libyachannel", "قناة ليبيا الفضائية Libya Channel", "UC6eYeL7ZydL5vhHnSndKCwA", "ar", "LY", Level.NATIONAL, "", listOf("national")),
        Source("kinggta", "King GTA بلعيد سليطاني", "UCntBmqs6JrRFn9lFWhKA5jg", "ar", "LY", Level.NATIONAL, "", listOf("culture")),
        Source("omarattar", "OMAR ATTAR 55", "UCLn-kfZDRKYGvMGDfNqICbQ", "ar", "LY", Level.NATIONAL, "", listOf("culture")),
        Source("rahalista", "رحاليستا Rahalista", "UC44hIHGE2aJmlnBj8WdtTww", "ar", "LY", Level.NATIONAL, "", listOf("culture")),
        Source("waseem", "وسيم النقريش", "UCFTyfAdGZ1OgtHKoBp9vLDQ", "ar", "LY", Level.NATIONAL, "", listOf("culture")),
        Source("nourmath", "أستاذ الرياضيات نور الوداوي", "UCWweU6L3CkX7u38wa5tZCSg", "ar", "LY", Level.NATIONAL, "", listOf("science")),
        Source("elsenussi", "Ahmed Elsenussi", "UCct_c4OcFIOKZgPw6BVppbA", "ar", "LY", Level.NATIONAL, "", listOf("tech", "science")),
        Source("gaddtech", "Gaddafi Tech", "UCL0ZR-5_I0hDObsZ22_5bEg", "ar", "LY", Level.NATIONAL, "", listOf("tech")),
        Source("zaink", "قناة زين خير الله الرسمية", "UCQKqsmz6fY_4l5ilNpJ5iSw", "ar", "LY", Level.NATIONAL, "", listOf("culture")),
        Source("extraeg", "Extra News", "UCGyS7uRX_tmdfAgf-4tsUlg", "ar", "EG", Level.NATIONAL, "", listOf("national")),
        Source("cbceg", "CBC Egypt", "UCB6sc84dcg6VQGB_d89sx2g", "ar", "EG", Level.NATIONAL, "", listOf("national")),
        Source("sada", "صدى البلد", "UCJWuV-EkLmRrGZ4afwUBenw", "ar", "EG", Level.NATIONAL, "", listOf("national")),
        Source("oneeg", "ON", "UCpuCos88YFmYxjHamHhEJhA", "ar", "EG", Level.NATIONAL, "", listOf("national")),
        Source("ekhbariya", "الإخبارية", "UCV01ajGl6nt09h40iDoHDNg", "ar", "SA", Level.NATIONAL, "", listOf("national")),
        Source("mbc", "MBC", "UCPvObfhnwu_QNi6mc4z5UPQ", "ar", "SA", Level.NATIONAL, "", listOf("national")),
        Source("sauditv", "القناة السعودية", "UC2mWeEHv9IY6i74okFMkGPw", "ar", "SA", Level.NATIONAL, "", listOf("national")),
        Source("dubaitv", "Dubai One دبي وان", "UCSxgAuvlTk5Ts2_Co4tmoyQ", "ar", "AE", Level.NATIONAL, "", listOf("national")),
        Source("sharjah", "Sharjah Media الشارقة", "UCLRx77k9ibbtYmAiLw_SOxw", "ar", "AE", Level.NATIONAL, "", listOf("national")),
        Source("abudhabi", "أبوظبي", "UCZ33NIO6rgl291T88-9jreQ", "ar", "AE", Level.NATIONAL, "", listOf("national")),
        Source("qatartv", "تلفزيون قطر", "UC2EJXBsWR_5BTCy6R4kIO3A", "ar", "QA", Level.NATIONAL, "", listOf("national")),
        Source("bein", "beIN SPORTS", "UCJUCcJUeh0Cz2xyKwkw5Q1w", "ar", "QA", Level.NATIONAL, "", listOf("national")),
        Source("ajmubasher", "الجزيرة مباشر", "UCCv1Pd24oPErw5S7zJWltnQ", "ar", "QA", Level.NATIONAL, "", listOf("national")),
        Source("itv", "ITV News", "UCFQgi22Ht00CpaOQLtvZx2A", "en", "GB", Level.NATIONAL, "", listOf("national")),
        Source("c4news", "Channel 4 News", "UCTrQ7HXWRRxr7OsOtodr2_w", "en", "GB", Level.NATIONAL, "", listOf("national")),
        Source("guardian", "The Guardian", "UCIRYBXDze5krPDzAEOxFGVA", "en", "GB", Level.NATIONAL, "", listOf("national")),
        Source("gbnews", "GB News", "UC0vn8ISa4LKMunLbzaXLnOQ", "en", "GB", Level.NATIONAL, "", listOf("national")),
        Source("citynews", "CityNews Toronto", "UCVKAcQQCO8vv87Gk62SutAg", "en", "CA", Level.LOCAL, "Toronto", listOf("local")),
        Source("cbcnews", "CBC News", "UCuFFtHWoLl5fauMMD5Ww2jA", "en", "CA", Level.NATIONAL, "", listOf("national")),
        Source("ctv", "CTV News", "UCi7Zk9baY1tvdlgxIML8MXg", "en", "CA", Level.NATIONAL, "", listOf("national")),
        Source("globalca", "Global News", "UChLtXXpo4Ge1ReTEboVvTDg", "en", "CA", Level.NATIONAL, "", listOf("national")),
        Source("tagesschau", "tagesschau", "UC5NOEUbkLheQcaaRldYW5GA", "de", "DE", Level.NATIONAL, "", listOf("national")),
        Source("zdfheute", "ZDFheute", "UCeqKIgPQfNInOswGRWt48kQ", "de", "DE", Level.NATIONAL, "", listOf("national")),
        Source("welt", "WELT", "UCYLksysPyWbObO2GKlqtKpA", "de", "DE", Level.NATIONAL, "", listOf("national")),
        Source("ntvde", "ntv", "UCSeil5V81-mEGB1-VNR7YEA", "de", "DE", Level.NATIONAL, "", listOf("national")),
        Source("franceinfo", "franceinfo", "UCO6K_kkdP-lnSCiO3tPx7WA", "fr", "FR", Level.NATIONAL, "", listOf("national")),
        Source("bfmtv", "BFMTV", "UCXwDLMDV86ldKoFVc_g8P0g", "fr", "FR", Level.NATIONAL, "", listOf("national")),
        Source("lci", "LCI", "UCewhc0fvja891XkpIPGRMxQ", "fr", "FR", Level.NATIONAL, "", listOf("national")),
        Source("trthaber", "TRT Haber", "UCBgTP2LOFVPmq15W-RH-WXA", "tr", "TR", Level.NATIONAL, "", listOf("national")),
        Source("cnnturk", "CNN TÜRK", "UCV6zcRug6Hqp1UX_FdyUeBg", "tr", "TR", Level.NATIONAL, "", listOf("national")),
        Source("ahaber", "A Haber", "UCKQhfw-lzz0uKnE1fY1PsAA", "tr", "TR", Level.NATIONAL, "", listOf("national")),
        Source("haberturk", "Habertürk", "UCn6dNfiRE_Xunu7iMyvD7AA", "tr", "TR", Level.NATIONAL, "", listOf("national")),
        Source("ndtv", "NDTV", "UCZFMm1mMw0F81Z37aaEzTUA", "en", "IN", Level.NATIONAL, "", listOf("national")),
        Source("indiatoday", "India Today", "UCYPvAwZP8pZhSMW8qs7cVCw", "en", "IN", Level.NATIONAL, "", listOf("national")),
        Source("wion", "WION", "UC_gUM8rL-Lrg6O3adPW9K1g", "en", "IN", Level.NATIONAL, "", listOf("national")),
        Source("ddnews", "DD News", "UCKwucPzHZ7zCUIf7If-Wo1g", "hi", "IN", Level.NATIONAL, "", listOf("national")),
        Source("geo", "Geo News", "UC_vt34wimdCzdkrzVejwX9g", "ur", "PK", Level.NATIONAL, "", listOf("national")),
        Source("dunya", "Dunya News", "UCnMBV5Iw4WqKILKue1nP6Hg", "ur", "PK", Level.NATIONAL, "", listOf("national")),
        Source("ary", "ARY News", "UCMmpLL2ucRHAXbNHiCPyIyg", "ur", "PK", Level.NATIONAL, "", listOf("national")),
        Source("samaa", "Samaa TV", "UCJekW1Vj5fCVEGdye_mBN6Q", "ur", "PK", Level.NATIONAL, "", listOf("national")),
    )
    private val byIdMap = sources.associateBy { it.id }
    fun byId(id: String) = byIdMap[id]

    /** v1.30 Libya source ids (upgrade migration enables them for
     *  users whose country/followed places include Libya). */
    val v130Ids = setOf(
        "almasar", "salamly", "wasat", "alhadath", "mostakbal", "tanasuh",
        "libyachannel", "kinggta", "omarattar", "rahalista", "waseem",
        "nourmath", "elsenussi", "gaddtech", "zaink",
    )

    /** Source ids that existed in v1.0 (for upgrade migration). */
    val v10Ids = setOf(
        "wthr", "wrtv", "fox59", "wish", "abc", "cbs", "nbc", "ap", "reuters",
        "bloomberg", "scripps", "livenow", "bbc", "aje", "dw", "f24en",
        "euronews", "sky", "trt", "aja", "skyar", "f24ar", "dwar", "arabiya",
        "ahrar", "alwasat", "tv218",
    )
}

data class Clip(
    val videoId: String,
    val title: String,
    val sourceId: String,
    val sourceName: String,
    val publishedMs: Long,
    val thumb: String,
)

data class Headline(
    val title: String,
    val summary: String,
    val source: String,
    val link: String,
    val publishedMs: Long,
    val thumb: String = "",
)

data class LiveChannel(
    val name: String,
    val logo: String,
    val urls: List<String>,
    val country: String,
    val languages: List<String>,
    val subdivision: String = "",
) {
    val normalizedName = Logic.normalizeLiveName(name)
}

data class UserPrefs(
    var setupDone: Boolean = false,
    // v1.12: Skip setup persists; Finish setup stays on Home.
    var setupSkipped: Boolean = false,
    var city: String = "Bloomington",
    var region: String = "Indiana",
    var country: String = "US",
    var lat: Double = 39.1653,
    var lon: Double = -86.5264,
    var followCountries: MutableSet<String> = mutableSetOf("LY"),
    var languages: MutableSet<String> = mutableSetOf("en", "ar"),
    var topics: MutableSet<String> = mutableSetOf("local", "national", "world"),
    var enabledSources: MutableSet<String> = Catalog.sources.map { it.id }.toMutableSet(),
    var starredSources: MutableSet<String> = mutableSetOf(),
    var hiddenSources: MutableSet<String> = mutableSetOf(),
    var balance: Int = 2, // 0 mostly local .. 4 mostly world
    var scores: MutableMap<String, Double> = mutableMapOf(),
    var watched: MutableSet<String> = mutableSetOf(),
    // v1.3: user-confirmed place is never overwritten by IP re-detect.
    var placeConfirmed: Boolean = false,
    // v1.4: embed variant 0 = A (youtube.com), 1 = B (nocookie).
    // B is the default: on the Onn (2026-12-17) A errored on every clip
    // while B played. A stays selectable in Settings.
    var playerVariant: Int = 1,
    var playerVariantChosen: Boolean = false,
    // v1.3: favorite live channels, by normalized name.
    var favLive: MutableSet<String> = mutableSetOf(),
    // v1.7: continuous newscast category, persisted across launches.
    var category: String = "all",
    // v1.7: watched in watch order (oldest first) for history sorting.
    var watchedClips: MutableMap<String, Clip> = mutableMapOf(),
    var watchedOrder: MutableList<String> = mutableListOf(),
    // Fanous parity: live last category/channel + remembered working stream URL per channel.
    var liveGroup: String = "",
    var liveChannel: String = "",
    var liveUrlMemory: MutableMap<String, String> = mutableMapOf(),
    // v1.11: last played/focused headline per category filter:
    // category -> "headlineKey\tindex".
    var headlinePos: MutableMap<String, String> = mutableMapOf(),
    // Concept 01: persisted playback speed and closed captions preference.
    var playbackSpeed: Float = 1f,
    var ccEnabled: Boolean = false,
    var idleFullscreenSec: Int = 60,
    var defaultQuality: String = "auto",
    var customSources: MutableList<Source> = mutableListOf(),
    var weatherPrimaryF: Boolean = true,
) {
    /** Deep copy mutable collections on Main before background IO save. */
    fun snapshot(): UserPrefs = copy(
        followCountries = followCountries.toMutableSet(),
        languages = languages.toMutableSet(),
        topics = topics.toMutableSet(),
        enabledSources = enabledSources.toMutableSet(),
        starredSources = starredSources.toMutableSet(),
        hiddenSources = hiddenSources.toMutableSet(),
        scores = scores.toMutableMap(),
        watched = watched.toMutableSet(),
        favLive = favLive.toMutableSet(),
        watchedClips = watchedClips.toMutableMap(),
        watchedOrder = watchedOrder.toMutableList(),
        liveUrlMemory = liveUrlMemory.toMutableMap(),
        headlinePos = headlinePos.toMutableMap(),
        customSources = customSources.toMutableList(),
    )
}

object RssFeeds {
    // name, url, language
    val publisher = listOf(
        Triple("BBC", "https://feeds.bbci.co.uk/news/rss.xml", "en"),
        Triple("NPR", "https://feeds.npr.org/1001/rss.xml", "en"),
        Triple("Al Jazeera", "https://www.aljazeera.com/xml/rss/all.xml", "en"),
        Triple("DW", "https://rss.dw.com/rdf/rss-en-top", "en"),
        Triple("France 24", "https://www.france24.com/en/rss", "en"),
    )
}
