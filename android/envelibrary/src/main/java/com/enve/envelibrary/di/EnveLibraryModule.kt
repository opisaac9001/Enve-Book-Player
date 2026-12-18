package com.enve.envelibrary.di

import com.enve.core.data.auth.PasswordLogin
import com.enve.core.data.auth.PasswordLoginKey
import com.enve.core.data.history.EnveHistorySync
import com.enve.core.data.model.BookSource
import com.enve.core.data.provider.ProviderAdapter
import com.enve.core.data.remote.AuthHeaderStrategy
import com.enve.core.data.remote.AuthHeaderStrategyKey
import com.enve.core.data.remote.BearerAuthHeaderStrategy
import com.enve.core.data.remote.TokenRefreshStrategy
import com.enve.core.data.remote.TokenRefreshStrategyKey
import com.enve.core.data.sync.EnveContinueSource
import com.enve.envelibrary.EnveLibraryProviderAdapter
import com.enve.envelibrary.EnveLibrarySession
import com.enve.envelibrary.api.EnveLibraryApi
import com.enve.envelibrary.history.EnveLibraryHistory
import com.enve.envelibrary.sync.EnveLibraryHearth
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoMap
import dagger.multibindings.IntoSet
import retrofit2.Retrofit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class EnveLibraryModule {
    @Binds
    @IntoSet
    abstract fun bindEnveLibraryAdapter(impl: EnveLibraryProviderAdapter): ProviderAdapter

    @Binds
    @IntoMap
    @PasswordLoginKey(BookSource.ENVE_LIBRARY)
    abstract fun bindEnveLibraryPasswordLogin(impl: EnveLibrarySession): PasswordLogin

    @Binds
    @IntoMap
    @AuthHeaderStrategyKey(BookSource.ENVE_LIBRARY)
    abstract fun bindEnveLibraryBearer(impl: BearerAuthHeaderStrategy): AuthHeaderStrategy

    @Binds
    @IntoMap
    @TokenRefreshStrategyKey(BookSource.ENVE_LIBRARY)
    abstract fun bindEnveLibraryTokenRefresh(impl: EnveLibrarySession): TokenRefreshStrategy

    @Binds
    abstract fun bindEnveContinueSource(impl: EnveLibraryHearth): EnveContinueSource

    @Binds
    abstract fun bindEnveHistorySync(impl: EnveLibraryHistory): EnveHistorySync

    companion object {
        @Provides
        @Singleton
        fun provideEnveLibraryApi(retrofit: Retrofit): EnveLibraryApi =
            retrofit.create(EnveLibraryApi::class.java)
    }
}
