package org.onebusaway.android.util.test

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.net.HttpURLConnection
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.onebusaway.android.R
import org.onebusaway.android.util.ObaRequestErrors

@RunWith(AndroidJUnit4::class)
class ObaRequestErrorsTest {
    @Test
    fun mapBadGatewayMessageIncludesAppName() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Offline and airplane-mode messages take precedence over HTTP errors.
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val network = connectivity.getNetworkCapabilities(connectivity.activeNetwork)
        assumeTrue(network?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)

        val message = ObaRequestErrors.getMapErrorString(context, HttpURLConnection.HTTP_BAD_GATEWAY)
        assertEquals(context.getString(R.string.bad_gateway_error, context.getString(R.string.app_name)), message)
    }
}
