/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.viewmodel

import com.kingsrook.qqq.frontend.android.core.controllers.QQQRepository
import com.kingsrook.qqq.frontend.android.core.controllers.ServerLogoutException
import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.QInstance
import com.kingsrook.qqq.frontend.android.core.model.metadata.QProcessMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.Auth0AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.Auth0AuthenticationMetaDataValues
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.BaseAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.FullyAnonymousAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionRequest
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionResponse
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.TableBasedAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.processes.ProcessStepResult
import com.kingsrook.qqq.frontend.android.mobileapp.container.QAppContainer
import com.kingsrook.qqq.frontend.android.mobileapp.data.MockPreferencesDataStore
import com.kingsrook.qqq.frontend.android.mobileapp.data.TEST_CREDENTIAL_CIPHER
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.LogoutSurface
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LoginBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LogoutBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LogoutPhase
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.logoutSurface
import com.kingsrook.qqq.frontend.android.mobileapp.ui.horseshoe.auth0CompanySignOutAvailable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private const val AUTH0_SERVER = "https://auth0-server.example.invalid"

/*******************************************************************************
 ** B-9: legacy Auth0 provider logout uses the same explicit two-tier selection and awaited, confirmed Core logout
 ** gate as Android OAuth2. App sign-out never opens the provider logout.
 *******************************************************************************/
@OptIn(ExperimentalCoroutinesApi::class)
class Auth0CompanyLogoutTest {

   /*******************************************************************************
    ** Auth0 server fake whose logout can be held open and made to fail.
    *******************************************************************************/
   private class Auth0Repository(private val metadata: BaseAuthenticationMetaData = auth0Metadata) : QQQRepository {
      val calls = mutableListOf<String>()
      var logoutGate: CompletableDeferred<Unit>? = null
      var logoutFailure: Exception? = null
      var logoutCompleted = false
      private var number = 0

      override suspend fun getAuthenticationMetaData(): BaseAuthenticationMetaData = metadata
      override suspend fun loginWithPassword(username: String, password: String): ManageSessionResponse =
         ManageSessionResponse("auth0-session-${++number}")

      override suspend fun logout() {
         calls += "logout"
         logoutGate?.await()
         logoutFailure?.let { throw it }
         logoutCompleted = true
      }

