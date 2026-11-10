/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import com.kingsrook.qqq.frontend.android.core.model.Environment
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test

/*******************************************************************************
 ** The limits a slow warehouse link depends on. A change to any of them must be deliberate.
 *******************************************************************************/
class NetworkTimeoutsTest {
   /*******************************************************************************
    ** Connect, read, write and call limits of a client, in milliseconds (0 means no limit).
    *******************************************************************************/
   private fun limits(client: OkHttpClient) = listOf(client.connectTimeoutMillis, client.readTimeoutMillis, client.writeTimeoutMillis, client.callTimeoutMillis)

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun theSharedLimitsAreTheDocumentedValues() {
      assertEquals(10L, NetworkTimeouts.CONNECT_SECONDS)
      assertEquals(30L, NetworkTimeouts.SMALL_CALL_SECONDS)
      assertEquals(60L, NetworkTimeouts.PROCESS_STEP_SECONDS)
      assertEquals(60L, NetworkTimeouts.METADATA_LOAD_SECONDS)
      assertEquals(5L, NetworkTimeouts.BEST_EFFORT_CALL_SECONDS)
      assertEquals(NetworkTimeouts.METADATA_LOAD_SECONDS, METADATA_LOAD_TIMEOUT_SECONDS)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun theHelpersSetConnectReadWriteAndOptionallyTheWholeCall() {
      assertEquals(listOf(10_000, 30_000, 30_000, 0), limits(OkHttpClient.Builder().slowLinkTimeouts().build()))
      assertEquals(listOf(10_000, 60_000, 60_000, 0), limits(OkHttpClient.Builder().slowLinkTimeouts(NetworkTimeouts.PROCESS_STEP_SECONDS).build()))
      assertEquals(listOf(10_000, 30_000, 30_000, 30_000), limits(OkHttpClient.Builder().slowLinkCallTimeouts().build()))
   }

   /*******************************************************************************
    ** Version discovery runs before every first request; 5 seconds for the whole call failed start-up on a slow link.
    *******************************************************************************/
   @Test
   fun versionDiscoveryAllowsTheSmallCallLimit() {
      assertEquals(listOf(10_000, 30_000, 30_000, 30_000), limits(UiApiCompatibility("https://server.example/").client))
   }

   /*******************************************************************************
    ** Ordinary calls wait 30 seconds for the server, process init and step 60, the metadata load 60 for the whole call.
    *******************************************************************************/
   @Test
   fun repositoryClientsUseTheSharedLimits() {
      val origin = "https://server.example/"
      val repository = NetworkQQQRepository(origin)
      repository.setEnvironment(Environment("test", origin))
      val clients = repository.clientsByServer.getValue(origin)
      assertEquals(listOf(10_000, 30_000, 30_000, 0), limits(clients.standard))
      assertEquals(listOf(10_000, 60_000, 60_000, 0), limits(clients.process))
      assertEquals(listOf(10_000, 60_000, 30_000, 60_000), limits(clients.metaData))
   }

   /*******************************************************************************
    ** The metadata limit stays a constructor parameter; the other clients do not follow it.
    *******************************************************************************/
   @Test
   fun aCustomMetadataLimitChangesOnlyTheMetadataClient() {
      val origin = "https://server.example/"
      val repository = NetworkQQQRepository(origin, metaDataTimeoutMillis = 500)
      repository.setEnvironment(Environment("test", origin))
      val clients = repository.clientsByServer.getValue(origin)
      assertEquals(listOf(10_000, 500, 30_000, 500), limits(clients.metaData))
      assertEquals(listOf(10_000, 30_000, 30_000, 0), limits(clients.standard))
      assertEquals(listOf(10_000, 60_000, 60_000, 0), limits(clients.process))
   }
}
