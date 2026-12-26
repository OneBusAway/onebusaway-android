/*
 * Copyright (C) 2026 Open Transit Software Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.onebusaway.android.app.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.onebusaway.android.BuildConfig
import org.onebusaway.android.api.contract.BikeWebService
import org.onebusaway.android.api.contract.ObaGeocoderWebService
import org.onebusaway.android.api.contract.OtpWebService
import org.onebusaway.android.api.contract.PushRegistrationWebService
import org.onebusaway.android.api.contract.RegionsWebService
import org.onebusaway.android.api.contract.ReminderWebService
import org.onebusaway.android.api.contract.SurveyWebService
import org.onebusaway.android.api.contract.VehicleSearchWebService
import org.onebusaway.android.api.contract.WeatherWebService
import org.onebusaway.android.api.net.ApiParamsInterceptor
import org.onebusaway.android.api.net.JsonCharsetInterceptor
import org.onebusaway.android.api.net.ObaEndpointResolver
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/**
 * Wires the modernized Retrofit-based OBA REST client. The OBA host is region-dependent, so
 * `ObaApiProvider` builds the web service against the live region base URL (rebuilding on region
 * change) and `ApiParamsInterceptor` appends the shared key/version/app params. The sidecar services
 * below target fixed / sidecar hosts via absolute `@Url`, so they use a plain client.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /**
     * The shared client for the OBA "where" API. [ApiParamsInterceptor] appends the key/version/app
     * params to every request; the request's host is set per-region by the Retrofit that
     * [ObaApiProvider] builds against the live base URL (so there's no throwaway base / host rewrite).
     */
    @Provides
    @Singleton
    fun provideOkHttpClient(resolver: ObaEndpointResolver): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(ApiParamsInterceptor(resolver))
        // This is the client that needs it: the OBA API declares `charset=ISO-8859-1` on UTF-8 bytes.
        .addInterceptor(JsonCharsetInterceptor())
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }
                )
            }
        }
        .build()

    /**
     * The regions-directory client. Built with a plain client (NO [ApiParamsInterceptor]) since regions
     * is fetched from a fixed directory host via `@Url`, not the selected region's OBA host.
     */
    @Provides
    @Singleton
    fun provideRegionsWebService(json: Json): RegionsWebService = plainRetrofit(json).create(RegionsWebService::class.java)

    /**
     * The surveys client. Like regions, it targets a non-OBA host (the region's sidecar) via `@Url`,
     * so it uses a plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun provideSurveyWebService(json: Json): SurveyWebService = plainRetrofit(json).create(SurveyWebService::class.java)

    /**
     * The bike-rental client. Targets an OpenTripPlanner host (the region's `otpBaseUrl`) via `@Url`,
     * so like regions/surveys it uses a plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun provideBikeWebService(json: Json): BikeWebService = plainRetrofit(json).create(BikeWebService::class.java)

    /**
     * The weather client. Targets the region's sidecar host via `@Url` (like surveys), so it uses a
     * plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun provideWeatherWebService(json: Json): WeatherWebService = plainRetrofit(json).create(WeatherWebService::class.java)

    /**
     * The coach-number (vehicle-ID) search client. Targets the region's sidecar host via `@Url` (like
     * weather), so it uses a plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun provideVehicleSearchWebService(json: Json): VehicleSearchWebService = plainRetrofit(json).create(VehicleSearchWebService::class.java)

    /**
     * The arrivals-reminders client. Targets the region's sidecar host via `@Url`, so like surveys
     * it uses a plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun provideReminderWebService(json: Json): ReminderWebService = plainRetrofit(json).create(ReminderWebService::class.java)

    /**
     * The OBACloud push-registration client (#1957). Targets the region's sidecar host via `@Url`, so
     * like the reminders client it uses a plain client without [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    fun providePushRegistrationWebService(json: Json): PushRegistrationWebService = plainRetrofit(json).create(PushRegistrationWebService::class.java)

    /**
     * The client for OneBusAway's own geocoder: one fixed host, so a plain client without
     * [ApiParamsInterceptor]. It gives up early, as someone is waiting and
     * there is another geocoder to ask in the same time.
     */
    @Provides
    @Singleton
    fun provideObaGeocoderWebService(json: Json): ObaGeocoderWebService = plainRetrofit(
        json,
        plainClient { callTimeout(GEOCODER_TIMEOUT_SECONDS, TimeUnit.SECONDS) },
        "https://geocoder.onebusaway.org/"
    ).create(ObaGeocoderWebService::class.java)

    /**
     * The OpenTripPlanner trip-planner client. Like [provideBikeWebService] it targets the region's OTP
     * host via absolute `@Url`, so it uses a plain client without [ApiParamsInterceptor] — but with the
     * longer [otpTimeoutClient] timeouts (OTP servers can be slow).
     */
    @Provides
    @Singleton
    fun provideOtpWebService(json: Json): OtpWebService = plainRetrofit(json, otpTimeoutClient()).create(OtpWebService::class.java)

    /**
     * The OTP 2.x GraphQL trip-planner client's transport (#1780). Like [provideOtpWebService] it
     * targets the region's OTP host via an absolute URL resolved per call (Apollo's
     * `ApolloClient.Builder.serverUrl` is fixed at construction, unlike Retrofit's `@Url`, so the
     * OTP2 planner builds a lightweight [com.apollographql.apollo.ApolloClient] per call on top of
     * this shared client rather than injecting a client bound to one URL) — same OTP timeouts, no
     * [ApiParamsInterceptor].
     */
    @Provides
    @Singleton
    @Otp2HttpClient
    fun provideOtp2OkHttpClient(): OkHttpClient = otpTimeoutClient()

    /** A plain OkHttp client (debug logging only, no [ApiParamsInterceptor]), optionally [configure]d. */
    private fun plainClient(configure: OkHttpClient.Builder.() -> Unit = {}): OkHttpClient = OkHttpClient.Builder()
        // Carried by every JSON client, not only the one caught misdeclaring its charset: what
        // [JsonCharsetInterceptor] states is a property of the *format* (RFC 8259), so a second server
        // picking up the same misconfiguration is a no-op here rather than a fresh round of mojibake in
        // region names or trip-planner text. On today's hosts — all of which declare no charset, which
        // already means UTF-8 — it does nothing at all.
        .addInterceptor(JsonCharsetInterceptor())
        .apply {
            if (BuildConfig.DEBUG) {
                addInterceptor(
                    HttpLoggingInterceptor().apply { level = HttpLoggingInterceptor.Level.BASIC }
                )
            }
        }
        .apply(configure)
        .build()

    /** A [plainClient] with the legacy 15s connect/read timeouts the OTP `/plan` and GraphQL calls have
     * always used (OTP servers can be slow), rather than OkHttp's shorter defaults. */
    private fun otpTimeoutClient(): OkHttpClient = plainClient {
        connectTimeout(OTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        readTimeout(OTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    /**
     * A Retrofit built on a plain [client] (defaults to [plainClient]) for services that pass an
     * absolute `@Url` per call rather than relying on the region host rewrite, or that have one [baseUrl].
     */
    private fun plainRetrofit(
        json: Json,
        client: OkHttpClient = plainClient(),
        baseUrl: String = "https://localhost/"
    ): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    private const val OTP_TIMEOUT_SECONDS = 15L
    private const val GEOCODER_TIMEOUT_SECONDS = 2L
}
