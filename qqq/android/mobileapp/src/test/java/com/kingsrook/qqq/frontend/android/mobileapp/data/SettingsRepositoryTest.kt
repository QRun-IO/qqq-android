/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kingsrook.qqq.frontend.android.core.model.Environment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.GeneralSecurityException
import java.util.Base64

/*******************************************************************************
 ** B-5: operator session and identity are stored only as AES-256-GCM ciphertext, legacy plaintext migrates away,
 ** and sign-out removes both in one transaction without touching independently managed preferences.
 *******************************************************************************/
class SettingsRepositoryTest {
   @get:Rule
   val folder = TemporaryFolder()

   private val session = "synthetic-operator-session-0123456789"
   private val fullName = "Synthetic Operator Name"
   private val deviceEnrollmentKey = stringPreferencesKey("device_enrollment_id")

   /*******************************************************************************
    ** Records every snapshot ever written, so an intermediate plaintext write cannot hide behind a later one.
    *******************************************************************************/
   private class RecordingStore(initial: Preferences = preferencesOf()) : DataStore<Preferences> {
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
    ** A cipher whose every operation fails, like an unavailable or invalidated Keystore key.
    *******************************************************************************/
   private object BrokenCipher : CredentialCipher {
      override fun encrypt(plaintext: ByteArray, associatedData: ByteArray): ByteArray = throw GeneralSecurityException("unavailable")
      override fun decrypt(sealed: ByteArray, associatedData: ByteArray): ByteArray = throw GeneralSecurityException("unavailable")
   }

   /*******************************************************************************
    ** No snapshot may contain either plaintext credential or a legacy plaintext key.
    *******************************************************************************/
   private fun assertNoPlaintext(snapshots: List<Preferences>) {
      for (snapshot in snapshots) {
         assertFalse(snapshot.toString(), snapshot.toString().contains(session))
         assertFalse(snapshot.toString(), snapshot.toString().contains(fullName))
         assertNull(snapshot[SESSION_UUID_KEY])
         assertNull(snapshot[SESSION_USER_FULL_NAME_KEY])
      }
   }

   /*******************************************************************************
    ** Round trip through the real AES-GCM path; only ciphertext is ever written.
    *******************************************************************************/
   @Test
   fun operatorCredentialsAreOnlyEverWrittenAsCiphertext() = runBlocking()
   {
      val store = RecordingStore()
      val settings = SettingsRepository(store, softwareCredentialCipher())
      settings.setSessionUUID(session)
      settings.setSessionUserFullName(fullName)
      assertEquals(session, settings.getSessionUUID())
      assertEquals(fullName, settings.getSessionUserFullName())
      assertTrue(store.written.isNotEmpty())
      assertNoPlaintext(store.written)
      val first = store.preferences[ENCRYPTED_SESSION_UUID_KEY]
      assertNotNull(first)
      assertNotNull(store.preferences[ENCRYPTED_SESSION_USER_FULL_NAME_KEY])
      settings.setSessionUUID(session)
      assertNotEquals("A fresh IV per write", first, store.preferences[ENCRYPTED_SESSION_UUID_KEY])
   }

   /*******************************************************************************
    ** The on-disk DataStore file never contains the plaintext, before or after sign-out.
    *******************************************************************************/
   @Test
   fun fileBackedStoreNeverContainsPlaintextBytes() = runBlocking()
   {
      val file = folder.root.resolve("session-test.preferences_pb")
      val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
      try {
         val store = PreferenceDataStoreFactory.create(scope = scope) { file }
         val settings = SettingsRepository(store, softwareCredentialCipher())
         settings.setSessionUUID(session)
         settings.setSessionUserFullName(fullName)
         settings.setEnvironment(Environment("Test", "https://example.invalid"))
         assertEquals(session, settings.getSessionUUID())
         val bytes = String(file.readBytes(), Charsets.ISO_8859_1)
         assertFalse(bytes.contains(session))
         assertFalse(bytes.contains(fullName))
         assertTrue(bytes.contains(ENCRYPTED_SESSION_UUID_KEY.name))
         settings.clearOperatorSession()
         val cleared = String(file.readBytes(), Charsets.ISO_8859_1)
         assertFalse(cleared.contains(ENCRYPTED_SESSION_UUID_KEY.name))
         assertFalse(cleared.contains(ENCRYPTED_SESSION_USER_FULL_NAME_KEY.name))
         assertTrue(cleared.contains(ENVIRONMENT_JSON_KEY.name))
      } finally {
         scope.cancel()
      }
   }

