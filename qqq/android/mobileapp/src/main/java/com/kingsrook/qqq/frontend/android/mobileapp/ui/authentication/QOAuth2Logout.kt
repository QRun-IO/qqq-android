/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.kingsrook.qqq.frontend.android.mobileapp.viewmodel.QViewModel
import kotlinx.coroutines.CancellationException
import net.openid.appauth.AuthorizationService
import net.openid.appauth.EndSessionRequest
import net.openid.appauth.EndSessionResponse

/*******************************************************************************
 ** Explicit host policy; default UI and ordinary sign-out never invoke global provider logout.
 *******************************************************************************/
val LocalCompanySignOutEnabled = staticCompositionLocalOf { false }

/*******************************************************************************
 ** Shares the registered receiver, but consumes only AppAuth end-session responses and state.
 *******************************************************************************/
@Composable
fun QOAuth2Logout(model: QViewModel, binding: OAuth2LogoutBinding) {
   val context = LocalContext.current
   val service = remember(context) { AuthorizationService(context) }
   val discover = LocalOAuth2Discovery.current
   val generation = model.companyLogoutGeneration
   val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
      val response = runCatching { result.data?.let(EndSessionResponse::fromIntent) }.getOrNull()
      if (result.resultCode != Activity.RESULT_OK || response == null)
         model.finishCompanyLogout(generation, binding)
      else model.completeCompanyLogout(
         generation, binding, response.state, response.request.state,
         response.request.configuration.endSessionEndpoint?.toString(), response.request.postLogoutRedirectUri?.toString()
      )
   }
   DisposableEffect(service) { onDispose { service.dispose() } }
   LaunchedEffect(model, binding, generation)
   {
      if (model.companyLogoutPhase != OAuth2LogoutPhase.PREPARING) return@LaunchedEffect
      try {
         val material = model.logOutWithProvider(generation, binding)
         if (material == null) {
            model.finishCompanyLogout(generation, binding)
            return@LaunchedEffect
         }
         val configuration = discover(binding.login)
         val discoveryIssuer = configuration.discoveryDoc?.issuer?.toString()
         val discoveryEndpoint = configuration.endSessionEndpoint?.toString()
         val hint = material.nativeLogoutData
         val endpoint: String
         val request: EndSessionRequest
         if (hint != null) {
            check(validOAuth2LogoutData(hint, binding, discoveryIssuer, discoveryEndpoint))
            endpoint = hint.endSessionEndpoint
            // The hint crosses AppAuth Intent/saved-activity and browser URL boundaries; never log this request.
            request = EndSessionRequest.Builder(configuration).setIdTokenHint(hint.idTokenHint)
               .setPostLogoutRedirectUri(Uri.parse(binding.postLogoutRedirectUri)).build()
         } else {
            // No retained hint: fall back to the discovered end_session_endpoint; client_id identifies the client.
            endpoint = checkNotNull(oauth2EndSessionFallbackEndpoint(material.endSessionUrl, binding, discoveryIssuer, discoveryEndpoint))
            request = EndSessionRequest.Builder(configuration).setPostLogoutRedirectUri(Uri.parse(binding.postLogoutRedirectUri))
               .setAdditionalParameters(mapOf("client_id" to binding.login.clientId)).build()
         }
         if (model.beginCompanyLogoutBrowser(generation, binding, endpoint, requireNotNull(request.state)))
            launcher.launch(service.getEndSessionRequestIntent(request))
      } catch (exception: CancellationException) {
         // A cancelled preparation is deliberately not replayed after recreation or server changes.
         model.finishCompanyLogout(generation, binding)
         throw exception
      } catch (exception: Exception) {
         model.finishCompanyLogout(generation, binding)
      }
   }
   Column()
   {
      Text(
         model.logoutMessage.ifEmpty { "Signing out…" }, Modifier.testTag("oauth2.logoutMessage"),
         color = if (model.logoutWarning != null) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified
      )
      if (model.companyLogoutPhase == OAuth2LogoutPhase.BROWSER)
         Button(onClick = { model.finishCompanyLogout(generation, binding) }) { Text("Cancel company sign-out") }
      Button(
         enabled = !model.logoutInProgress && model.companyLogoutPhase == OAuth2LogoutPhase.FINISHED,
         onClick = model::requestLogin
      ) { Text("Log back in") }
   }
}
