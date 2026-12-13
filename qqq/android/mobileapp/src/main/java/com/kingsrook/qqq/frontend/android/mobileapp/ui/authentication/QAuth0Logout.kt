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

package com.kingsrook.qqq.frontend.android.mobileapp.ui.authentication

import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.auth0.android.authentication.AuthenticationException
import com.auth0.android.callback.Callback
import com.kingsrook.qqq.frontend.android.mobileapp.ui.common.FullSizedAllCenteredColumn
import com.kingsrook.qqq.frontend.android.mobileapp.viewmodel.QViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/*******************************************************************************
 ** Tier 2 for legacy Auth0 servers, shown only after an explicit company sign-out selection (B-9). Core's logout is
 ** awaited first; the provider browser opens only when the server confirmed it, never concurrently and never for an
 ** ordinary app sign-out.
 *******************************************************************************/
@Composable
fun QAuth0Logout(qViewModel: QViewModel, modifier: Modifier = Modifier) {
   val context = LocalContext.current
   val launcher = LocalAuth0Browser.current
   val scope = rememberCoroutineScope()
   val generation = qViewModel.companyLogoutGeneration
   LaunchedEffect(qViewModel, generation)
   {
      if (!qViewModel.isCurrentAuth0CompanyLogout(generation) || qViewModel.companyLogoutPhase != OAuth2LogoutPhase.PREPARING) return@LaunchedEffect
      try {
         if (!qViewModel.logOutForAuth0CompanyLogout(generation)) {
            qViewModel.finishAuth0CompanyLogout(generation, false)
            return@LaunchedEffect
         }
         if (!qViewModel.beginAuth0CompanyLogoutBrowser(generation)) return@LaunchedEffect
         val callback = object : Callback<Void?, AuthenticationException> {
            /*******************************************************************************
             ** Report provider sign-out failure without restoring the already invalidated QQQ identity.
             *******************************************************************************/
            override fun onFailure(error: AuthenticationException) {
               scope.launch { qViewModel.finishAuth0CompanyLogout(generation, false) }
            }

            /*******************************************************************************
             ** Record provider completion without adopting credentials or reopening private navigation.
             *******************************************************************************/
            override fun onSuccess(result: Void?) {
               scope.launch { qViewModel.finishAuth0CompanyLogout(generation, true) }
            }
         }
         launcher.logout(context, QAuth0Service.makeAuth0Instance(qViewModel), QAuth0Service.scheme, callback)
      } catch (exception: CancellationException) {
         // A cancelled preparation is deliberately not replayed after recreation or server changes.
         qViewModel.finishAuth0CompanyLogout(generation, false)
         throw exception
      } catch (exception: Exception) {
         qViewModel.finishAuth0CompanyLogout(generation, false)
      }
   }
   FullSizedAllCenteredColumn(modifier) {
      Text(
         qViewModel.logoutMessage.ifBlank { "Signing out…" }, Modifier.testTag("auth0.logoutMessage"),
         color = if (qViewModel.logoutWarning != null) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified
      )
      if (qViewModel.companyLogoutPhase == OAuth2LogoutPhase.BROWSER)
         Button(onClick = { qViewModel.finishAuth0CompanyLogout(generation, false) }) { Text("Cancel company sign-out") }
      Button(
         onClick = { qViewModel.requestLogin() },
         enabled = !qViewModel.logoutInProgress && qViewModel.companyLogoutPhase == OAuth2LogoutPhase.FINISHED
      ) { Text("Log back in") }
   }
}