   /*******************************************************************************
    ** Reading migrates every legacy plaintext value in one transaction and removes the plaintext keys.
    *******************************************************************************/
   @Test
   fun legacyPlaintextMigratesOnReadAndPlaintextKeysAreRemoved() = runBlocking()
   {
      val store = RecordingStore(
         preferencesOf(SESSION_UUID_KEY to session, SESSION_USER_FULL_NAME_KEY to fullName, deviceEnrollmentKey to "device-1")
      )
      val cipher = softwareCredentialCipher()
      val settings = SettingsRepository(store, cipher)
      assertEquals(session, settings.getSessionUUID())
      assertEquals(1, store.written.size)
      assertNoPlaintext(store.written)
      assertEquals("device-1", store.preferences[deviceEnrollmentKey])
      assertEquals(fullName, settings.getSessionUserFullName())
      assertEquals("Migration happens once", 1, store.written.size)
      val opened = cipher.decrypt(
         Base64.getDecoder().decode(store.preferences[ENCRYPTED_SESSION_UUID_KEY]), ENCRYPTED_SESSION_UUID_KEY.name.toByteArray()
      )
      assertArrayEquals(session.toByteArray(), opened)
   }

   /*******************************************************************************
    ** Writing one credential migrates the other legacy value too; empty legacy values are simply dropped, and an
    ** existing encrypted value wins over a stale legacy one.
    *******************************************************************************/
   @Test
   fun legacyPlaintextMigratesOnWrite() = runBlocking()
   {
      val store = RecordingStore(preferencesOf(SESSION_USER_FULL_NAME_KEY to fullName, SESSION_UUID_KEY to ""))
      val cipher = softwareCredentialCipher()
      val settings = SettingsRepository(store, cipher)
      settings.setSessionUUID(session)
      assertNoPlaintext(store.written)
      assertEquals(fullName, settings.getSessionUserFullName())
      assertEquals(session, settings.getSessionUUID())

      val stale = RecordingStore(store.preferences.toMutablePreferences().apply { this[SESSION_UUID_KEY] = "stale-legacy-session" })
      val reread = SettingsRepository(stale, cipher)
      assertEquals(session, reread.getSessionUUID())
      assertNull(stale.preferences[SESSION_UUID_KEY])
   }

   /*******************************************************************************
    ** When the Keystore cannot seal, migration drops the plaintext (fail closed) instead of keeping it.
    *******************************************************************************/
   @Test
   fun migrationWithAnUnavailableCipherDropsPlaintext() = runBlocking()
   {
      val store = RecordingStore(preferencesOf(SESSION_UUID_KEY to session, SESSION_USER_FULL_NAME_KEY to fullName))
      val settings = SettingsRepository(store, BrokenCipher)
      assertEquals("", settings.getSessionUUID())
      assertEquals("", settings.getSessionUserFullName())
      assertNoPlaintext(store.written)
      assertTrue(store.preferences.asMap().isEmpty())
   }

   /*******************************************************************************
    ** A write that cannot be sealed persists nothing, removes the older value, and reports a secret-free error.
    *******************************************************************************/
   @Test
   fun writeWithAnUnavailableCipherPersistsNothing() = runBlocking()
   {
      val store = RecordingStore()
      SettingsRepository(store, softwareCredentialCipher()).setSessionUUID("older-session")
      try {
         SettingsRepository(store, BrokenCipher).setSessionUUID(session)
         fail("Sealing failure must be reported")
      } catch (exception: CredentialStorageException) {
         assertFalse(exception.toString().contains(session))
      }
      assertNoPlaintext(store.written)
      assertNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
   }

