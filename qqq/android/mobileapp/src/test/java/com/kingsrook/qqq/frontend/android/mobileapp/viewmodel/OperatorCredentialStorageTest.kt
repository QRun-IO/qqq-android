/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.viewmodel

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kingsrook.qqq.frontend.android.core.controllers.QQQRepository
import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.QInstance
import com.kingsrook.qqq.frontend.android.core.model.metadata.QProcessMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.BaseAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionRequest
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionResponse
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.TableBasedAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.processes.ProcessStepResult
import com.kingsrook.qqq.frontend.android.mobileapp.container.QAppContainer
import com.kingsrook.qqq.frontend.android.mobileapp.data.ENCRYPTED_SESSION_USER_FULL_NAME_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.ENCRYPTED_SESSION_UUID_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.SESSION_USER_FULL_NAME_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.SESSION_UUID_KEY
import com.kingsrook.qqq.frontend.android.mobileapp.data.softwareCredentialCipher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*******************************************************************************
 ** B-5 through the real ViewModel lifecycle: sign-in, restart, legacy migration and sign-out never write plaintext
 ** operator credentials, and sign-out clears session and identity together without touching device enrollment.
 *******************************************************************************/
@OptIn(ExperimentalCoroutinesApi::class)
class OperatorCredentialStorageTest {
   private val deviceEnrollmentKey = stringPreferencesKey("device_enrollment_id")

   /*******************************************************************************
    ** Records every written snapshot.
    *******************************************************************************/
   private class RecordingStore(initial: Preferences) : DataStore<Preferences> {
      var preferences: Preferences = initial
      val written = mutableListOf<Preferences>()
      override val data: Flow<Preferences> get() = flowOf(preferences)

      /*******************************************************************************
       ** Apply and record one transaction.
       *******************************************************************************/
      override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
         preferences = transform(preferences)
         written += preferences
         return preferences
      }
   }

   /*******************************************************************************
    ** Password sign-in server that accepts any stored session.
    *******************************************************************************/
   private class PasswordRepository : QQQRepository {
      var metaDataCalls = 0
      override suspend fun getAuthenticationMetaData(): BaseAuthenticationMetaData = TableBasedAuthenticationMetaData()
      override suspend fun loginWithPassword(username: String, password: String) =
         ManageSessionResponse("plain-session-canary-0123456789")

      override fun setSessionUUID(sessionUUID: String) {}
      override fun setEnvironment(environment: Environment) {}
      override suspend fun manageSession(body: ManageSessionRequest): ManageSessionResponse = error("Not used")
      override suspend fun getMetaData(frontendName: String, frontendVersion: String, applicationName: String, applicationVersion: String): QInstance {
         metaDataCalls++; return QInstance()
      }

      override suspend fun getProcessMetaData(processName: String): QProcessMetaData = error("Not used")
      override suspend fun processInit(processName: String, values: Map<String, Any?>, recordsParam: String?, recordIds: String?, filterJSON: String?, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processStep(processName: String, processUUID: String, stepName: String, values: Map<String, Any?>, stepTimeoutMillis: Int?): ProcessStepResult = error("Not used")
      override suspend fun processJobStatus(processName: String, processUUID: String, jobUUID: String): ProcessStepResult = error("Not used")
      override fun getURI(path: String): String = error("Not used")
   }

   /*******************************************************************************
    ** No written snapshot may hold a plaintext operator credential.
    *******************************************************************************/
   private fun assertNoPlaintext(store: RecordingStore, vararg secrets: String) {
      for (snapshot in store.written) {
         secrets.forEach { assertFalse(snapshot.toString(), snapshot.toString().contains(it)) }
         assertNull(snapshot[SESSION_UUID_KEY])
         assertNull(snapshot[SESSION_USER_FULL_NAME_KEY])
      }
   }

   /*******************************************************************************
    ** Sign-in persists only ciphertext, a restart resumes it, and sign-out removes session and identity in a
    ** single transaction while preserving device enrollment.
    *******************************************************************************/
   @Test
   fun signInRestartAndSignOutNeverPersistPlaintext() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         QAppContainer.availableEnvironments = listOf(Environment("Test", "https://example.invalid"))
         val cipher = softwareCredentialCipher()
         val store = RecordingStore(preferencesOf(deviceEnrollmentKey to "device-1"))
         val model = QViewModel(PasswordRepository(), store, cipher)
         advanceUntilIdle()
         model.loginWithPassword("Operator Canary Name", "synthetic-password")
         advanceUntilIdle()
         assertTrue(model.isAuthenticated)
         assertNotNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
         assertNotNull(store.preferences[ENCRYPTED_SESSION_USER_FULL_NAME_KEY])

         val restartedRepository = PasswordRepository()
         val restarted = QViewModel(restartedRepository, store, cipher)
         advanceUntilIdle()
         assertTrue(restarted.isAuthenticated)
         assertEquals("plain-session-canary-0123456789", restarted.sessionUUID)
         assertEquals("Operator Canary Name", restarted.sessionUserFullName)

         restarted.requestLogout()
         val before = store.written.size
         restarted.logOut().join()
         advanceUntilIdle()
         val logoutWrites = store.written.drop(before)
         assertTrue(logoutWrites.isNotEmpty())
         for (snapshot in logoutWrites) {
            // Atomic: never one credential without the other.
            assertNull(snapshot[ENCRYPTED_SESSION_UUID_KEY])
            assertNull(snapshot[ENCRYPTED_SESSION_USER_FULL_NAME_KEY])
            assertEquals("device-1", snapshot[deviceEnrollmentKey])
         }
         assertNoPlaintext(store, "plain-session-canary-0123456789", "Operator Canary Name")
      } finally {
         Dispatchers.resetMain()
      }
   }

   /*******************************************************************************
    ** A pre-B-5 install with plaintext values resumes its session after migrating it to ciphertext.
    *******************************************************************************/
   @Test
   fun legacyPlaintextSessionMigratesOnStartup() = runTest()
   {
      Dispatchers.setMain(StandardTestDispatcher(testScheduler))
      try {
         QAppContainer.availableEnvironments = listOf(Environment("Test", "https://example.invalid"))
         val store = RecordingStore(
            preferencesOf(SESSION_UUID_KEY to "legacy-session-canary", SESSION_USER_FULL_NAME_KEY to "Legacy Canary", deviceEnrollmentKey to "device-1")
         )
         val repository = PasswordRepository()
         val model = QViewModel(repository, store, softwareCredentialCipher())
         advanceUntilIdle()
         assertTrue(model.isAuthenticated)
         assertEquals("legacy-session-canary", model.sessionUUID)
         assertEquals("Legacy Canary", model.sessionUserFullName)
         assertNoPlaintext(store, "legacy-session-canary", "Legacy Canary")
         assertNull(store.preferences[SESSION_UUID_KEY])
         assertNotNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
         assertEquals("device-1", store.preferences[deviceEnrollmentKey])
      } finally {
         Dispatchers.resetMain()
      }
   }
}
