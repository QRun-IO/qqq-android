/*
 * SPDX-License-Identifier: Apache-2.0
 * QQQ - Low-code Application Framework for Engineers.
 * Copyright (C) 2024-2024.  Kingsrook, LLC
 * 651 N Broad St Ste 205 # 6917 | Middletown DE 19709 | United States
 * contact@kingsrook.com
 * https://github.com/Kingsrook/
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.kingsrook.qqq.frontend.android.mobileapp.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.kingsrook.qqq.frontend.android.core.model.Environment
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Base64


/*******************************************************************************
 ** Legacy plaintext keys (before B-5). They are only ever read for migration and removed; never written.
 *******************************************************************************/
val SESSION_UUID_KEY = stringPreferencesKey("session_uuid")
val SESSION_USER_FULL_NAME_KEY = stringPreferencesKey("session_user_full_name")

/*******************************************************************************
 ** AES-256-GCM sealed operator credentials (Base64). The key name is also the ciphertext's associated data.
 *******************************************************************************/
val ENCRYPTED_SESSION_UUID_KEY = stringPreferencesKey("session_uuid_enc_v1")
val ENCRYPTED_SESSION_USER_FULL_NAME_KEY = stringPreferencesKey("session_user_full_name_enc_v1")

val ENVIRONMENT_JSON_KEY = stringPreferencesKey("environment_json")

/*******************************************************************************
 ** Every operator-credential key, plaintext legacy and encrypted, removed together on sign-out.
 *******************************************************************************/
val OPERATOR_CREDENTIAL_KEYS: List<Preferences.Key<String>> =
   listOf(ENCRYPTED_SESSION_UUID_KEY, ENCRYPTED_SESSION_USER_FULL_NAME_KEY, SESSION_UUID_KEY, SESSION_USER_FULL_NAME_KEY)

/*******************************************************************************
 ** An operator credential could not be sealed. Nothing was persisted for it (and any older value was removed), so
 ** the session simply does not survive a restart. Carries no credential content.
 *******************************************************************************/
class CredentialStorageException(cause: Throwable) : Exception("Operator credentials could not be stored securely.", cause)

/*******************************************************************************
 ** Preferences for one host. Operator session and identity are stored only as authenticated ciphertext under
 ** [cipher]; legacy plaintext values are migrated on first read or write and their keys removed. Other
 ** preferences (environment, and anything a host manages independently such as device enrollment) are never
 ** touched by operator-credential writes or sign-out.
 *******************************************************************************/
