package com.lucasdss.ftpmusic.app.di

import com.lucasdss.ftpmusic.app.data.repository.ShareRepository
import com.lucasdss.ftpmusic.app.data.repository.TrackSharer
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class ShareModule {
    @Binds
    @Singleton
    abstract fun bindTrackSharer(impl: ShareRepository): TrackSharer
}
