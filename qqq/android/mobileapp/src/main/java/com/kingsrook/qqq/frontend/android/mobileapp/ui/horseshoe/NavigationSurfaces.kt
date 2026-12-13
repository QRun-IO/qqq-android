/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.mobileapp.ui.horseshoe

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.kingsrook.qqq.frontend.android.mobileapp.viewmodel.LoadState
import com.kingsrook.qqq.frontend.android.mobileapp.viewmodel.QViewModel
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.Auth0AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.LocalCompanySignOutEnabled
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.OAuth2LogoutBinding
import com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication.oauth2LogoutBinding

/*******************************************************************************
 ** Host-owned device settings and diagnostics; these surfaces do not change the business route.
 *******************************************************************************/
val LocalDeviceSettings = compositionLocalOf<@Composable () -> Unit> { {} }
val LocalOpenDiagnostics = compositionLocalOf<(() -> Unit)?> { null }
val LocalBusinessNavigationEnabled = compositionLocalOf { true }

/*******************************************************************************
 ** The company sign-out / switch-account tier is offered only when the host enables it and the server supports it.
 ** Null means only the app sign-out tier is available.
 *******************************************************************************/
fun providerSignOutBinding(binding: OAuth2LogoutBinding?, serverSupportsProviderLogout: Boolean): OAuth2LogoutBinding? =
   if (serverSupportsProviderLogout) binding else null

/*******************************************************************************
 ** Resolve the provider sign-out binding for the current server, or null when it is disabled or unsupported.
 *******************************************************************************/
@Composable
fun rememberProviderSignOutBinding(model: QViewModel): OAuth2LogoutBinding? {
   val companyLogout = if (LocalCompanySignOutEnabled.current)
      ((model.authenticationMetaDataLoadState as? LoadState.Success)?.value as? OAuth2AuthenticationMetaData)?.let {
         oauth2LogoutBinding(it, model.environment.baseUrl, LocalContext.current.packageName)
      } else null
   var supportsCompanyLogout by remember(model, companyLogout) { mutableStateOf(false) }
   LaunchedEffect(model, companyLogout)
   {
      if (companyLogout != null) try {
         supportsCompanyLogout = model.qqqRepository.supportsNativeSessionLogout()
      } catch (exception: kotlinx.coroutines.CancellationException) {
         throw exception
      } catch (exception: Exception) {
         supportsCompanyLogout = false
      }
   }
   return providerSignOutBinding(companyLogout, supportsCompanyLogout)
}

/*******************************************************************************
 ** Legacy Auth0 servers offer the company tier under the same explicit host opt-in as OAuth2 (B-9).
 *******************************************************************************/
fun auth0CompanySignOutAvailable(hostEnabled: Boolean, authenticationMetaData: Any?): Boolean =
   hostEnabled && authenticationMetaData is Auth0AuthenticationMetaData

/*******************************************************************************
 ** Two-tier sign-out: "Sign out" ends this app's QQQ session only; "Sign out of company" (switch account) also ends
 ** the identity-provider session in the browser so the next person must sign in from scratch.
 *******************************************************************************/
@Composable
internal fun AccountDialog(model: QViewModel, dismiss: () -> Unit) {
   val providerSignOut = rememberProviderSignOutBinding(model)
   val auth0CompanySignOut = auth0CompanySignOutAvailable(
      LocalCompanySignOutEnabled.current, (model.authenticationMetaDataLoadState as? LoadState.Success)?.value
   )
   AlertDialog(
      onDismissRequest = dismiss, title = { Text("Account", Modifier.testTag("accountDialog.title")) },
      text = {
         Column {
            Text(if (model.isAuthenticated) "Current User:  ${model.sessionUserFullName}" else "Not currently logged in")
            TextButton(enabled = model.isAuthenticated && !model.isLogoutRequested, onClick = {
               dismiss()
               model.qNavigator.requestSignOut()
            }, modifier = Modifier.testTag("accountDialog.signOut")) { Text("Sign out") }
            if (providerSignOut != null || auth0CompanySignOut) {
               TextButton(enabled = model.isAuthenticated && !model.isLogoutRequested, onClick = {
                  dismiss()
                  if (providerSignOut != null) model.qNavigator.requestCompanySignOut(providerSignOut)
                  else model.qNavigator.requestAuth0CompanySignOut()
               }, modifier = Modifier.testTag("accountDialog.companySignOut")) { Text("Sign out of company") }
               Text("Switching account? Sign out of company so the next person must sign in again.")
            }
         }
      }, confirmButton = { TextButton(onClick = dismiss) { Text("Close") } })
}

/*******************************************************************************
 ** Make cancellation and uncertain work explicit before the requested destination replaces the current process.
 *******************************************************************************/
@Composable
internal fun LeaveProcessDialog(model: QViewModel) {
   val navigator = model.qNavigator
   val request = navigator.leaveRequest ?: return
   val process = model.activeProcessViewModel
   val blocked = process?.navigationBlockReason()
   val cancelling = process?.cancelling == true
   AlertDialog(
      onDismissRequest = navigator::dismissLeave, title = { Text(request.title) },
      text = {
         Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (process != null && !process.getNoMoreSteps()) {
               Text("Leaving cancels this process. Unsaved input will be lost. Saved scans and other committed records stay saved.")
               process.navigationWarning()?.let { Text(it) }
               if (process.unconfirmedSubmission && process.pendingStepValues == null)
                  Text("The last request's result is unknown. Cancellation does not undo saved changes. Ask your administrator to check process ${process.processUUID}.")
            } else if (request.confirmLabel == "Sign out") Text("Sign out of this account on this device?")
            if (request.confirmLabel == "Sign out of company")
               Text("Sign out of QQQ and continue in your browser to sign out of your organization? This may affect other company applications in that browser.")
            blocked?.let { Text(it) }
            if (cancelling) Text("Waiting for the server to confirm cancellation…")
            if (process?.cancellationFailed == true)
               Text("The server did not confirm cancellation. You can retry cancellation or leave anyway. The server process may still be running and the scan may already be saved. Leaving anyway stops local retries; it does not undo saved changes.")
            (process?.topLevelErrorState as? LoadState.Error)?.message?.let { Text(it) }
         }
      },
      confirmButton = { TextButton(onClick = navigator::confirmLeave, enabled = blocked == null && !cancelling) { Text(request.confirmLabel) } },
      dismissButton = {
         Column {
            if (process?.cancellationFailed == true)
               TextButton(onClick = navigator::leaveAnyway, enabled = blocked == null && !cancelling) { Text("Leave anyway") }
            TextButton(onClick = navigator::dismissLeave, enabled = !cancelling) { Text("Stay") }
         }
      })
}