   /*******************************************************************************
    ** Tampered, truncated, relocated or foreign-key ciphertext fails closed and is removed.
    *******************************************************************************/
   @Test
   fun unreadableCiphertextFailsClosedAndIsRemoved() = runBlocking()
   {
      val cipher = softwareCredentialCipher()
      val store = RecordingStore()
      val settings = SettingsRepository(store, cipher)
      settings.setSessionUUID(session)
      settings.setSessionUserFullName(fullName)
      val sealedSession = Base64.getDecoder().decode(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
      val sealedName = store.preferences[ENCRYPTED_SESSION_USER_FULL_NAME_KEY]!!

      val tampered = sealedSession.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
      for (value in listOf(
         Base64.getEncoder().encodeToString(tampered), Base64.getEncoder().encodeToString(sealedSession.copyOf(10)),
         "not base64 !!", sealedName
      )) {
         store.preferences = store.preferences.toMutablePreferences().apply { this[ENCRYPTED_SESSION_UUID_KEY] = value }
         assertEquals(value, "", settings.getSessionUUID())
         assertNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
      }

      settings.setSessionUUID(session)
      assertEquals("A lost or different Keystore key cannot open the value", "", SettingsRepository(store, softwareCredentialCipher()).getSessionUUID())
      assertNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
   }

   /*******************************************************************************
    ** Sign-out is ONE transaction that removes session and identity (encrypted and legacy) and nothing else.
    *******************************************************************************/
   @Test
   fun clearOperatorSessionIsAtomicAndPreservesDeviceEnrollment() = runBlocking()
   {
      val store = RecordingStore(preferencesOf(deviceEnrollmentKey to "device-1"))
      val settings = SettingsRepository(store, softwareCredentialCipher())
      settings.setEnvironment(Environment("Test", "https://example.invalid"))
      settings.setSessionUUID(session)
      settings.setSessionUserFullName(fullName)
      val legacyLeftover = store.preferences.toMutablePreferences().apply { this[SESSION_USER_FULL_NAME_KEY] = "leftover" }
      store.preferences = legacyLeftover
      val before = store.written.size
      settings.clearOperatorSession()
      assertEquals("Exactly one transaction", before + 1, store.written.size)
      OPERATOR_CREDENTIAL_KEYS.forEach { assertNull(it.name, store.preferences[it]) }
      assertEquals("device-1", store.preferences[deviceEnrollmentKey])
      assertEquals("https://example.invalid", settings.getEnvironment()?.baseUrl)
      assertEquals("", settings.getSessionUUID())
      assertEquals("", settings.getSessionUserFullName())
   }

   /*******************************************************************************
    ** Empty values remove the encrypted key instead of storing an empty ciphertext.
    *******************************************************************************/
   @Test
   fun emptyValuesRemoveTheKey() = runBlocking()
   {
      val store = RecordingStore()
      val settings = SettingsRepository(store, softwareCredentialCipher())
      settings.setSessionUUID(session)
      settings.setSessionUUID("")
      assertNull(store.preferences[ENCRYPTED_SESSION_UUID_KEY])
      store.edit { it[deviceEnrollmentKey] = "device-1" }
      settings.setSessionUserFullName("")
      assertEquals("device-1", store.preferences[deviceEnrollmentKey])
   }

   /*******************************************************************************
    ** The AES-GCM format: versioned, IV-prefixed, authenticated over both ciphertext and associated data.
    *******************************************************************************/
   @Test
   fun aesGcmCipherAuthenticatesCiphertextAndAssociatedData() {
      val cipher = softwareCredentialCipher()
      val aad = "field".toByteArray()
      val sealed = cipher.encrypt("secret".toByteArray(), aad)
      assertEquals(AesGcmCredentialCipher.FORMAT_VERSION, sealed[0])
      assertEquals(1 + AesGcmCredentialCipher.IV_BYTES + "secret".length + AesGcmCredentialCipher.TAG_BITS / 8, sealed.size)
      assertArrayEquals("secret".toByteArray(), cipher.decrypt(sealed, aad))
      assertFalse(sealed.copyOf().contentEquals(cipher.encrypt("secret".toByteArray(), aad)))
      val failures = listOf(
         { cipher.decrypt(sealed, "other".toByteArray()) },
         { cipher.decrypt(sealed.copyOf().also { it[0] = 2 }, aad) },
         { cipher.decrypt(sealed.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() }, aad) },
         { cipher.decrypt(sealed.copyOf(12), aad) },
         { softwareCredentialCipher().decrypt(sealed, aad) },
      )
      failures.forEachIndexed { index, attempt ->
         try {
            attempt()
            fail("Case $index must fail authentication")
         } catch (expected: GeneralSecurityException) {
         }
      }
   }
}
