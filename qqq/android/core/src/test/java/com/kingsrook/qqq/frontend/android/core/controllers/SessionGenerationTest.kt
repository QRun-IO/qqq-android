/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import com.kingsrook.qqq.frontend.android.core.model.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/*******************************************************************************
 ** B-4: a response may refresh `sessionUUID` only while both the session generation and the credential its request
 ** was dispatched with are still the active session for that server. Delayed responses are gated deterministically.
 *******************************************************************************/
class SessionGenerationTest {

   /*******************************************************************************
    ** Serves version and logout at once, holds the first metadata response until [release] opens, and records every
    ** request with the Cookie header it carried.
    *******************************************************************************/
   private class GatedServer(private val lateCookie: String) : Dispatcher() {
      val heldRequestArrived = CountDownLatch(1)
      val release = CountDownLatch(1)
      val requests = LinkedBlockingQueue<RecordedRequest>()
      @Volatile
      private var held = false

      /*******************************************************************************
       ** Route by path; only the first metadata call is held and answers with [lateCookie].
       *******************************************************************************/
      override fun dispatch(request: RecordedRequest): MockResponse {
         requests.add(request)
         return when (request.path?.substringBefore('?')) {
            "/qqq/v1/version" -> MockResponse().setBody(VERSION_FIXTURE)
            "/qqq/v1/logout" -> MockResponse().setBody("""{"status":"LOGGED_OUT"}""")
            "/qqq/v1/metaData" -> {
               val first = synchronized(this) { (!held).also { held = true } }
               if (first) {
                  heldRequestArrived.countDown()
                  release.await(10, TimeUnit.SECONDS)
                  MockResponse().setBody("{}").addHeader("Set-Cookie", "sessionUUID=$lateCookie; HttpOnly; Path=/")
               } else MockResponse().setBody("{}")
            }

            else -> MockResponse().setResponseCode(404)
         }
      }

      /*******************************************************************************
       ** The Cookie header of the most recent request to [path].
       *******************************************************************************/
      fun lastCookieFor(path: String): String? = requests.toList().last { it.path?.substringBefore('?') == path }.getHeader("Cookie")
   }

   /*******************************************************************************
    ** A signed-in repository bound to the server.
    *******************************************************************************/
   private fun repositoryFor(server: MockWebServer, session: String): NetworkQQQRepository {
      val origin = server.url("/").toString()
      return NetworkQQQRepository(origin).apply {
         setEnvironment(Environment("test", origin))
         setSessionUUID(session)
      }
   }

   /*******************************************************************************
    ** A metadata response dispatched with Operator A's session that lands after logout must not repopulate the
    ** session map: the next request carries no Cookie at all.
    *******************************************************************************/
   @Test
   fun lateResponseAfterLogoutCannotRepopulateTheSession() = runBlocking()
   {
      val gate = GatedServer(lateCookie = "operator-a-session")
      MockWebServer().use { server ->
         server.dispatcher = gate
         val repository = repositoryFor(server, "operator-a-session")
         val pending = async(Dispatchers.IO) { repository.getMetaData("test", "1", "test", "1") }
         assertTrue(gate.heldRequestArrived.await(10, TimeUnit.SECONDS))
         assertEquals("sessionUUID=operator-a-session", gate.lastCookieFor("/qqq/v1/metaData"))

         repository.logout()
         assertEquals("sessionUUID=operator-a-session", gate.lastCookieFor("/qqq/v1/logout"))

         gate.release.countDown()
         pending.await()

         repository.getMetaData("test", "1", "test", "1")
         assertNull(gate.lastCookieFor("/qqq/v1/metaData"))
      }
   }

