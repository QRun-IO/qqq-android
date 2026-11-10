/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package io.qrun.mobile.scanner

import com.kingsrook.qqq.frontend.android.core.controllers.NetworkTimeouts
import com.kingsrook.qqq.frontend.android.core.controllers.UiApiCompatibility
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

/*******************************************************************************
 ** The scanner host's own HTTP clients use the shared slow-link limits instead of 5 second call limits.
 *******************************************************************************/
class SlowLinkTimeoutsTest {
   private val server = "https://server.example/"

   /*******************************************************************************
    ** Connect, read, write and call limits of a client, in milliseconds (0 means no limit).
    *******************************************************************************/
   private fun limits(client: OkHttpClient) = listOf(client.connectTimeoutMillis, client.readTimeoutMillis, client.writeTimeoutMillis, client.callTimeoutMillis)

   /*******************************************************************************
    ** Branding, logo and the reachability check.
    *******************************************************************************/
   @Test
   fun brandingLogoAndReachabilityAllowTheSmallCallLimit() {
      assertEquals(listOf(10_000, 30_000, 30_000, 30_000), limits(HostRuntime(server).client))
   }

   /*******************************************************************************
    ** Device enrollment and status had OkHttp's 10 second defaults and no call limit.
    *******************************************************************************/
   @Test
   fun deviceEnrollmentAndStatusAllowTheSmallCallLimitWithoutACallLimit() {
      assertEquals(listOf(10_000, 30_000, 30_000, 0), limits(deviceApiClient {}))
   }

   /*******************************************************************************
    ** Only the heartbeat gets the longer limit; ending the session and screen frames must not hold the operator.
    *******************************************************************************/
   @Test
   fun heartbeatAllowsTheSmallCallLimitWhileSessionEndAndFramesStayShort() {
      val api = MobileSessionApi(server, { emptyMap() }, UiApiCompatibility(server, true), deviceInfo = emptyMap())
      assertEquals(listOf(10_000, 30_000, 30_000, 30_000), limits(api.heartbeatClient))
      assertEquals(listOf(10_000, 30_000, 30_000, 5_000), limits(api.bestEffortClient))
      assertEquals(5L, NetworkTimeouts.BEST_EFFORT_CALL_SECONDS)
   }
}
