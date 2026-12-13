/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.LogoutResponseV1
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.isSafeLogoutBrowserUrl
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/*******************************************************************************
 ** Core UI API 1.14.0 logout parity: `LogoutResponseV1` parsing, browser-URL validation, server-failure surfacing
 ** and the `X-QQQ-CSRF` header on cookie-authenticated mutations.
 *******************************************************************************/
class LogoutContractTest {
   private val json = Json { ignoreUnknownKeys = true }
   private val providerVersion = VERSION_FIXTURE.replace("1.8.0", "1.14.0").replace("\"widgets\"", "\"widgets\",\"nativeSessionLogout\"")
   private val callback = "io.qrun.test.oauth://callback/oauth2redirect"

   /*******************************************************************************
    ** Every documented field is read; null fields may be omitted and unknown fields are tolerated.
    *******************************************************************************/
   @Test
   fun logoutResponseV1ParsesEveryFieldAndToleratesOmissions() {
      val full = json.decodeFromString<LogoutResponseV1>(
         """{"status":"LOGGED_OUT","endSessionUrl":"https://idp.example/oidc/logout?client_id=c","nativeLogoutData":{"issuer":"https://idp.example","endSessionEndpoint":"https://idp.example/oidc/logout","postLogoutRedirectUri":"$callback","idTokenHint":"synthetic.hint.canary"},"future":1}"""
      )
      assertEquals(LogoutResponseV1.STATUS_LOGGED_OUT, full.status)
      assertEquals("https://idp.example/oidc/logout?client_id=c", full.endSessionUrl)
      assertEquals("https://idp.example/oidc/logout", full.nativeLogoutData?.endSessionEndpoint)
      assertTrue(full.confirmsLoggedOut)
      assertFalse(full.toString().contains("canary"))

      val statusOnly = json.decodeFromString<LogoutResponseV1>("""{"status":"LOGGED_OUT"}""")
      assertNull(statusOnly.endSessionUrl)
      assertNull(statusOnly.nativeLogoutData)
      assertTrue(statusOnly.confirmsLoggedOut)

      // Servers before 1.14.0 answer a plain 200 without status: still a completed logout.
      assertTrue(json.decodeFromString<LogoutResponseV1>("{}").confirmsLoggedOut)
      assertFalse(json.decodeFromString<LogoutResponseV1>("""{"status":"PENDING"}""").confirmsLoggedOut)
   }

   /*******************************************************************************
    ** Only https, or http on a loopback host, with a host and no credentials, may reach an external browser.
    *******************************************************************************/
   @Test
   fun onlyHttpsOrLoopbackHttpLogoutUrlsAreBrowserSafe() {
      listOf(
         "https://idp.example/oidc/logout?client_id=c&post_logout_redirect_uri=https%3A%2F%2Fapp.example%2F",
         "https://idp.example:8443/end-session",
         "http://localhost:8080/logout", "http://127.0.0.1/logout", "http://[::1]:9000/logout",
      ).forEach { assertTrue(it, isSafeLogoutBrowserUrl(it)) }
      listOf(
         null, "", "http://idp.example/logout", "javascript:alert(1)", "file:///etc/passwd",
         "intent://idp.example/#Intent;scheme=https;end", "io.qrun.app://logout", "https://user:pass@idp.example/logout",
         "https:///no-host", "//idp.example/logout", "data:text/html,hi", "http://localhost.evil.example/logout",
         "https://idp.example/" + "a".repeat(9000),
      ).forEach { assertFalse(it.toString(), isSafeLogoutBrowserUrl(it)) }
   }