   /*******************************************************************************
    ** Operator A -> logout -> Operator B sign-in: Operator A's late (even rotated) cookie must not overwrite
    ** Operator B's session.
    *******************************************************************************/
   @Test
   fun lateResponseFromPreviousOperatorCannotOverwriteTheNextOperatorsSession() = runBlocking()
   {
      for (lateCookie in listOf("operator-a-session", "operator-a-rotated")) {
         val gate = GatedServer(lateCookie)
         MockWebServer().use { server ->
            server.dispatcher = gate
            val repository = repositoryFor(server, "operator-a-session")
            val pending = async(Dispatchers.IO) { repository.getMetaData("test", "1", "test", "1") }
            assertTrue(gate.heldRequestArrived.await(10, TimeUnit.SECONDS))

            repository.logout()
            repository.setSessionUUID("operator-b-session")

            gate.release.countDown()
            pending.await()

            repository.getMetaData("test", "1", "test", "1")
            assertEquals(lateCookie, "sessionUUID=operator-b-session", gate.lastCookieFor("/qqq/v1/metaData"))
         }
      }
   }

   /*******************************************************************************
    ** Re-adopting the same credential value is still a new generation: a response dispatched before the logout must
    ** not rotate the re-established session.
    *******************************************************************************/
   @Test
   fun sameCredentialReadoptedAfterLogoutIsANewGeneration() = runBlocking()
   {
      val gate = GatedServer(lateCookie = "stale-rotation")
      MockWebServer().use { server ->
         server.dispatcher = gate
         val repository = repositoryFor(server, "shared-session")
         val pending = async(Dispatchers.IO) { repository.getMetaData("test", "1", "test", "1") }
         assertTrue(gate.heldRequestArrived.await(10, TimeUnit.SECONDS))

         repository.logout()
         repository.setSessionUUID("shared-session")

         gate.release.countDown()
         pending.await()

         repository.getMetaData("test", "1", "test", "1")
         assertEquals("sessionUUID=shared-session", gate.lastCookieFor("/qqq/v1/metaData"))
      }
   }

   /*******************************************************************************
    ** The current session's own response may still rotate its cookie (unchanged behaviour), and a request sent
    ** without any session never establishes one.
    *******************************************************************************/
   @Test
   fun currentSessionMayRotateButAnonymousResponsesNeverEstablishASession() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setBody("{}").addHeader("Set-Cookie", "sessionUUID=rotated-session; Path=/"))
         server.enqueue(MockResponse().setBody("{}"))
         val repository = repositoryFor(server, "original-session")
         repository.getMetaData("test", "1", "test", "1")
         repository.getMetaData("test", "1", "test", "1")
         server.takeRequest()
         assertEquals("sessionUUID=original-session", server.takeRequest().getHeader("Cookie"))
         assertEquals("sessionUUID=rotated-session", server.takeRequest().getHeader("Cookie"))
      }
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setBody("{}").addHeader("Set-Cookie", "sessionUUID=unsolicited-session; Path=/"))
         server.enqueue(MockResponse().setBody("{}"))
         val origin = server.url("/").toString()
         val repository = NetworkQQQRepository(origin)
         repository.setEnvironment(Environment("test", origin))
         repository.getMetaData("test", "1", "test", "1")
         repository.getMetaData("test", "1", "test", "1")
         server.takeRequest(); server.takeRequest()
         assertNull(server.takeRequest().getHeader("Cookie"))
      }
   }

   /*******************************************************************************
    ** After a rotation, a response still in flight with the superseded credential is refused.
    *******************************************************************************/
   @Test
   fun responseDispatchedWithASupersededCredentialIsRefused() = runBlocking()
   {
      val gate = GatedServer(lateCookie = "superseded-rotation")
      MockWebServer().use { server ->
         server.dispatcher = gate
         val repository = repositoryFor(server, "first-credential")
         val pending = async(Dispatchers.IO) { repository.getMetaData("test", "1", "test", "1") }
         assertTrue(gate.heldRequestArrived.await(10, TimeUnit.SECONDS))
         repository.setSessionUUID("second-credential")
         gate.release.countDown()
         pending.await()
         repository.getMetaData("test", "1", "test", "1")
         assertEquals("sessionUUID=second-credential", gate.lastCookieFor("/qqq/v1/metaData"))
      }
   }
}