      override fun setSessionUUID(sessionUUID: String) {}
      override fun setEnvironment(environment: Environment) {}
      override suspend fun manageSession(body: ManageSessionRequest): ManageSessionResponse = error("Not used")
      override suspend fun getMetaData(frontendName: String, frontendVersion: String, applicationName: String, applicationVersion: String) = QInstance()
      override suspend fun getProcessMetaData(processName: String): QProcessMetaData = error("Not used")
      override suspend fun processInit(processName: String, values: Map<String, Any?>, recordsParam: String?, recordIds: String?, filterJSON: String?, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processStep(processName: String, processUUID: String, stepName: String, values: Map<String, Any?>, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processJobStatus(processName: String, processUUID: String, jobUUID: String): ProcessStepResult = error("Not used")
      override fun getURI(path: String): String = error("Not used")
   }

   /*******************************************************************************
    ** A signed-in model on an Auth0 server.
    *******************************************************************************/
   private fun TestScope.signedIn(repository: Auth0Repository): QViewModel {
      QAppContainer.availableEnvironments = listOf(Environment("Auth0", AUTH0_SERVER))
      val model = QViewModel(repository, MockPreferencesDataStore(), TEST_CREDENTIAL_CIPHER)
      advanceUntilIdle()
      model.loginWithPassword("operator", "synthetic-password")
      advanceUntilIdle()
      assertTrue(model.isAuthenticated)
      repository.calls.clear()
      return model
   }

   /*******************************************************************************
    ** Run [block] with the test dispatcher as Main.
    *******************************************************************************/
   private fun withMain(block: suspend TestScope.() -> Unit) = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         block()
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** Ordinary app sign-out on an Auth0 server is the app tier: no provider gate can ever open.
    *******************************************************************************/
   @Test
   fun appSignOutNeverOpensTheProviderLogout() = withMain()
   {
      val repository = Auth0Repository()
      val model = signedIn(repository)
      model.requestLogout()
      val generation = model.companyLogoutGeneration
      assertFalse(model.auth0CompanyLogoutSelected)
      assertEquals(LogoutSurface.APP, logoutSurface(auth0Metadata, model.companyLogoutBinding, model.auth0CompanyLogoutSelected))
      model.logOut().join()
      assertEquals(listOf("logout"), repository.calls)
      assertFalse(model.logOutForAuth0CompanyLogout(generation))
      assertFalse(model.beginAuth0CompanyLogoutBrowser(generation))
      assertEquals(OAuth2LogoutPhase.IDLE, model.companyLogoutPhase)
      assertEquals(listOf("logout"), repository.calls)
   }

   /*******************************************************************************
    ** Company sign-out awaits Core's confirmation: no provider browser while the server logout is pending, exactly
    ** one after it is confirmed.
    *******************************************************************************/
   @Test
   fun companySignOutAwaitsConfirmedCoreLogoutBeforeTheProvider() = withMain()
   {
      val repository = Auth0Repository()
      val model = signedIn(repository)
      model.requestAuth0CompanyLogout()
      val generation = model.companyLogoutGeneration
      assertTrue(model.auth0CompanyLogoutSelected)
      assertEquals(OAuth2LogoutPhase.PREPARING, model.companyLogoutPhase)
      assertEquals(LogoutSurface.AUTH0_COMPANY, logoutSurface(auth0Metadata, model.companyLogoutBinding, model.auth0CompanyLogoutSelected))
      assertFalse("No provider logout before the Core logout", model.beginAuth0CompanyLogoutBrowser(generation))

      val gate = CompletableDeferred<Unit>().also { repository.logoutGate = it }
      val confirmed = async { model.logOutForAuth0CompanyLogout(generation) }
      runCurrent()
      assertEquals(listOf("logout"), repository.calls)
      assertFalse(confirmed.isCompleted)
      assertFalse("Never concurrently with the pending Core logout", model.beginAuth0CompanyLogoutBrowser(generation))

      gate.complete(Unit)
      advanceUntilIdle()
      assertTrue(repository.logoutCompleted)
      assertTrue(confirmed.await())
      assertTrue(model.beginAuth0CompanyLogoutBrowser(generation))
      assertEquals(OAuth2LogoutPhase.BROWSER, model.companyLogoutPhase)
      assertFalse("The provider logout opens once", model.beginAuth0CompanyLogoutBrowser(generation))
      model.finishAuth0CompanyLogout(generation, true)
      assertEquals(OAuth2LogoutPhase.FINISHED, model.companyLogoutPhase)
      assertTrue(model.logoutMessage.endsWith("Company sign-out completed."))
      model.finishAuth0CompanyLogout(generation, false)
      assertTrue("Finalized once", model.logoutMessage.endsWith("Company sign-out completed."))
   }

   /*******************************************************************************
    ** An unconfirmed server logout (error or timeout) starts no provider logout.
    *******************************************************************************/
   @Test
   fun unconfirmedCoreLogoutStartsNoProviderLogout() = withMain()
   {
      for (failure in listOf<Exception?>(ServerLogoutException(500, "Sign-out failed on the server (HTTP 500)."), null)) {
         val repository = Auth0Repository()
         val model = signedIn(repository)
         if (failure != null) repository.logoutFailure = failure
         else repository.logoutGate = CompletableDeferred()
         model.requestAuth0CompanyLogout()
         val generation = model.companyLogoutGeneration
         val confirmed = async { model.logOutForAuth0CompanyLogout(generation) }
         advanceUntilIdle()
         assertFalse(confirmed.await())
         assertFalse(model.beginAuth0CompanyLogoutBrowser(generation))
         assertFalse(model.isAuthenticated)
         model.finishAuth0CompanyLogout(generation, false)
         assertTrue(model.logoutMessage.contains("Company sign-out did not complete."))
         assertTrue(model.logoutMessage.contains("Server sign-out could not be confirmed."))
      }
   }

   /*******************************************************************************
    ** The tier exists only on an authenticated Auth0 server, and a stale generation can neither open nor finish it.
    *******************************************************************************/
   @Test
   fun selectionIsBoundToAuth0ServerAndGeneration() = withMain()
   {
      val oauth2 = Auth0Repository(oauth2Metadata)
      QAppContainer.availableEnvironments = listOf(Environment("OAuth2", AUTH0_SERVER))
      val oauth2Model = QViewModel(oauth2, MockPreferencesDataStore(), TEST_CREDENTIAL_CIPHER)
      advanceUntilIdle()
      oauth2Model.requestAuth0CompanyLogout()
      assertFalse(oauth2Model.auth0CompanyLogoutSelected)

      val repository = Auth0Repository()
      val model = signedIn(repository)
      model.requestAuth0CompanyLogout()
      val stale = model.companyLogoutGeneration
      assertTrue(model.logOutForAuth0CompanyLogout(stale))
      model.requestLogin()
      assertTrue("Log back in waits for the company tier to finish", model.auth0CompanyLogoutSelected)
      model.finishAuth0CompanyLogout(stale, false)
      val message = model.logoutMessage
      model.requestLogin()
      assertFalse(model.auth0CompanyLogoutSelected)
      assertFalse(model.isCurrentAuth0CompanyLogout(stale))
      assertFalse(model.beginAuth0CompanyLogoutBrowser(stale))
      model.finishAuth0CompanyLogout(stale, true)
      assertEquals("Late provider callbacks are ignored", message, model.logoutMessage)

      model.requestAuth0CompanyLogout()
      assertFalse("Signed out: no tier to select", model.auth0CompanyLogoutSelected)
   }

   /*******************************************************************************
    ** The routing rule and the host opt-in.
    *******************************************************************************/
   @Test
   fun logoutSurfaceRoutesOnlyExplicitSelectionsToProviderLogout() {
      val login = OAuth2LoginBinding(AUTH0_SERVER, "oauth", "https://idp.invalid", "https://idp.invalid/.well-known/openid-configuration", "client", "openid", "io.qrun.test://cb", "login", "REQUIRED")
      val binding = OAuth2LogoutBinding(login, "io.qrun.test://cb")
      assertEquals(LogoutSurface.OAUTH2_COMPANY, logoutSurface(oauth2Metadata, binding, false))
      assertEquals(LogoutSurface.APP, logoutSurface(oauth2Metadata, null, true))
      assertEquals(LogoutSurface.AUTH0_COMPANY, logoutSurface(auth0Metadata, null, true))
      assertEquals(LogoutSurface.APP, logoutSurface(auth0Metadata, null, false))
      assertEquals(LogoutSurface.APP, logoutSurface(TableBasedAuthenticationMetaData(), null, true))
      assertEquals(LogoutSurface.APP, logoutSurface(FullyAnonymousAuthenticationMetaData("anonymous"), null, true))
      assertTrue(auth0CompanySignOutAvailable(true, auth0Metadata))
      assertFalse(auth0CompanySignOutAvailable(false, auth0Metadata))
      assertFalse(auth0CompanySignOutAvailable(true, oauth2Metadata))
   }

   private companion object {
      val oauth2Metadata = OAuth2AuthenticationMetaData("oauth", values = OAuth2AuthenticationMetaData.Values(clientId = "client", scopes = "openid"))
      val auth0Metadata = Auth0AuthenticationMetaData("Auth0", Auth0AuthenticationMetaDataValues("https://tenant.example.invalid", "client", "audience"))
   }
}
