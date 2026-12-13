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

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.Auth0AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.BaseAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.FullyAnonymousAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.TableBasedAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData
import com.kingsrook.qqq.frontend.android.mobileapp.ui.common.FullSizedAllCenteredColumn
import com.kingsrook.qqq.frontend.android.mobileapp.viewmodel.QViewModel


/*******************************************************************************
 ** Which sign-out surface to show. Provider (company) sign-out is chosen only by an explicit tier-2 selection;
 ** every other sign-out, including ordinary sign-out on an Auth0 server, is the app tier.
 *******************************************************************************/
enum class LogoutSurface { OAUTH2_COMPANY, AUTH0_COMPANY, APP, UNSUPPORTED }

/*******************************************************************************
 ** Pure routing for [QLogoutForm] (B-9), kept separate so the tier rule is unit-tested.
 *******************************************************************************/
fun logoutSurface(authenticationMetaData: BaseAuthenticationMetaData, oauth2CompanyLogout: OAuth2LogoutBinding?, auth0CompanyLogoutSelected: Boolean): LogoutSurface =
   when {
      oauth2CompanyLogout != null -> LogoutSurface.OAUTH2_COMPANY
      authenticationMetaData is Auth0AuthenticationMetaData -> if (auth0CompanyLogoutSelected) LogoutSurface.AUTH0_COMPANY else LogoutSurface.APP
      authenticationMetaData is FullyAnonymousAuthenticationMetaData || authenticationMetaData is TableBasedAuthenticationMetaData ||
         authenticationMetaData is OAuth2AuthenticationMetaData -> LogoutSurface.APP

      else -> LogoutSurface.UNSUPPORTED
   }

/*******************************************************************************
 ** Display an appropriate logout screen/form, based on the authenticationMetaData
 ** type and the explicitly selected sign-out tier.
 *******************************************************************************/
@Composable
fun QLogoutForm(qViewModel: QViewModel, authenticationMetaData: BaseAuthenticationMetaData, modifier: Modifier = Modifier) {
   val oauth2CompanyLogout = qViewModel.companyLogoutBinding
   when (logoutSurface(authenticationMetaData, oauth2CompanyLogout, qViewModel.auth0CompanyLogoutSelected)) {
      LogoutSurface.OAUTH2_COMPANY -> QOAuth2Logout(qViewModel, requireNotNull(oauth2CompanyLogout))
      LogoutSurface.AUTH0_COMPANY -> QAuth0Logout(qViewModel, modifier)
      LogoutSurface.APP -> QAppSignOut(qViewModel)
      LogoutSurface.UNSUPPORTED -> Text("Error: Unrecognized AuthenticationMetaData type: ${authenticationMetaData.javaClass.simpleName}", color = Color.Red)
   }
}

/*******************************************************************************
 ** Tier 1, app sign-out: ends the QQQ session only and never opens a provider logout.
 *******************************************************************************/
@Composable
private fun QAppSignOut(qViewModel: QViewModel) {
   LaunchedEffect(true)
   {
      ///////////////////////////////////////////////////////////////////
      // only run the logout code the first time this code is rendered //
      ///////////////////////////////////////////////////////////////////
      qViewModel.logOut()
   }

   FullSizedAllCenteredColumn()
   {
      // A backend sign-out failure is shown as an error, never hidden behind a plain "Signed out".
      Text(
         qViewModel.logoutMessage.ifEmpty { "Signing out…" }, modifier = Modifier.padding(bottom = 16.dp).testTag("logout.message"),
         color = if (qViewModel.logoutWarning != null) MaterialTheme.colorScheme.error else Color.Unspecified
      )

      Button(enabled = !qViewModel.logoutInProgress, onClick = { qViewModel.requestLogin() })
      {
         Text("Log back in")
      }
   }
}
