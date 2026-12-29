package com.anongram.app.features.chats.media.voice.stt.tinyasr

/** Pinned SHA-256 of the compressed upstream model payloads (HF revision 0b8ad96c026b90e3d47e20fa2b3d7b0c87a68239). */
data class TinyAsrPack(val filename: String, val bytes: Long, val sha256: String, val languageCodes: List<String>) {
    val outputName: String get() = filename.removeSuffix(".gz")
    val url: String get() = "https://github.com/jackson1488/anongram-assets/releases/download/tinyasr-v1/$filename"
}
object TinyAsrCatalog {
    val packs: List<TinyAsrPack> = listOf(
        TinyAsrPack("am.tzf.gz", 36730123L, "51a75b6df8bdc1b1d220015c5a9849499dfe63b8e1c59b7e9d4fa5777f6bb827", listOf("am")),
        TinyAsrPack("ar.tzf.gz", 31288180L, "ab77dcb6a17fd2b4b0d0ecf1534f6b1147ab28dbabcd6e5a4c4340bdd5eeb4e3", listOf("ar","ar-EG","ar-Levantine","ar-Gulf","ar-IQ","ar-MA","ar-DZ","ar-TN","ar-LY","ar-SD","ar-YE","ar-MR")),
        TinyAsrPack("be.tzf.gz", 36771925L, "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744", listOf("be")),
        TinyAsrPack("bg-sr-hr-bs-sl-mk.tzf.gz", 36792910L, "5a0818f88129b4ca15a6e5684901329a056661d9b8b8025d69ac8bb242d9d189", listOf("bg","sr","sr_latn","hr","bs","sl","mk")),
        TinyAsrPack("bn.tzf.gz", 35834382L, "acf676cdf33b97072f83224a5af7af105f1a4d86d7e448b6a4afc5d387cba791", listOf("bn")),
        TinyAsrPack("el.tzf.gz", 35845004L, "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361", listOf("el")),
        TinyAsrPack("en-es-it-pt.tzf.gz", 32201841L, "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20", listOf("es","it","pt")),
        TinyAsrPack("en-fa.tzf.gz", 30111631L, "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411", listOf("en","fa")),
        TinyAsrPack("en-km.tzf.gz", 30127841L, "3c967ecf85208ef859f8610084df306b844f01a82f072aeda1413f960774d590", listOf("km")),
        TinyAsrPack("en-ru-uk.tzf.gz", 33400935L, "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53", listOf("en","ru","uk")),
        TinyAsrPack("fa.tzf.gz", 35815690L, "88dce8f9af55e337f325834222808017fe5764a35e5a8ac52375b4779808e71f", listOf("fa")),
        TinyAsrPack("fr-de.tzf.gz", 32274593L, "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226", listOf("fr","de")),
        TinyAsrPack("gu-bn-pa-si-or-as.tzf.gz", 38290793L, "5199fb8981ed019731d7baa1b078043607814b9c10ee76f0ef741a4583d9c83d", listOf("gu","bn","pa","si","or","as")),
        TinyAsrPack("he.tzf.gz", 37799563L, "dcda824d137c690816796803af6dfccaab82beb3a1d9387e446803b12aa2d365", listOf("he")),
        TinyAsrPack("hi-mr-ur.tzf.gz", 31845582L, "e3e961db0dfb0fc7508b70015280a1e7aae97d5a458840ca08b7d475e59a94ed", listOf("hi","hi-Deva","mr","mr-Deva","ur")),
        TinyAsrPack("hu-fi-et.tzf.gz", 37774766L, "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353", listOf("hu","fi","et")),
        TinyAsrPack("id-ms.tzf.gz", 31307736L, "5f4dc3a9a59b4ffbac3dfcef3cbd487c1859cb3967f38c1400e7a85230ae7eac", listOf("id","ms")),
        TinyAsrPack("ja.tzf.gz", 38764152L, "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7", listOf("ja","ja-Hira","ja-Kana")),
        TinyAsrPack("ka-hy.tzf.gz", 36813389L, "28977ea8f4dae34968e1bc8f717dc8c34773fdbad97e5991c4fa369e22e5d73b", listOf("ka","hy")),
        TinyAsrPack("kk-ky.tzf.gz", 37766858L, "9af0bc3bb49824d7c5e02a9f81118b19d5d8984af75479a8ab18e8e0ccc7bd12", listOf("kk","ky")),
        TinyAsrPack("ko.tzf.gz", 37771646L, "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0", listOf("ko")),
        TinyAsrPack("ku.tzf.gz", 36787158L, "142e1985f19571e75761fecd7d40d27d67f6c21090e4245cdebbb28205b08ae8", listOf("ku-Kurmanji","ku-Sorani")),
        TinyAsrPack("lt-lv.tzf.gz", 36807639L, "908d833e27a77289c20ff114b9567e45836d33eb7b79af037df649906b7d6991", listOf("lt","lv")),
        TinyAsrPack("mn.tzf.gz", 36715471L, "4ad0c074a4996f2e7de27a96504b5967fb53dc218b1c701c7c7b34d87f50f295", listOf("mn")),
        TinyAsrPack("my.tzf.gz", 35838550L, "d0deec7b8c745e5f66424c3b98e745d300b0c5f881372a040216dfcbdffda7ce", listOf("my")),
        TinyAsrPack("nl-sv-no-da-is-af.tzf.gz", 38278216L, "f3953e13b986071c11fc333ae6d9ca973fc0a67e9364fb5203e4ac7082e8d234", listOf("nl","sv","no-Bokmål","no-Nynorsk","da","is","af")),
        TinyAsrPack("pl-cs-sk.tzf.gz", 31813763L, "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd", listOf("pl","cs","sk")),
        TinyAsrPack("ro-sq.tzf.gz", 36809390L, "3ded1e7a2330cf38ebabbf1521d90f91ab6f3c32fbf01be009910fc190546d91", listOf("ro","sq")),
        TinyAsrPack("silero_vad.onnx.gz", 1936861L, "4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13", listOf()),
        TinyAsrPack("ta-te-kn-ml.tzf.gz", 38749394L, "650a602c38c3472f0edc7aed79419fa059dc1b8887dc2e49e2333503add04853", listOf("ta","te","kn","ml")),
        TinyAsrPack("tg.tzf.gz", 36742394L, "362f72d70df36b7c7dfeb78b440165d2c3035468dcb39eed0997aa371ebe2f69", listOf("tg")),
        TinyAsrPack("th-lo.tzf.gz", 36804870L, "0293cfe94a3a344c308365e348570427d6436f7bcc737da961d69eedc4c2b7d8", listOf("th","lo")),
        TinyAsrPack("tinylid.bin.gz", 3877996L, "40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876", listOf()),
        TinyAsrPack("tinypar.tpar.gz", 714826L, "cc84c450dd4e4fd84932e09f1e4154cced22ce2026a2e949d26ceeca072a4d50", listOf()),
        TinyAsrPack("tk.tzf.gz", 36778359L, "17c8a03f92f6a80f3d20536fea81b685b8fe801f7b2226c767cf0f27fb27c967", listOf("tk")),
        TinyAsrPack("tr-az.tzf.gz", 31313496L, "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78", listOf("tr","az")),
        TinyAsrPack("tt-ba.tzf.gz", 37754681L, "3417ec872ce7cd9fff0935534a01d788d05b66d5c3e1b6c84f2b46d020442052", listOf("tt","ba")),
        TinyAsrPack("uz.tzf.gz", 34192838L, "28593eb4d94907077162a508c3953913e25ee1ae7e1c49888812e86e4a955546", listOf("uz-Latn","uz-Latin-Russian","uz-Cyrl")),
        TinyAsrPack("vi.tzf.gz", 36794068L, "57435cb0ccc03aabd571b15fe550dcb5474f7abc75d4e7f541aaa7d5cf6d25fe", listOf("vi")),
        TinyAsrPack("yue.tzf.gz", 39728127L, "8e7cce5aed5c546930259bb7f0eb5073b72194c2a403775b5b30e00c32fec29e", listOf("yue")),
        TinyAsrPack("zh.tzf.gz", 37248428L, "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59", listOf("zh-Hans","zh-Hant")),
    )
    val primary = packs.filter { it.languageCodes.isNotEmpty() && it.filename != "en-fa.tzf.gz" && it.filename != "bn.tzf.gz" }
    val languageCodes = primary.flatMap { it.languageCodes }.distinct()
    fun packFor(language: String): TinyAsrPack? =
        primary.firstOrNull { language in it.languageCodes }
    val vad = packs.first { it.filename == "silero_vad.onnx.gz" }
    val lid = packs.first { it.filename == "tinylid.bin.gz" }
    val para = packs.first { it.filename == "tinypar.tpar.gz" }
}
