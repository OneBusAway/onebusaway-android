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
package org.onebusaway.android.api.contract

import kotlinx.serialization.Serializable
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Query

/**
 * OneBusAway's own geocoder (https://github.com/OneBusAway/geocoder), which knows the addresses and places
 * of the United States. It is one fixed host for all regions, so this service has it as its base URL, and
 * runs WITHOUT [ApiParamsInterceptor][org.onebusaway.android.api.net.ApiParamsInterceptor].
 */
interface ObaGeocoderWebService {

    /** Up to 8 places for what someone has typed so far, only within [bbox] (`west,south,east,north`). */
    @GET("suggest")
    suspend fun suggest(
        @Header("Authorization") authorization: String,
        @Query("q") query: String,
        @Query("bbox") bbox: String?,
        @Query("lat") lat: Double?,
        @Query("lng") lng: Double?
    ): ObaGeocoderPlaces

    /** The place at a point, by its short name: "Pike Place Market", "1717 Cascade Way". */
    @GET("reverse")
    suspend fun reverse(
        @Header("Authorization") authorization: String,
        @Query("lat") lat: Double,
        @Query("lng") lng: Double
    ): ObaGeocoderPlace
}

@Serializable
data class ObaGeocoderPlaces(val places: List<Place>) {

    @Serializable
    data class Place(val name: String, val location: Location, val isTransit: Boolean = false)

    @Serializable
    data class Location(val lat: Double, val lng: Double)
}

@Serializable
data class ObaGeocoderPlace(val place: ObaGeocoderPlaces.Place?)
