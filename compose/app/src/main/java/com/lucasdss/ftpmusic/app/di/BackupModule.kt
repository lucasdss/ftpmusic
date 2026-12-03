package com.lucasdss.ftpmusic.app.di

import com.lucasdss.ftpmusic.app.data.backup.BackupProcessRestarter
import com.lucasdss.ftpmusic.app.data.backup.DefaultBackupProcessRestarter
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class BackupModule {
    @Binds
    @Singleton
    abstract fun bindBackupProcessRestarter(
        impl: DefaultBackupProcessRestarter,
    ): BackupProcessRestarter
}
