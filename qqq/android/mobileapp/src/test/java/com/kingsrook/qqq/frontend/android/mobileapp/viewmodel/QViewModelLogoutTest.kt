/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.viewmodel

import com.kingsrook.qqq.frontend.android.core.controllers.QQQRepository
import com.kingsrook.qqq.frontend.android.core.controllers.ServerLogoutException
import com.kingsrook.qqq.frontend.android.core.controllers.UiApiException
import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.QInstance
import com.kingsrook.qqq.frontend.android.core.model.metadata.QProcessMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.BaseAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionRequest
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.LogoutResponseV1
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionResponse
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.NativeLogoutData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.processes.ProcessStepResult
import com.kingsrook.qqq.frontend.android.mobileapp.container.QAppContainer
import com.kingsrook.qqq.frontend.android.mobileapp.data.ENCRYPTED_SESSION_UUID_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.MockPreferencesDataStore
import com.kingsrook.qqq.frontend.android.mobileapp.data.SettingsRepository
import com.kingsrook.qqq.frontend.android.mobileapp.data.TEST_CREDENTIAL_CIPHER
import com.kingsrook.qqq.frontend.android.mobileapp.data.SESSION_USER_FULL_NAME_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.SESSION_UUID_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAUTH2_FORCE_REAUTH_PARAMETERS
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LoginBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.horseshoe.providerSignOutBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LogoutBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LogoutPhase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val SERVER = "https://example.invalid"
private const val ISSUER = "https://idp.example.invalid"
private const val REDIRECT = "io.qrun.test.oauth://callback/oauth2redirect"
private const val STATE = "state-0123456789abcdef"
private const val NONCE = "nonce-0123456789abcdef"
private const val VERIFIER = "verifier-0123456789abcdefghijklmnopqrstuvwxyz0123456789"

/*******************************************************************************
 ** Ordering of host session end, provider logout and local clearing; identity adoption after browser login.
 *******************************************************************************/
@OptIn(ExperimentalCoroutinesApi::class)
class QViewModelLogoutTest {
   /*******************************************************************************
    ** (a) Provider logout must read the hint before the host ends its device session (which ends the QQQ session).
    *******************************************************************************/
   @Test
   fun companyLogoutRequestsProviderMaterialBeforeHostSessionEnd() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         model.beforeLogout = { repository.calls += "beforeLogout" }
         val material = companyLogout(model)
         assertNotNull(material)
         assertEquals(listOf("logoutWithProvider", "beforeLogout"), repository.calls)
         assertEquals("Signed out.", model.logoutMessage)
         assertFalse(model.isAuthenticated)
         assertEquals("", model.sessionUUID)
         assertEquals("", model.sessionUserFullName)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** (b) A failing host session end after the provider logout neither loses the hint nor leaves local state.
    *******************************************************************************/
   @Test
   fun failingHostSessionEndAfterProviderLogoutKeepsMaterialAndClearsLocally() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         model.beforeLogout = { repository.calls += "beforeLogout"; throw IllegalStateException("401 Unauthorized") }
         val material = companyLogout(model)
         assertNotNull(material)
         assertEquals(listOf("logoutWithProvider", "beforeLogout"), repository.calls)
         assertEquals("Signed out.", model.logoutMessage)
         assertFalse(model.isAuthenticated)
         assertFalse(model.logoutInProgress)
         assertEquals("", model.sessionUUID)
         assertEquals("", repository.activeSession)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** (c) Ordinary sign-out keeps ending host resources before the core logout.
    *******************************************************************************/
   @Test
   fun ordinaryLogoutEndsHostSessionBeforeCoreLogout() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         model.beforeLogout = { repository.calls += "beforeLogout" }
         model.requestLogout()
         model.logOut().join()
         assertEquals(listOf("beforeLogout", "logout"), repository.calls)
         assertEquals("Signed out.", model.logoutMessage)
         assertFalse(model.isAuthenticated)
         assertEquals("", model.sessionUUID)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** Browser login adopts the server-reported display name, as password login already does.
    *******************************************************************************/
   @Test
   fun browserLoginAdoptsServerReportedUserName() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         assertTrue(model.isAuthenticated)
         assertEquals("scanner-b", model.sessionUserFullName)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** The user object is optional and unknown keys stay tolerated; blank or non-object users yield no name.
    *******************************************************************************/
   @Test
   fun manageSessionResponseExposesOptionalUserName() {
      val json = Json { ignoreUnknownKeys = true }
      val full = json.decodeFromString<ManageSessionResponse>(
         """{"uuid":"s","values":{"user":{"name":"scanner-b","email":"scanner-b@example.invalid","extra":1},"other":true},"unknown":"x"}"""
      )
      assertEquals("scanner-b", full.userName)
      assertNull(json.decodeFromString<ManageSessionResponse>("""{"uuid":"s"}""").userName)
      assertNull(json.decodeFromString<ManageSessionResponse>("""{"uuid":"s","values":{"user":"scanner-b"}}""").userName)
      assertNull(json.decodeFromString<ManageSessionResponse>("""{"uuid":"s","values":{"user":{"name":"  "}}}""").userName)
   }

