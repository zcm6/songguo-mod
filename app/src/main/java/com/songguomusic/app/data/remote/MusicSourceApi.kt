package com.songguomusic.app.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.JsonObject
import retrofit2.http.Field
import retrofit2.http.FormUrlEncoded
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query

/**
 * 在线音源抽象接口。
 *
 * 包含匿名搜索/歌词/播放，以及第二阶段二维码登录和账号歌单读取。
 * 未来接入更多音源（QQ 音乐 / 酷狗等）时，只需新增实现类并在
 * [com.songguomusic.app.di.AppModule] 中替换绑定即可。
 */
interface MusicSourceApi {

    /** 按关键词搜索歌曲 */
    @GET("api/search/get/web")
    suspend fun search(
        @Query("s") keyword: String,
        @Query("type") type: Int = 1,
        @Query("limit") limit: Int = 20,
        @Query("offset") offset: Int = 0,
    ): JsonObject

    /** 匿名获取标准音质播放地址；仅返回平台允许匿名播放/试听的内容。 */
    @FormUrlEncoded
    @POST("api/song/enhance/player/url/v1")
    suspend fun playbackUrl(
        @Field("ids") ids: String,
        @Field("level") level: String = "standard",
        @Field("encodeType") encodeType: String = "aac",
        @Field("immerseType") immerseType: String? = null,
        @Header("Cookie") cookie: String? = null,
    ): NeteasePlaybackResponse

    /** 旧版公开歌词兼容入口，按同一歌曲 ID 取平台原始 LRC 和译文。 */
    @GET("api/song/lyric?lv=-1&kv=-1&tv=-1")
    suspend fun lyric(@Query("id") id: Long): NeteaseLyricResponse

    /** Anonymous same-song fallback for the versioned endpoint, including YRC. */
    @GET("api/song/lyric/v1?cp=false&lv=0&tv=0&rv=0&kv=0&yv=0&ytv=0&yrv=0")
    suspend fun lyricV1(@Query("id") id: Long): NeteaseLyricResponse

    @GET("api/nuser/account/get")
    suspend fun account(
        @Header("Cookie") cookie: String,
        @Query("timestamp") timestamp: Long = System.currentTimeMillis(),
    ): NeteaseAccountResponse

    @GET("api/user/playlist")
    suspend fun userPlaylists(
        @Query("uid") uid: Long,
        @Query("limit") limit: Int = 100,
        @Query("offset") offset: Int = 0,
        @Header("Cookie") cookie: String,
    ): NeteaseUserPlaylistsResponse

    @GET("api/v6/playlist/detail")
    suspend fun playlistDetail(
        @Query("id") id: Long,
        @Query("n") count: Int = 100000,
        @Query("s") subscribers: Int = 0,
        @Header("Cookie") cookie: String,
    ): NeteasePlaylistDetailResponse

    @GET("api/v3/song/detail")
    suspend fun songDetails(
        @Query("c") idsJson: String,
        @Header("Cookie") cookie: String? = null,
    ): NeteaseSongDetailResponse

    /** Per-song file catalog, including special formats omitted by /api/v3/song/detail. */
    @GET("api/song/music/detail/get")
    suspend fun songQualityCatalog(
        @Query("songId") songId: Long,
        @Header("Cookie") cookie: String? = null,
    ): NeteaseQualityCatalogResponse

    @FormUrlEncoded
    @POST("api/v3/discovery/recommend/songs")
    suspend fun dailyRecommendedSongs(
        @Field("timestamp") timestamp: Long = System.currentTimeMillis(),
        @Header("Cookie") cookie: String,
    ): NeteaseDailySongsResponse

    @FormUrlEncoded
    @POST("api/v1/discovery/recommend/resource")
    suspend fun dailyRecommendedPlaylists(
        @Field("timestamp") timestamp: Long = System.currentTimeMillis(),
        @Header("Cookie") cookie: String,
    ): NeteaseDailyPlaylistsResponse