   /*******************************************************************************
    ** A non-401 server failure is reported with its HTTP status and without echoing the body; the cookie is still dropped.
    *******************************************************************************/
   @Test
   fun serverLogoutFailureIsReportedAndTheCookieIsStillDropped() = runBlocking()
   {
      for (code in listOf(500, 503, 403)) {
         MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
            server.enqueue(MockResponse().setResponseCode(code).setBody("""{"message":"synthetic.body.canary"}"""))
            server.enqueue(MockResponse().setBody("{}"))
            val repository = repositoryFor(server)
            try {
               repository.logout()
               fail("HTTP $code must not look like a completed sign-out")
            } catch (exception: ServerLogoutException) {
               assertEquals(code, exception.httpStatus)
               assertTrue(exception.message!!.contains("HTTP $code"))
               assertFalse(exception.toString().contains("canary"))
            }
            repository.getMetaData("test", "1", "test", "1")
            server.takeRequest(); server.takeRequest()
            assertNull(server.takeRequest().getHeader("Cookie"))
         }
      }
   }

   /*******************************************************************************
    ** 401 means the server no longer holds the session: that is signed out, not a failure.
    *******************************************************************************/
   @Test
   fun unauthorizedLogoutIsAlreadySignedOut() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setResponseCode(401).setBody("""{"code":"UNAUTHENTICATED"}"""))
         repositoryFor(server).logout()
      }
   }

   /*******************************************************************************
    ** A 200 naming any status other than LOGGED_OUT is not a confirmed logout; LOGGED_OUT and older empty bodies are.
    *******************************************************************************/
   @Test
   fun logoutStatusMustBeLoggedOutWhenPresent() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setBody("""{"status":"PENDING"}"""))
         val outcome = runCatching { repositoryFor(server).logout() }
         assertTrue(outcome.exceptionOrNull() is ServerLogoutException)
      }
      for (body in listOf("""{"status":"LOGGED_OUT"}""", "{}", "")) MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setBody(body))
         repositoryFor(server).logout()
      }
   }

   /*******************************************************************************
    ** Company sign-out returns Core's whole response, including a 1.14.0 endSessionUrl when no native material exists.
    *******************************************************************************/
   @Test
   fun providerLogoutReturnsEndSessionUrlWithoutNativeMaterial() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(providerVersion))
         server.enqueue(MockResponse().setBody("""{"status":"LOGGED_OUT","endSessionUrl":"https://idp.example/oidc/logout?client_id=c"}"""))
         val result = repositoryFor(server).logoutWithProvider(callback)
         assertNotNull(result)
         assertEquals(LogoutResponseV1.STATUS_LOGGED_OUT, result!!.status)
         assertEquals("https://idp.example/oidc/logout?client_id=c", result.endSessionUrl)
         assertNull(result.nativeLogoutData)
      }
   }

   /*******************************************************************************
    ** Company sign-out failures are surfaced the same way, never as a silent local-only success.
    *******************************************************************************/
   @Test
   fun providerLogoutServerFailureIsReported() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(providerVersion))
         server.enqueue(MockResponse().setResponseCode(500))
         val outcome = runCatching { repositoryFor(server).logoutWithProvider(callback) }
         assertEquals(500, (outcome.exceptionOrNull() as ServerLogoutException).httpStatus)
      }
   }

   /*******************************************************************************
    ** POST/PUT/PATCH/DELETE carry X-QQQ-CSRF: 1 (Core's QJavalinCsrfGuard); GET does not need it.
    *******************************************************************************/
   @Test
   fun cookieAuthenticatedMutationsCarryTheCsrfHeader() = runBlocking()
   {
      MockWebServer().use { server ->
         server.enqueue(MockResponse().setBody(VERSION_FIXTURE))
         server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"type":"COMPLETE","processUUID":"process","nextStep":"result","values":{}}"""))
         server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{}"))
         server.enqueue(MockResponse().setBody("""{"status":"LOGGED_OUT"}"""))
         val repository = NetworkQQQRepository(server.url("/").toString(), additionalHeaders = { mapOf(CSRF_HEADER to "0") })
         repository.setEnvironment(Environment("test", server.url("/").toString()))
         repository.setSessionUUID("synthetic-session")
         repository.processStep("edit", "process", "input", mapOf("a" to "b"), 1000)
         repository.getMetaData("test", "1", "test", "1")
         repository.logout()
         server.takeRequest()
         val step = server.takeRequest()
         assertEquals("POST", step.method)
         assertEquals(listOf(CSRF_HEADER_VALUE), step.headers.values(CSRF_HEADER))
         val metaData = server.takeRequest()
         assertEquals("GET", metaData.method)
         // Safe methods are left exactly as the caller built them (here the caller's own "0"); only mutations are forced to "1".
         assertEquals("0", metaData.getHeader(CSRF_HEADER))
         val logout = server.takeRequest()
         assertEquals("/qqq/v1/logout", logout.path)
         assertEquals(listOf(CSRF_HEADER_VALUE), logout.headers.values(CSRF_HEADER))
      }
   }

   /*******************************************************************************
    ** The interceptor itself covers every state-changing method and leaves safe methods alone.
    *******************************************************************************/
   @Test
   fun csrfInterceptorCoversEveryStateChangingMethod() {
      MockWebServer().use { server ->
         val client = okhttp3.OkHttpClient.Builder().addInterceptor(CsrfHeaderInterceptor()).build()
         val body = "{}".toRequestBody(null)
         val methods = listOf("POST", "PUT", "PATCH", "DELETE", "GET", "HEAD", "OPTIONS")
         methods.forEach { server.enqueue(MockResponse()) }
         methods.forEach { method ->
            val request = okhttp3.Request.Builder().url(server.url("/x")).method(method, if (method in CSRF_STATE_CHANGING_METHODS) body else null).build()
            client.newCall(request).execute().close()
            val received = server.takeRequest()
            if (method in CSRF_STATE_CHANGING_METHODS) assertEquals(method, CSRF_HEADER_VALUE, received.getHeader(CSRF_HEADER))
            else assertNull(method, received.getHeader(CSRF_HEADER))
         }
      }
   }

   /*******************************************************************************
    ** A signed-in repository bound to the mock server.
    *******************************************************************************/
   private fun repositoryFor(server: MockWebServer): NetworkQQQRepository {
      val origin = server.url("/").toString()
      val repository = NetworkQQQRepository(origin)
      repository.setEnvironment(Environment("test", origin))
      repository.setSessionUUID("synthetic-session")
      return repository
   }
}