class SettingsRepository(
   private val dataStore: DataStore<Preferences>,
   private val cipher: CredentialCipher = androidKeystoreCredentialCipher(),
) {

   /*******************************************************************************
    ** The stored operator session, or "" when none (or when it cannot be opened, which fails closed).
    *******************************************************************************/
   suspend fun getSessionUUID(): String = readOperatorValue(ENCRYPTED_SESSION_UUID_KEY, SESSION_UUID_KEY)

   /*******************************************************************************
    ** Seal and store the operator session; "" removes it.
    *******************************************************************************/
   suspend fun setSessionUUID(sessionUUID: String) = writeOperatorValue(ENCRYPTED_SESSION_UUID_KEY, SESSION_UUID_KEY, sessionUUID)

   /*******************************************************************************
    ** The stored operator display name, or "" when none.
    *******************************************************************************/
   suspend fun getSessionUserFullName(): String = readOperatorValue(ENCRYPTED_SESSION_USER_FULL_NAME_KEY, SESSION_USER_FULL_NAME_KEY)

   /*******************************************************************************
    ** Seal and store the operator display name; "" removes it.
    *******************************************************************************/
   suspend fun setSessionUserFullName(value: String) =
      writeOperatorValue(ENCRYPTED_SESSION_USER_FULL_NAME_KEY, SESSION_USER_FULL_NAME_KEY, value)

   /*******************************************************************************
    ** Sign-out: remove the operator session and identity (encrypted and any legacy plaintext) in ONE DataStore
    ** transaction, so no restart can observe one without the other. Nothing else in the store is changed.
    *******************************************************************************/
   suspend fun clearOperatorSession() {
      dataStore.edit { preferences -> OPERATOR_CREDENTIAL_KEYS.forEach { preferences.remove(it) } }
   }

   /*******************************************************************************
    ** Read one sealed value, first migrating every legacy plaintext operator value.
    *******************************************************************************/
   private suspend fun readOperatorValue(encryptedKey: Preferences.Key<String>, legacyKey: Preferences.Key<String>): String {
      val preferences = if (hasLegacyPlaintext(dataStore.data.first())) migrateLegacyPlaintext() else dataStore.data.first()
      val sealed = preferences[encryptedKey] ?: return ""
      val opened = open(encryptedKey, sealed)
      if (opened == null) {
         // Fail closed: an unreadable credential (lost key, tampering) is removed, never retried or exposed.
         dataStore.edit { it.remove(encryptedKey); it.remove(legacyKey) }
         return ""
      }
      return opened
   }

   /*******************************************************************************
    ** Seal outside the transaction, then store the ciphertext and drop the legacy plaintext key atomically. When
    ** sealing fails, the key's older value is removed and a [CredentialStorageException] is thrown.
    *******************************************************************************/
   private suspend fun writeOperatorValue(encryptedKey: Preferences.Key<String>, legacyKey: Preferences.Key<String>, value: String) {
      val sealed = if (value.isEmpty()) null else try {
         seal(encryptedKey, value)
      } catch (exception: Exception) {
         dataStore.edit { it.remove(encryptedKey); it.remove(legacyKey) }
         throw CredentialStorageException(exception)
      }
      dataStore.edit { preferences ->
         migrateInto(preferences)
         preferences.remove(legacyKey)
         if (sealed == null) preferences.remove(encryptedKey) else preferences[encryptedKey] = sealed
      }
   }

   /*******************************************************************************
    ** Convert every legacy plaintext operator value in one transaction.
    *******************************************************************************/
   private suspend fun migrateLegacyPlaintext(): Preferences = dataStore.edit { migrateInto(it) }

   /*******************************************************************************
    ** Inside a transaction: seal each legacy value that has no encrypted replacement yet, then remove every legacy
    ** key. A value that cannot be sealed is dropped rather than left in plaintext (the operator signs in again).
    *******************************************************************************/
   private fun migrateInto(preferences: MutablePreferences) {
      for ((encryptedKey, legacyKey) in LEGACY_MIGRATIONS) {
         val legacy = preferences[legacyKey] ?: continue
         preferences.remove(legacyKey)
         if (legacy.isEmpty() || preferences[encryptedKey] != null) continue
         try {
            preferences[encryptedKey] = seal(encryptedKey, legacy)
         } catch (exception: Exception) { /* Never keep plaintext; the credential is simply not resumed. */
         }
      }
   }

   /*******************************************************************************
    ** Whether any legacy plaintext operator key is still present.
    *******************************************************************************/
   private fun hasLegacyPlaintext(preferences: Preferences) = LEGACY_MIGRATIONS.any { (_, legacyKey) -> preferences[legacyKey] != null }

   /*******************************************************************************
    ** AES-GCM seal bound to the preference name, Base64 encoded for the string preference.
    *******************************************************************************/
   private fun seal(key: Preferences.Key<String>, value: String): String =
      Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8), key.name.toByteArray(Charsets.UTF_8)))

   /*******************************************************************************
    ** The opened value, or null when it is malformed or fails authentication.
    *******************************************************************************/
   private fun open(key: Preferences.Key<String>, sealed: String): String? = try {
      String(cipher.decrypt(Base64.getDecoder().decode(sealed), key.name.toByteArray(Charsets.UTF_8)), Charsets.UTF_8)
   } catch (exception: Exception) {
      null
   }

   /*******************************************************************************
    *******************************************************************************/
   suspend fun getEnvironment(): Environment? {
      val environmentJsonString = (dataStore.data.first()[ENVIRONMENT_JSON_KEY] ?: "")
      if (environmentJsonString == "") {
         return null
      }

      return Json.decodeFromString(environmentJsonString)
   }

   /*******************************************************************************
    *******************************************************************************/
   suspend fun setEnvironment(value: Environment) {
      dataStore.edit { preferences ->
         preferences[ENVIRONMENT_JSON_KEY] = Json.encodeToString(value)
      }
   }

   /*******************************************************************************
    ** Encrypted key paired with the legacy plaintext key it replaces.
    *******************************************************************************/
   private companion object {
      val LEGACY_MIGRATIONS = listOf(
         ENCRYPTED_SESSION_UUID_KEY to SESSION_UUID_KEY,
         ENCRYPTED_SESSION_USER_FULL_NAME_KEY to SESSION_USER_FULL_NAME_KEY,
      )
   }
}