    @GET("api/song/like/get")
    suspend fun likedSongs(
        @Query("uid") uid: Long,
        @Header("Cookie") cookie: String,
        @Query("timestamp") timestamp: Long = System.currentTimeMillis(),
    ): NeteaseLikedSongsResponse

}

@Serializable
data class NeteaseSong(
    val id: Long = 0,
    val name: String = "",
    val artists: List<NeteaseArtist> = emptyList(),
    val album: NeteaseAlbum = NeteaseAlbum(),
    val duration: Long = 0,
    val fee: Int = 0,
) {
    val artistNames: String
        get() = artists.joinToString("/") { it.name }
}

@Serializable
data class NeteaseArtist(
    val name: String = "",
    val id: Long = 0,
    val picUrl: String = "",
    val img1v1Url: String = "",
    val alias: List<String> = emptyList(),
)

@Serializable
data class NeteaseAlbum(
    val id: Long = 0,
    val name: String = "",
    val picUrl: String = "",
)

@Serializable
data class NeteasePlaybackResponse(
    val data: List<NeteasePlaybackData> = emptyList(),
    val code: Int = 0,
)

@Serializable
data class NeteaseQualityCatalogResponse(
    val code: Int = 0,
    val data: JsonObject? = null,
)

@Serializable
data class NeteasePlaybackData(
    val id: Long = 0,
    val url: String? = null,
    val br: Long = 0,
    val size: Long = 0,
    val code: Int = 0,
    val expi: Int = 0,
    val type: String? = null,
    val fee: Int = 0,
    val level: String? = null,
    val time: Long = 0,
    val message: String? = null,
    val freeTrialInfo: NeteaseFreeTrialInfo? = null,
)

@Serializable
data class NeteaseFreeTrialInfo(
    val start: Long = 0,
    val end: Long = 0,
    @SerialName("fragmentType") val fragmentType: Int = 0,
)

@Serializable
data class NeteaseLyricResponse(
    val lrc: NeteaseLrc? = null,
    val tlyric: NeteaseLrc? = null,
    val yrc: NeteaseLrc? = null,
    val ytlrc: NeteaseLrc? = null,
    val romalrc: NeteaseLrc? = null,
)

@Serializable
data class NeteaseLrc(
    val version: Int = 0,
    val lyric: String? = null,
)

@Serializable
data class NeteaseQrKeyResponse(
    val code: Int = 0,
    val unikey: String = "",
)

@Serializable
data class NeteaseQrCheckResponse(
    val code: Int = 0,
    val message: String = "",
    val cookie: String = "",
    val nickname: String = "",
    val avatarUrl: String = "",
    val profile: NeteaseProfile? = null,
    val account: NeteaseAccount? = null,
)

@Serializable
data class NeteaseAccountResponse(
    val code: Int = 0,
    val profile: NeteaseProfile? = null,
    val account: NeteaseAccount? = null,
)

@Serializable
data class NeteaseProfile(
    val userId: Long = 0,
    val nickname: String = "",
    val avatarUrl: String = "",
    val signature: String = "",
)

@Serializable
data class NeteaseAccount(
    val id: Long = 0,
    val userName: String = "",
    val vipType: Int = 0,
)

/**
 * Account membership returned by `/api/music-vip-membership/client/vip/info`.
 *
 * `account.vipType` only describes the legacy/general VIP state and cannot reliably distinguish
 * Black Vinyl VIP from SVIP. The current SVIP product is exposed separately as `data.redplus`.
 */
@Serializable
data class NeteaseVipInfoResponse(
    val code: Int = 0,
    val data: NeteaseVipInfoData? = null,
)

@Serializable
data class NeteaseVipInfoData(
    val now: Long = 0,
    val redplus: NeteaseVipProduct? = null,
)

@Serializable
data class NeteaseVipProduct(
    val vipCode: Int = 0,
    val expireTime: Long = 0,
)

