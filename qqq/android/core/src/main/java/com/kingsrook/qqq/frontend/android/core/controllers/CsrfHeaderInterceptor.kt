/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import okhttp3.Interceptor
import okhttp3.Response

/*******************************************************************************
 ** Core's CSRF guard (`QJavalinCsrfGuard`, UI API 1.14.0) accepts a cookie-authenticated state-changing request that
 ** carries `X-QQQ-CSRF: 1`; the Next UI sends it on every mutation and so does this client.
 *******************************************************************************/
const val CSRF_HEADER = "X-QQQ-CSRF"
const val CSRF_HEADER_VALUE = "1"

/*******************************************************************************
 ** The methods Core's CSRF guard inspects.
 *******************************************************************************/
val CSRF_STATE_CHANGING_METHODS = setOf("POST", "PUT", "PATCH", "DELETE")

/*******************************************************************************
 ** Add `X-QQQ-CSRF: 1` to every `POST`, `PUT`, `PATCH` and `DELETE` (these carry the session cookie when signed in);
 ** safe methods are left untouched. Install it only on clients that talk to the selected QQQ server.
 *******************************************************************************/
class CsrfHeaderInterceptor : Interceptor {
   /*******************************************************************************
    ** Set (never append) the header so a caller-supplied value cannot change it.
    *******************************************************************************/
   override fun intercept(chain: Interceptor.Chain): Response {
      val request = chain.request()
      if (request.method.uppercase() !in CSRF_STATE_CHANGING_METHODS) return chain.proceed(request)
      return chain.proceed(request.newBuilder().header(CSRF_HEADER, CSRF_HEADER_VALUE).build())
   }
}