   /*******************************************************************************
    ** After sign-out (ordinary or provider) a restarted app finds no stored session and does not resume one.
    *******************************************************************************/
   @Test
   fun restartAfterSignOutDoesNotRestoreTheSession() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         for (provider in listOf(false, true)) {
            val store = MockPreferencesDataStore()
            val repository = LogoutRepository()
            val model = signedInModel(repository, store)
            assertNull(store.preferences[SESSION_UUID_KEY])
            assertNotNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
            assertEquals("session-1", SettingsRepository(store, TEST_CREDENTIAL_CIPHER).getSessionUUID())
            if (provider) assertNotNull(companyLogout(model))
            else { model.requestLogout(); model.logOut().join() }
            assertNull(store.preferences[SESSION_UUID_KEY]?.takeIf { it.isNotEmpty() })
            assertNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
            val restartedRepository = LogoutRepository()
            val restarted = QViewModel(restartedRepository, store, TEST_CREDENTIAL_CIPHER)
            advanceUntilIdle()
            assertFalse(restarted.isAuthenticated)
            assertEquals("", restarted.sessionUUID)
            assertEquals(0, restartedRepository.metaDataCalls)
         }
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** The company sign-out / switch-account tier is offered exactly when the host enables it and the server supports it.
    *******************************************************************************/
   @Test
   fun signOutUsesProviderLogoutWhenSupported() {
      val binding = OAuth2LogoutBinding(loginBinding, REDIRECT)
      assertEquals(binding, providerSignOutBinding(binding, true))
      assertNull(providerSignOutBinding(binding, false))
      assertNull(providerSignOutBinding(null, true))
   }

   /*******************************************************************************
    ** Every interactive sign-in forces re-authentication, so a lingering provider session cannot sign the next user in.
    *******************************************************************************/
   @Test
   fun authorizationRequestForcesReauthentication() {
      assertEquals(mapOf("max_age" to "0"), OAUTH2_FORCE_REAUTH_PARAMETERS)
      assertEquals("login", loginBinding.prompt)
   }

   /*******************************************************************************
    ** Tier 1 (app sign-out) never contacts the identity provider; tier 2 (company sign-out) does, and both end the
    ** QQQ server session exactly once.
    *******************************************************************************/
   @Test
   fun appSignOutAndCompanySignOutAreSeparateTiers() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val app = LogoutRepository()
         val appModel = signedInModel(app)
         appModel.requestLogout()
         appModel.logOut().join()
         assertEquals(listOf("logout"), app.calls)
         assertEquals(OAuth2LogoutPhase.IDLE, appModel.companyLogoutPhase)
         assertNull(appModel.companyLogoutBinding)

