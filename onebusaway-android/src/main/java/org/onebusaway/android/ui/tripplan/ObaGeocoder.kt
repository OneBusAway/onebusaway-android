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
package org.onebusaway.android.ui.tripplan

import javax.inject.Inject
import org.onebusaway.android.BuildConfig
import org.onebusaway.android.api.contract.ObaGeocoderWebService
import org.onebusaway.android.region.RegionSpan

/**
 * Addresses and places from OneBusAway's own geocoder. Finds nothing when the build has no key for it.
 *
 * The key is no secret, as anyone can read it in the app. The geocoder knows that: it limits how many
 * searches each phone can make with it.
 */
class ObaGeocoder(private val service: ObaGeocoderWebService, private val apiKey: String) {

    @Inject
    constructor(service: ObaGeocoderWebService) : this(service, BuildConfig.OBA_GEOCODER_API_KEY)

    /** Places in [span], or anywhere without it. Throws when the geocoder can't be reached or refuses. */
    suspend fun suggest(query: String, span: RegionSpan?): List<TripEndpoint.Geocoded> {
        if (apiKey.isEmpty()) return emptyList()
        return service.suggest(
            authorization = "Bearer $apiKey",
            query = query,
            bbox = span?.let { "${it.minLon},${it.minLat},${it.maxLon},${it.maxLat}" },
            lat = span?.centerLat,
            lng = span?.centerLon
        ).places.map { TripEndpoint.Geocoded(it.name, it.location.lat, it.location.lng, it.isTransit) }
    }

    /** The short name of the place at a point, or null. Throws as [suggest] does. */
    suspend fun reverse(lat: Double, lon: Double): String? {
        if (apiKey.isEmpty()) return null
        return service.reverse("Bearer $apiKey", lat, lon).place?.name?.takeIf { it.isNotBlank() }
    }
}
