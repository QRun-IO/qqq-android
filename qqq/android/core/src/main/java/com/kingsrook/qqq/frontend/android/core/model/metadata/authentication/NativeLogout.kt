/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.model.metadata.authentication

import kotlinx.serialization.Serializable

/*******************************************************************************
 ** An explicit request for optional provider logout; ordinary logout retains its existing contract.
 *******************************************************************************/
@Serializable
data class NativeLogoutRequest(val nativeLogout: NativeLogout)

/*******************************************************************************
 ** Send only the explicitly selected registered callback when requesting company sign-out.
 *******************************************************************************/
@Serializable
data class NativeLogout(val postLogoutRedirectUri: String)

/*******************************************************************************
 ** Core `LogoutResponseV1` (UI API 1.14.0): `status` is `LOGGED_OUT` once the server session is invalidated (a failed
 ** invalidation is a 5xx, never a 200); `endSessionUrl` is the provider's browser logout URL for a company / switch-user
 ** sign-out; `nativeLogoutData` is the 1.10 native provider-logout material. Every field is optional: servers before
 ** 1.14.0 omit `status` and `endSessionUrl`, and null fields are omitted on the wire.
 ** Secret-bearing response: deliberately no data-class toString/copy/component methods.
 *******************************************************************************/
@Serializable
class LogoutResponseV1(
   val status: String? = null, val endSessionUrl: String? = null,
   val nativeLogoutData: NativeLogoutData? = null
) {
   /*******************************************************************************
    ** A response that names a status must name `LOGGED_OUT`; an absent status is an older server's plain 200.
    *******************************************************************************/
   val confirmsLoggedOut: Boolean get() = status == null || status == STATUS_LOGGED_OUT

   /*******************************************************************************
    ** Wire constants shared with Core's `LogoutOutputInterface`.
    *******************************************************************************/
   companion object {
      const val STATUS_LOGGED_OUT = "LOGGED_OUT"
   }
}

/*******************************************************************************
 ** Source-compatible name for the 1.10 response; it is the same Core `LogoutResponseV1` body.
 *******************************************************************************/
typealias NativeLogoutResponse = LogoutResponseV1

/*******************************************************************************
 ** Only an `https` URL, or `http` on a loopback host (local development), with a host and no user-info may be handed
 ** to an external browser or Custom Tab after logout. Anything else (custom schemes, `javascript:`, `file:`, `intent:`,
 ** cleartext to a remote host, credentials in the authority) is refused.
 *******************************************************************************/
fun isSafeLogoutBrowserUrl(value: String?): Boolean = value != null && value.length <= 8192 && runCatching {
   val uri = java.net.URI(value)
   val scheme = uri.scheme?.lowercase()
   val host = uri.host?.lowercase()?.removePrefix("[")?.removeSuffix("]")
   uri.isAbsolute && !uri.isOpaque && uri.rawUserInfo == null && !host.isNullOrBlank() &&
      (scheme == "https" || scheme == "http" && (host == "localhost" || host == "::1" || host == "0:0:0:0:0:0:0:1" || host.startsWith("127.")))
}.getOrDefault(false)

/*******************************************************************************
 ** Transient original ID-token hint. Never use its claims as identity or persist/log this object.
 *******************************************************************************/
@Serializable
class NativeLogoutData(
   val issuer: String, val endSessionEndpoint: String,
   val postLogoutRedirectUri: String, val idTokenHint: String
)
