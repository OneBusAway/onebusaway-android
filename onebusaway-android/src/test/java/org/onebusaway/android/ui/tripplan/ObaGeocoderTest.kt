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

import java.util.Locale
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.onebusaway.android.api.contract.ObaGeocoderWebService
import org.onebusaway.android.app.di.NetworkModule
import org.onebusaway.android.region.RegionSpan
import retrofit2.HttpException
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory

/** What [ObaGeocoder] asks OneBusAway's geocoder, and what it makes of the JSON that comes back. */
class ObaGeocoderTest {

    private val defaultLocale = Locale.getDefault()
    private val asked = mutableListOf<Request>()
    private var code = 200
    private var body = ""

    private val service = Retrofit.Builder()
        .baseUrl("https://geocoder.example/")
        .client(OkHttpClient.Builder().addInterceptor(Interceptor { answer(it.request()) }).build())
        .addConverterFactory(NetworkModule.provideJson().asConverterFactory("application/json".toMediaType()))
        .build()
        .create(ObaGeocoderWebService::class.java)
    private val geocoder = ObaGeocoder(service, "app-key")

    private fun answer(request: Request): Response {
        asked += request
        return Response.Builder().request(request).protocol(Protocol.HTTP_2).code(code).message("")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }

    @After
    fun restoreLocale() {
        Locale.setDefault(defaultLocale)
    }

    @Test
    fun `suggests places in the region`() = runTest {
        // A locale-formatted "47,5" would add numbers to the bbox.
        Locale.setDefault(Locale.GERMANY)
        body = """{"places":[
            {"name":"Space Needle, Seattle","location":{"lat":47.62,"lng":-122.35}},
            {"name":"Westlake, Seattle","location":{"lat":47.61,"lng":-122.33},"isTransit":true}
        ]}"""
        val span = RegionSpan(latSpan = 1.0, lonSpan = 2.0, centerLat = 47.5, centerLon = -122.25)
        assertEquals(
            listOf(
                TripEndpoint.Geocoded("Space Needle, Seattle", 47.62, -122.35),
                TripEndpoint.Geocoded("Westlake, Seattle", 47.61, -122.33, isTransit = true)
            ),
            geocoder.suggest("400 Broad St & 5th", span)
        )
        val url = asked.single().url
        assertEquals("/suggest", url.encodedPath)
        assertEquals("400 Broad St & 5th", url.queryParameter("q"))
        assertEquals("-123.25,47.0,-121.25,48.0", url.queryParameter("bbox"))
        assertEquals("47.5", url.queryParameter("lat"))
        assertEquals("-122.25", url.queryParameter("lng"))
        assertEquals("Bearer app-key", asked.single().header("Authorization"))
    }

    @Test
    fun `suggests places anywhere without a region`() = runTest {
        body = """{"places":[]}"""
        assertEquals(emptyList<TripEndpoint.Geocoded>(), geocoder.suggest("needle", null))
        assertEquals(setOf("q"), asked.single().url.queryParameterNames)
    }

    @Test
    fun `names a point`() = runTest {
        body = """{"place":{"name":"1717 Cascade Way","location":{"lat":47.6,"lng":-122.3}}}"""
        assertEquals("1717 Cascade Way", geocoder.reverse(47.6, -122.3))
        assertEquals("https://geocoder.example/reverse?lat=47.6&lng=-122.3", asked.single().url.toString())
        assertEquals("Bearer app-key", asked.single().header("Authorization"))
        body = """{"place":null}"""
        assertNull(geocoder.reverse(40.0, -150.0))
    }

    @Test
    fun `a blank name is no name`() = runTest {
        // Else the other geocoder isn't asked, and the trip planner keeps the blank for that point.
        body = """{"place":{"name":" ","location":{"lat":47.6,"lng":-122.3}}}"""
        assertNull(geocoder.reverse(47.6, -122.3))
    }

    @Test
    fun `fails when the geocoder refuses`() {
        code = 429
        assertThrows(HttpException::class.java) { runTest { geocoder.suggest("needle", null) } }
        assertThrows(HttpException::class.java) { runTest { geocoder.reverse(47.6, -122.3) } }
    }

    @Test
    fun `asks nothing without a key`() = runTest {
        val keyless = ObaGeocoder(service, "")
        assertEquals(emptyList<TripEndpoint.Geocoded>(), keyless.suggest("needle", null))
        assertNull(keyless.reverse(47.6, -122.3))
        assertEquals(emptyList<Request>(), asked)
    }
}