         val company = LogoutRepository()
         val companyModel = signedInModel(company)
         assertNotNull(companyLogout(companyModel))
         assertEquals(listOf("logoutWithProvider"), company.calls)
         assertEquals(OAuth2LogoutPhase.PREPARING, companyModel.companyLogoutPhase)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** A server logout failure (500) is surfaced as a warning naming the status, while every local credential is wiped.
    *******************************************************************************/
   @Test
   fun serverLogoutFailureIsSurfacedWhileLocalStateIsWiped() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val store = MockPreferencesDataStore()
         val repository = LogoutRepository()
         val model = signedInModel(repository, store)
         repository.logoutFailure = ServerLogoutException(500, "Sign-out failed on the server (HTTP 500).")
         model.requestLogout()
         model.logOut().join()
         assertNotNull(model.logoutWarning)
         assertTrue(model.logoutWarning!!.contains("HTTP 500"))
         assertTrue(model.logoutMessage.startsWith("Signed out on this device."))
         assertTrue(model.logoutMessage.contains("Server sign-out could not be confirmed."))
         assertFalse(model.logoutMessage.startsWith("Signed out."))
         assertFalse(model.isAuthenticated)
         assertFalse(model.logoutInProgress)
         assertEquals("", model.sessionUUID)
         assertEquals("", model.sessionUserFullName)
         assertEquals("", repository.activeSession)
         assertEquals("", store.preferences[SESSION_UUID_KEY].orEmpty())
         assertEquals("", store.preferences[SESSION_USER_FULL_NAME_KEY].orEmpty())
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** Unreachable servers and unexpected repository errors are warnings too; a 401 is a completed sign-out.
    *******************************************************************************/
   @Test
   fun unreachableServerWarnsAndUnauthorizedIsSignedOut() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         for ((failure, warned) in listOf(
            java.io.IOException("connection reset") to true,
            IllegalStateException("unexpected") to true,
            UiApiException(503, "ERROR", "unavailable") to true,
            UiApiException(401, "UNAUTHENTICATED", "expired") to false,
         )) {
            val repository = LogoutRepository()
            val model = signedInModel(repository)
            repository.logoutFailure = failure
            model.requestLogout()
            model.logOut().join()
            assertEquals(failure.toString(), warned, model.logoutWarning != null)
            assertEquals(failure.toString(), !warned, model.logoutMessage == "Signed out.")
            assertFalse(model.isAuthenticated)
            assertEquals("", model.sessionUUID)
         }
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** A failed company sign-out on the server starts no provider browser step and is surfaced, never swallowed.
    *******************************************************************************/
   @Test
   fun companyLogoutServerFailureStartsNoProviderStep() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         repository.logoutFailure = ServerLogoutException(500, "Company sign-out failed on the server (HTTP 500).")
         assertNull(companyLogout(model))
         assertTrue(model.logoutWarning!!.contains("HTTP 500"))
         assertFalse(model.isAuthenticated)
         assertEquals("", model.sessionUUID)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** A confirmed company sign-out without native material still returns the confirmation (with any endSessionUrl) so
    ** the browser step can fall back to OIDC discovery; it never carries a hint it did not get.
    *******************************************************************************/
   @Test
   fun confirmedCompanyLogoutWithoutMaterialAllowsDiscoveryFallback() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         val repository = LogoutRepository()
         val model = signedInModel(repository)
         repository.providerResponse = { LogoutResponseV1(LogoutResponseV1.STATUS_LOGGED_OUT, "$ISSUER/end-session?client_id=client") }
         val material = companyLogout(model)
         assertNotNull(material)
         assertNull(material!!.nativeLogoutData)
         assertEquals("$ISSUER/end-session?client_id=client", material.endSessionUrl)
         assertNull(model.logoutWarning)
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** Operator A signs out (either tier) and operator B signs in on the same device: nothing of A remains in the
    ** ViewModel, the repository cookie, stored preferences, loaded metadata or an active process.
    *******************************************************************************/
   @Test
   fun operatorAToOperatorBLeavesNoResidue() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         for (company in listOf(false, true)) {
            val store = MockPreferencesDataStore()
            val repository = LogoutRepository()
            repository.nextSession = "session-a"
            repository.nextUserName = "operator-a"
            val model = signedInModel(repository, store, expectedSession = "session-a")
            model.loadQInstance().join()
            assertTrue(model.qInstanceLoadState is LoadState.Success)
            assertEquals("operator-a", model.sessionUserFullName)

            if (company) {
               val binding = OAuth2LogoutBinding(loginBinding, REDIRECT)
               assertNotNull(companyLogout(model))
               model.finishCompanyLogout(model.companyLogoutGeneration, binding)
            } else {
               model.requestLogout()
               model.logOut().join()
            }
            advanceUntilIdle()
            assertFalse(model.isAuthenticated)
            assertEquals("", model.sessionUUID)
            assertEquals("", model.sessionUserFullName)
            assertTrue(model.qInstanceLoadState is LoadState.Loading)
            assertTrue(model.manageSessionLoadState is LoadState.Loading)
            assertNull(model.activeProcessViewModel)
            assertEquals("", repository.activeSession)
            assertFalse(store.preferences.toString().contains("operator-a"))
            assertFalse(store.preferences.toString().contains("session-a"))

            model.requestLogin()
            repository.nextSession = "session-b"
            repository.nextUserName = "operator-b"
            signIn(model)
            assertTrue(model.isAuthenticated)
            assertEquals("session-b", model.sessionUUID)
            assertEquals("operator-b", model.sessionUserFullName)
            assertEquals("session-b", repository.activeSession)
            assertFalse(store.preferences.toString().contains("operator-a"))
            assertFalse(store.preferences.toString().contains("session-a"))
            assertNull(model.logoutWarning)
         }
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** Complete a native browser login against the fake repository so sign-out tests start authenticated.
    *******************************************************************************/
   private fun TestScope.signedInModel(
      repository: LogoutRepository, store: MockPreferencesDataStore = MockPreferencesDataStore(), expectedSession: String = "session-1"
   ): QViewModel {
      QAppContainer.availableEnvironments = listOf(Environment("Test", SERVER))
      val model = QViewModel(repository, store, TEST_CREDENTIAL_CIPHER)
      advanceUntilIdle()
      signIn(model)
      assertTrue(model.isAuthenticated)
      assertEquals(expectedSession, model.sessionUUID)
      repository.calls.clear()
      return model
   }

