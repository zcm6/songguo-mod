package com.songguomusic.app.di

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.songguomusic.app.data.db.AppDatabase
import com.songguomusic.app.data.db.FavoriteDao
import com.songguomusic.app.data.db.PlaylistDao
import com.songguomusic.app.data.db.RecentDao
import com.songguomusic.app.data.listening.ListeningLegacySource
import com.songguomusic.app.data.listening.DataStoreListeningLegacySource
import com.songguomusic.app.data.remote.LrclibApi
import com.songguomusic.app.data.remote.MusicSourceApi
import com.songguomusic.app.player.SpectrumProcessor
import com.songguomusic.app.network.SongHttpClients
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit

@UnstableApi
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    private const val NETEASE_BASE_URL = "https://music.163.com/"

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(clients: SongHttpClients): OkHttpClient = clients.api

    @Provides
    @Singleton
    fun provideMusicSourceApi(clients: SongHttpClients, json: Json): MusicSourceApi =
        Retrofit.Builder()
            .baseUrl(NETEASE_BASE_URL)
            .callFactory { request -> clients.api.newCall(request) }
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(MusicSourceApi::class.java)

    @Provides
    @Singleton
    fun provideLrclibApi(json: Json, clients: SongHttpClients): LrclibApi {
        return Retrofit.Builder()
            .baseUrl("https://lrclib.net/")
            .callFactory { request -> clients.lyrics.newCall(request) }
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(LrclibApi::class.java)
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, AppDatabase.FILE_NAME)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4, AppDatabase.MIGRATION_4_5)
            .build()

    @Provides
    fun provideFavoriteDao(database: AppDatabase): FavoriteDao = database.favoriteDao()

    @Provides
    fun providePlaylistDao(database: AppDatabase): PlaylistDao = database.playlistDao()

    @Provides
    fun provideRecentDao(database: AppDatabase): RecentDao = database.recentDao()

    @Provides
    fun provideListeningLegacySource(source: DataStoreListeningLegacySource): ListeningLegacySource = source

    @Provides
    @Singleton
    fun provideSpectrumProcessor(): SpectrumProcessor = SpectrumProcessor()
}
