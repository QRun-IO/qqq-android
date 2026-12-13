/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.LogoutResponseV1
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*******************************************************************************
 ** B-7: strict `LogoutResponseV1` confirmation. Confirmed: `LOGGED_OUT`, HTTP 401, and the explicitly supported
 ** empty legacy 200/204. Everything else (other statuses, other 2xx codes, malformed or oversized bodies, a modern
 ** server omitting status) is an unconfirmed logout that never yields provider logout material.
 *******************************************************************************/
class StrictLogoutConfirmationTest {
   private val callback = "io.qrun.test.oauth://callback/oauth2redirect"
   private val modern = VERSION_FIXTURE.replace("1.8.0", "1.14.0").replace("\"widgets\"", "\"widgets\",\"nativeSessionLogout\"")
   private val canaryMaterial = """"nativeLogoutData":{"issuer":"https://idp.example","endSessionEndpoint":"https://idp.example/end","postLogoutRedirectUri":"$callback","idTokenHint":"synthetic.hint.canary"}"""

   /*******************************************************************************
    ** Run one plain logout against [reply] for a server advertising [version].
    *******************************************************************************/
   private fun plainLogout(version: String, reply: MockResponse): Result<Unit> = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(version))
         server.enqueue(reply)
         val origin = server.url("/").toString()
         val repository = NetworkQQQRepository(origin)
         repository.setEnvironment(Environment("test", origin))
         repository.setSessionUUID("synthetic-session")
         runCatching { repository.logout() }
      }
   }

   /*******************************************************************************
    ** Run one company logout against [reply] for a server advertising [version].
    *******************************************************************************/
   private fun providerLogout(version: String, reply: MockResponse): Result<LogoutResponseV1?> = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(version))
         server.enqueue(reply)
         val origin = server.url("/").toString()
         val repository = NetworkQQQRepository(origin)
         repository.setEnvironment(Environment("test", origin))
         repository.setSessionUUID("synthetic-session")
         runCatching { repository.logoutWithProvider(callback) }
      }
   }

   /*******************************************************************************
    ** The accepted shapes.
    *******************************************************************************/
   @Test
   fun loggedOutUnauthorizedAndEmptyLegacyResponsesConfirm() {
      assertTrue(plainLogout(modern, MockResponse().setBody("""{"status":"LOGGED_OUT"}""")).isSuccess)
      assertTrue(plainLogout(modern, MockResponse().setResponseCode(401).setBody("""{"code":"UNAUTHENTICATED"}""")).isSuccess)
      assertTrue(plainLogout(VERSION_FIXTURE, MockResponse().setResponseCode(200)).isSuccess)
      assertTrue(plainLogout(VERSION_FIXTURE, MockResponse().setResponseCode(204)).isSuccess)
      assertTrue(plainLogout(VERSION_FIXTURE, MockResponse().setBody("  \n")).isSuccess)
      // Pre-1.14.0 servers never named a status; their well-formed body is the documented legacy confirmation.
      assertTrue(plainLogout(VERSION_FIXTURE, MockResponse().setBody("{}")).isSuccess)
      val provider = providerLogout(modern, MockResponse().setBody("""{"status":"LOGGED_OUT",$canaryMaterial}""")).getOrThrow()
      assertEquals("synthetic.hint.canary", provider?.nativeLogoutData?.idTokenHint)
   }

   /*******************************************************************************
    ** Any explicit status other than LOGGED_OUT is unconfirmed, and never returns the material it carries.
    *******************************************************************************/
   @Test
   fun otherExplicitStatusesAreUnconfirmedAndReturnNoMaterial() {
      for (status in listOf("PENDING", "FAILED", "logged_out", "", "LOGGED_OUT ")) {
         val plain = plainLogout(VERSION_FIXTURE, MockResponse().setBody("""{"status":"$status"}"""))
         assertTrue(status, plain.exceptionOrNull() is ServerLogoutException)
         val provider = providerLogout(modern, MockResponse().setBody("""{"status":"$status",$canaryMaterial}"""))
         assertNull(status, provider.getOrNull())
         assertTrue(status, provider.exceptionOrNull() is ServerLogoutException)
         assertFalse(provider.exceptionOrNull().toString().contains("canary"))
      }
   }

   /*******************************************************************************
    ** Malformed nonempty bodies are unconfirmed (never "legacy success") and never echo their content.
    *******************************************************************************/
   @Test
   fun malformedNonemptyBodiesAreUnconfirmed() {
      val malformed = listOf(
         "not json synthetic.hint.canary", "[]", "\"LOGGED_OUT\"", "null", "{\"status\":", "{\"status\":\"LOGGED_OUT\"}trailing",
         "{\"status\":\"LOGGED_OUT\",\"nativeLogoutData\":{\"idTokenHint\":\"synthetic.hint.canary\"}}",
         "{\"status\":[\"LOGGED_OUT\"]}"
      )
      for (body in malformed) {
         val plain = plainLogout(VERSION_FIXTURE, MockResponse().setBody(body))
         assertTrue(body, plain.exceptionOrNull() is ServerLogoutException)
         assertFalse(body, plain.exceptionOrNull().toString().contains("canary"))
         val provider = providerLogout(modern, MockResponse().setBody(body))
         assertNull(body, provider.getOrNull())
         assertTrue(body, provider.exceptionOrNull() is ServerLogoutException)
         assertFalse(body, provider.exceptionOrNull().toString().contains("canary"))
      }
      val invalidUtf8 = MockResponse().setBody(Buffer().write(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D)))
      assertTrue(plainLogout(VERSION_FIXTURE, invalidUtf8).exceptionOrNull() is ServerLogoutException)
   }

   /*******************************************************************************
    ** A body over the private read limit is unconfirmed even when it starts as a confirming response.
    *******************************************************************************/
   @Test
   fun oversizedBodiesAreUnconfirmed() {
      val padding = " ".repeat(LOGOUT_RESPONSE_MAX_BYTES.toInt())
      val oversized = """{"status":"LOGGED_OUT",$canaryMaterial}$padding"""
      assertTrue(plainLogout(modern, MockResponse().setBody(oversized)).exceptionOrNull() is ServerLogoutException)
      val provider = providerLogout(modern, MockResponse().setBody(oversized))
      assertNull(provider.getOrNull())
      assertTrue(provider.exceptionOrNull() is ServerLogoutException)
   }

   /*******************************************************************************
    ** A 1.14.0+ server always names its status: an empty or statusless body from it is unconfirmed.
    *******************************************************************************/
   @Test
   fun modernServersMustNameTheirStatus() {
      for (reply in listOf(MockResponse().setBody("{}"), MockResponse().setResponseCode(200), MockResponse().setResponseCode(204))) {
         assertTrue(plainLogout(modern, reply).exceptionOrNull() is ServerLogoutException)
      }
      val provider = providerLogout(modern, MockResponse().setBody("{$canaryMaterial}"))
      assertNull(provider.getOrNull())
      assertTrue(provider.exceptionOrNull() is ServerLogoutException)
   }

   /*******************************************************************************
    ** Only 200 and 204 are supported success codes; any other 2xx is unconfirmed.
    *******************************************************************************/
   @Test
   fun otherSuccessCodesAreUnconfirmed() {
      for (code in listOf(201, 202, 203, 206)) {
         val outcome = plainLogout(VERSION_FIXTURE, MockResponse().setResponseCode(code).setBody("""{"status":"LOGGED_OUT"}"""))
         assertEquals(code, (outcome.exceptionOrNull() as ServerLogoutException).httpStatus)
      }
   }

   /*******************************************************************************
    ** The version rule and the confirmation predicate.
    *******************************************************************************/
   @Test
   fun statusRequirementFollowsTheAdvertisedVersion() {
      assertFalse(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("1.8.0")))
      assertFalse(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("1.13.9")))
      assertTrue(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("1.14.0")))
      assertTrue(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("1.20.1")))
      assertTrue(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("2.0.0")))
      assertTrue(NetworkQQQRepository.requiresLogoutStatus(UiApiVersion("garbage")))
      assertTrue(NetworkQQQRepository.confirmsLogout(LogoutResponseV1(status = "LOGGED_OUT"), statusRequired = true))
      assertFalse(NetworkQQQRepository.confirmsLogout(LogoutResponseV1(), statusRequired = true))
      assertTrue(NetworkQQQRepository.confirmsLogout(LogoutResponseV1(), statusRequired = false))
      assertFalse(NetworkQQQRepository.confirmsLogout(LogoutResponseV1(status = "PENDING"), statusRequired = false))
   }
}
