/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.data

import java.security.SecureRandom
import javax.crypto.spec.SecretKeySpec

/*******************************************************************************
 ** A fresh random AES-256 software key: the production [AesGcmCredentialCipher] path minus Android Keystore.
 *******************************************************************************/
fun softwareCredentialCipher(): AesGcmCredentialCipher {
   val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "AES")
   return AesGcmCredentialCipher { key }
}

/*******************************************************************************
 ** Shared JVM-test cipher for ViewModels constructed without an Android Keystore.
 *******************************************************************************/
val TEST_CREDENTIAL_CIPHER: CredentialCipher = softwareCredentialCipher()