/** Returns null when the response cannot authoritatively describe the account's SVIP state. */
internal fun NeteaseVipInfoResponse.svipActiveOrNull(
    fallbackNow: Long = System.currentTimeMillis(),
): Boolean? {
    if (code != 200) return null
    val payload = data ?: return null
    val nowMs = payload.now.takeIf { it > 0L } ?: fallbackNow
    val product = payload.redplus ?: return false
    return product.vipCode > 0 && product.expireTime > nowMs
}

@Serializable
data class NeteaseUserPlaylistsResponse(
    val code: Int = 0,
    val more: Boolean = false,
    val playlist: List<NeteasePlaylist> = emptyList(),
)

@Serializable
data class NeteasePlaylist(
    val id: Long = 0,
    val name: String = "",
    val coverImgUrl: String = "",
    val trackCount: Int = 0,
    val playCount: Long = 0,
    val subscribed: Boolean = false,
    val creator: NeteasePlaylistCreator? = null,
    val trackIds: List<NeteaseTrackId> = emptyList(),
    val tracks: List<NeteaseTrack> = emptyList(),
)

@Serializable
data class NeteasePlaylistCreator(
    val userId: Long = 0,
    val nickname: String = "",
)

@Serializable
data class NeteaseTrackId(val id: Long = 0)

@Serializable
data class NeteasePlaylistDetailResponse(
    val code: Int = 0,
    val playlist: NeteasePlaylist? = null,
    val privileges: List<NeteasePrivilege> = emptyList(),
)

@Serializable
data class NeteaseSongDetailResponse(
    val code: Int = 0,
    val songs: List<NeteaseTrack> = emptyList(),
    val privileges: List<NeteasePrivilege> = emptyList(),
)

@Serializable
data class NeteaseDailySongsResponse(
    val code: Int = 0,
    val data: NeteaseDailySongsData? = null,
    val message: String = "",
)

@Serializable
data class NeteaseDailySongsData(
    val dailySongs: List<NeteaseTrack> = emptyList(),
)

@Serializable
data class NeteaseDailyPlaylistsResponse(
    val code: Int = 0,
    val recommend: List<NeteaseRecommendedPlaylist> = emptyList(),
    val message: String = "",
)

@Serializable
data class NeteaseRecommendedPlaylist(
    val id: Long = 0,
    val name: String = "",
    val picUrl: String = "",
    val trackCount: Int = 0,
    val playcount: Long = 0,
    val creator: NeteasePlaylistCreator? = null,
)

@Serializable
data class NeteaseLikedSongsResponse(
    val code: Int = 0,
    val ids: List<Long> = emptyList(),
)

@Serializable
data class NeteaseMutationResponse(
    val code: Int = 0,
    val message: String = "",
    val msg: String = "",
)

@Serializable
data class NeteaseTrack(
    val id: Long = 0,
    val name: String = "",
    val ar: List<NeteaseArtist> = emptyList(),
    val al: NeteaseAlbum = NeteaseAlbum(),
    val dt: Long = 0,
    val fee: Int = 0,
    val l: NeteaseAudioFile? = null,
    val m: NeteaseAudioFile? = null,
    val h: NeteaseAudioFile? = null,
    val sq: NeteaseAudioFile? = null,
    val hr: NeteaseAudioFile? = null,
    val privilege: NeteasePrivilege? = null,
)

@Serializable
data class NeteaseAudioFile(
    val br: Long = 0,
    val size: Long = 0,
)

@Serializable
data class NeteasePrivilege(
    val id: Long = 0,
    val fee: Int = 0,
    val pl: Long = 0,
    val fl: Long = 0,
    val maxbr: Long = 0,
    @SerialName("playMaxbr") val playMaxBr: Long = 0,
    val maxBrLevel: String = "",
    val playMaxBrLevel: String = "",
    val plLevel: String = "",
)
