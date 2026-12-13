/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication

import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.NativeLogoutData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.isSafeLogoutBrowserUrl

/*******************************************************************************
 ** Track optional company sign-out independently from ordinary local session invalidation.
 *******************************************************************************/
enum class OAuth2LogoutPhase { IDLE, PREPARING, BROWSER, FINISHED }

/*******************************************************************************
 ** Contains public configuration only; login registration alone never authorizes a logout callback.
 *******************************************************************************/
data class OAuth2LogoutBinding(val login: OAuth2LoginBinding, val postLogoutRedirectUri: String)

/*******************************************************************************
 ** An optional explicit capability, independent of the host's choice of when to invoke it.
 *******************************************************************************/
fun oauth2LogoutBinding(metadata: OAuth2AuthenticationMetaData, server: String, packageName: String): OAuth2LogoutBinding? {
   val login = oauth2LoginBinding(metadata, server, packageName) ?: return null
   val logout = metadata.values.nativeSessionLogout ?: return null
   if (logout.flow != OAuth2AuthenticationMetaData.LOGOUT_FLOW || login.redirectUri !in logout.postLogoutRedirectUris) return null
   return OAuth2LogoutBinding(login, login.redirectUri)
}

/*******************************************************************************
 ** Compare the server response to independent discovery and the originally selected server/provider.
 *******************************************************************************/
fun validOAuth2LogoutData(
   data: NativeLogoutData, binding: OAuth2LogoutBinding,
   discoveryIssuer: String?, discoveryEndSessionEndpoint: String?
): Boolean =
   data.issuer == binding.login.issuer && discoveryIssuer == binding.login.issuer &&
      data.endSessionEndpoint == discoveryEndSessionEndpoint && isOAuth2HttpsUrl(data.endSessionEndpoint) &&
      data.postLogoutRedirectUri == binding.postLogoutRedirectUri && data.idTokenHint.isNotBlank() &&
      data.idTokenHint.length <= 32768 && data.idTokenHint.none { it.isWhitespace() || it.isISOControl() }

/*******************************************************************************
 ** Fallback when a confirmed company sign-out returned no `nativeLogoutData` (an older session without retained
 ** provider material): use the OIDC discovery `end_session_endpoint` of the bound issuer, without an ID-token hint.
 ** Core's 1.14.0 `endSessionUrl`, when present, must be a browser-safe URL (https, or http on loopback) naming the
 ** same endpoint as discovery (scheme, host, port and path); a server and a provider that disagree get no browser.
 ** Returns the endpoint to open, or null to finish without a provider step.
 *******************************************************************************/
fun oauth2EndSessionFallbackEndpoint(
   endSessionUrl: String?, binding: OAuth2LogoutBinding,
   discoveryIssuer: String?, discoveryEndSessionEndpoint: String?
): String? {
   if (discoveryIssuer != binding.login.issuer || discoveryEndSessionEndpoint == null) return null
   if (!isOAuth2HttpsUrl(discoveryEndSessionEndpoint) || !isSafeLogoutBrowserUrl(discoveryEndSessionEndpoint)) return null
   if (endSessionUrl != null && (!isSafeLogoutBrowserUrl(endSessionUrl) || !sameEndpoint(endSessionUrl, discoveryEndSessionEndpoint))) return null
   return discoveryEndSessionEndpoint
}

/*******************************************************************************
 ** Same scheme, host, port and path; the query (client_id, post_logout_redirect_uri) may differ.
 *******************************************************************************/
private fun sameEndpoint(a: String, b: String): Boolean = runCatching {
   val x = java.net.URI(a)
   val y = java.net.URI(b)
   fun port(uri: java.net.URI) = if (uri.port == -1) (if (uri.scheme.equals("https", true)) 443 else 80) else uri.port
   x.scheme.equals(y.scheme, true) && x.host.equals(y.host, true) && port(x) == port(y) &&
      x.rawPath.orEmpty().trimEnd('/') == y.rawPath.orEmpty().trimEnd('/')
}.getOrDefault(false)

/*******************************************************************************
 ** Single-use state-only completion. No token or provider hint is retained here or in saved state.
 *******************************************************************************/
class OAuth2LogoutAttempt(private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 }) {
   /*******************************************************************************
    ** Retain only public binding and single-use state for the current end-session response.
    *******************************************************************************/
   private class Pending(val binding: OAuth2LogoutBinding, val endpoint: String, val state: String, val startedAt: Long)

   private var pending: Pending? = null

   /*******************************************************************************
    ** Bind a fresh state to the chosen HTTPS end-session endpoint before starting company sign-out.
    *******************************************************************************/
   fun begin(binding: OAuth2LogoutBinding, endpoint: String, state: String) {
      require(state.length >= 16 && isOAuth2HttpsUrl(endpoint))
      check(pending == null)
      pending = Pending(binding, endpoint, state, nowMillis())
   }

   /*******************************************************************************
    ** A rejected response consumes the attempt too; a duplicate can never change the outcome.
    *******************************************************************************/
   fun consume(
      binding: OAuth2LogoutBinding, state: String?, requestState: String?,
      requestEndpoint: String?, requestRedirect: String?
   ): Boolean {
      val current = pending ?: return false
      pending = null
      return nowMillis() - current.startedAt in 0..300_000 && binding == current.binding &&
         state == current.state && requestState == current.state && requestEndpoint == current.endpoint &&
         requestRedirect == current.binding.postLogoutRedirectUri
   }

   /*******************************************************************************
    ** Consume pending company sign-out state without claiming the provider completed logout.
    *******************************************************************************/
   fun cancel() {
      pending = null
   }
}