   /*******************************************************************************
    ** One complete browser sign-in on an existing model.
    *******************************************************************************/
   private fun TestScope.signIn(model: QViewModel) {
      val generation = requireNotNull(model.prepareOAuth2Login(loginBinding))
      assertTrue(model.beginOAuth2Browser(generation, loginBinding, STATE, NONCE, VERIFIER))
      model.completeOAuth2Login(loginBinding, STATE, STATE, NONCE, "client", REDIRECT, "login", "code")
      advanceUntilIdle()
   }

   /*******************************************************************************
    ** Run the company sign-out preparation exactly as QOAuth2Logout does before opening the browser.
    *******************************************************************************/
   private suspend fun companyLogout(model: QViewModel): LogoutResponseV1? {
      val binding = OAuth2LogoutBinding(loginBinding, REDIRECT)
      model.requestCompanyLogout(binding)
      assertEquals(OAuth2LogoutPhase.PREPARING, model.companyLogoutPhase)
      return model.logOutWithProvider(model.companyLogoutGeneration, binding)
   }

   private val loginBinding = OAuth2LoginBinding(
      SERVER, "oauth", ISSUER, "$ISSUER/.well-known/openid-configuration", "client", "openid", REDIRECT, "login", "REQUIRED"
   )

   /*******************************************************************************
    ** Records the order of logout-related calls; any call after the session ended returns no provider material.
    *******************************************************************************/
   private class LogoutRepository : QQQRepository {
      val calls = mutableListOf<String>()
      var activeSession = ""
      var metaDataCalls = 0
      var nextSession = "session-1"
      var nextUserName = "scanner-b"
      var logoutFailure: Exception? = null
      var providerResponse: (String) -> LogoutResponseV1 = { redirect ->
         LogoutResponseV1(LogoutResponseV1.STATUS_LOGGED_OUT, nativeLogoutData = NativeLogoutData(ISSUER, "$ISSUER/end-session", redirect, "hint"))
      }

      override suspend fun getAuthenticationMetaData(): BaseAuthenticationMetaData = OAuth2AuthenticationMetaData(
         "oauth", values = OAuth2AuthenticationMetaData.Values(
            clientId = "client", scopes = "openid",
            nativeSessionLogin = OAuth2AuthenticationMetaData.NativeSessionLogin(
               OAuth2AuthenticationMetaData.SESSION_FLOW, "S256", ISSUER, "$ISSUER/.well-known/openid-configuration", listOf(REDIRECT), "login", "REQUIRED"
            ),
            nativeSessionLogout = OAuth2AuthenticationMetaData.NativeSessionLogout(OAuth2AuthenticationMetaData.LOGOUT_FLOW, listOf(REDIRECT))
         )
      )

      override suspend fun exchangeNativeSession(body: ManageSessionRequest): ManageSessionResponse =
         ManageSessionResponse(nextSession, mapOf("user" to mapOf("name" to nextUserName, "email" to "$nextUserName@example.invalid")))

      override suspend fun logout() {
         calls += "logout"
         activeSession = ""
         logoutFailure?.let { throw it }
      }

      override suspend fun logoutWithProvider(postLogoutRedirectUri: String): LogoutResponseV1? {
         calls += "logoutWithProvider"
         val material = if (activeSession.isBlank()) null else providerResponse(postLogoutRedirectUri)
         activeSession = ""
         logoutFailure?.let { throw it }
         return material
      }

      override fun setSessionUUID(sessionUUID: String) {
         activeSession = sessionUUID
      }

      override fun setEnvironment(environment: Environment) {}
      override suspend fun manageSession(body: ManageSessionRequest): ManageSessionResponse = error("Not used")
      override suspend fun getMetaData(frontendName: String, frontendVersion: String, applicationName: String, applicationVersion: String): QInstance { metaDataCalls++; return QInstance() }
      override suspend fun getProcessMetaData(processName: String): QProcessMetaData = error("Not used")
      override suspend fun processInit(processName: String, values: Map<String, Any?>, recordsParam: String?, recordIds: String?, filterJSON: String?, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processStep(processName: String, processUUID: String, stepName: String, values: Map<String, Any?>, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processJobStatus(processName: String, processUUID: String, jobUUID: String): ProcessStepResult = error("Not used")
      override fun getURI(path: String): String = error("Not used")
   }
}
