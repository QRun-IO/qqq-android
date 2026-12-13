/*
 * SPDX-License-Identifier: Apache-2.0
 * QQQ - Low-code Application Framework for Engineers.
 * Copyright (C) 2004-2024.  Kingsrook, LLC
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
 *
 */

package com.kingsrook.qqq.frontend.android.core.controllers

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import com.kingsrook.qqq.frontend.android.core.model.Environment
import com.kingsrook.qqq.frontend.android.core.model.metadata.QInstance
import com.kingsrook.qqq.frontend.android.core.model.metadata.QProcessMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.BaseAuthenticationMetaData
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionRequest
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.ManageSessionResponse
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.NativeLogout
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.NativeLogoutRequest
import com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.LogoutResponseV1
import com.kingsrook.qqq.frontend.android.core.model.processes.ProcessStepResult
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.Cookie
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.json.JSONObject
import retrofit2.Retrofit
import java.io.IOException
import java.io.InterruptedIOException
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/*******************************************************************************
 ** Ceiling for loading the server's metadata (GET /qqq/v1/metaData). That response is large (about 1.7 MB for a
 ** platform administrator on the staging server) and the server needs 4 to 8 seconds to build it, so the default
 ** 10 second OkHttp read timeout expired on handhelds. Only this one call gets the long limit; every other call
 ** keeps the short defaults.
 *******************************************************************************/
const val METADATA_LOAD_TIMEOUT_SECONDS = 60L


/*******************************************************************************
 *******************************************************************************/
class NetworkQQQRepository(private var baseUrl: String, @Volatile var requestObserver: (RequestOutcome) -> Unit = {}, private val compatibility: UiApiCompatibility? = null, private val metaDataTimeoutMillis: Long = METADATA_LOAD_TIMEOUT_SECONDS * 1000, private val additionalHeaders: (String) -> Map<String, String> = { emptyMap() }) : QQQRepository {
   private val sessionUUIDs = ConcurrentHashMap<String, String>()
   private val retroJson = Json { ignoreUnknownKeys = true }
   private val compatibilityByServer = ConcurrentHashMap<String, UiApiCompatibility>()

   private val qqqApiServiceMap: MutableMap<String, QQQApiService> = mutableMapOf()
   private val metaDataApiServiceMap: MutableMap<String, QQQApiService> = mutableMapOf()

   /*******************************************************************************
    *******************************************************************************/
   override fun setEnvironment(environment: Environment) {
      baseUrl = environment.baseUrl

      if (qqqApiServiceMap[baseUrl] == null) {
         val client = buildClient(baseUrl)
         qqqApiServiceMap[baseUrl] = buildRetrofit(baseUrl, client).create(QQQApiService::class.java)
         val metaDataClient = client.newBuilder()
            .callTimeout(metaDataTimeoutMillis, TimeUnit.MILLISECONDS)
            .readTimeout(metaDataTimeoutMillis, TimeUnit.MILLISECONDS)
            .build()
         metaDataApiServiceMap[baseUrl] = buildRetrofit(baseUrl, metaDataClient).create(QQQApiService::class.java)
      }

      // retrofit = buildRetrofit()
      // retrofit.create(QQQApiService::class.java)
   }

   /*******************************************************************************
    *******************************************************************************/
   private fun buildRetrofit(baseUrl: String, client: OkHttpClient): Retrofit {
      return Retrofit.Builder()
         .addConverterFactory(retroJson.asConverterFactory("application/json".toMediaType()))
         .client(client)
         .baseUrl(baseUrl)
         .build()
   }

   /*******************************************************************************
    ** Build the shared client (same-origin, session, compatibility and error interceptors) with default timeouts.
    *******************************************************************************/
   private fun buildClient(baseUrl: String): OkHttpClient {
      return (
            OkHttpClient.Builder()
               .followRedirects(false)
               .followSslRedirects(false)
               .addInterceptor { chain ->
                  compatibilityByServer.getOrPut(baseUrl) {
                     compatibility?.takeIf { it.server == baseUrl } ?: UiApiCompatibility(baseUrl, observer = { requestObserver(it) })
                  }.verify()
                  chain.proceed(chain.request())
               }
               .addInterceptor(UiApiErrorInterceptor())
               .addInterceptor(RequestOutcomeInterceptor { requestObserver(it) })
               .addInterceptor { chain ->
                  val request = chain.request().newBuilder()
                  val deferredSession = chain.request().tag(DeferredSessionCookie::class.java) != null
                  if (!deferredSession) sessionUUIDs[baseUrl]?.takeIf { it.isNotBlank() }?.let { request.header("Cookie", "sessionUUID=$it") }
                  additionalHeaders(baseUrl).forEach { (name, value) -> request.header(name, value) }
                  request.header("X-QQQ-Client", ANDROID_CLIENT)
                  request.header("X-QQQ-UserTimezone", TimeZone.getDefault().toZoneId().toString())
                  val response = chain.proceed(request.build())
                  response.headers("Set-Cookie").forEach { header ->
                     Cookie.parse(response.request.url, header)?.let { cookie ->
                        if (!deferredSession && cookie.name == "sessionUUID" && cookie.matches(response.request.url)) {
                           sessionUUIDs[baseUrl] = cookie.value
                        }
                     }
                  }
                  response
               }
               // After the caller's additional headers, so none of them can drop Core's anti-CSRF header on a mutation.
               .addInterceptor(CsrfHeaderInterceptor())
               // Last, so a caller-supplied additional header can never override the request's own origin.
               .addInterceptor(SameOriginInterceptor())
               .build()
         )
   }

   /*******************************************************************************
    *******************************************************************************/
   override fun setSessionUUID(sessionUUID: String) {
      sessionUUIDs[baseUrl] = sessionUUID
   }

   /*******************************************************************************
    ** Bounded, stably ordered read-only pages retain normal session/device guards.
    *******************************************************************************/
   override suspend fun getTableMetaData(tableName: String) = qqqApiServiceMap[baseUrl]!!.getTableMetaData(tableName)

   override suspend fun queryRecords(tableName: String, primaryKey: String, offset: Int, limit: Int): List<com.kingsrook.qqq.frontend.android.core.model.RecordData> {
      require(offset >= 0 && limit in 1..100 && primaryKey.isNotBlank())
      val filter = JSONObject().put("skip", offset).put("limit", limit)
         .put("orderBys", org.json.JSONArray().put(JSONObject().put("fieldName", primaryKey).put("isAscending", true)))
      val body = JSONObject().put("filter", filter).toString().toRequestBody("application/json".toMediaType())
      return qqqApiServiceMap[baseUrl]!!.queryRecords(tableName, body).records
   }

   override suspend fun getRecord(tableName: String, recordId: String) = qqqApiServiceMap[baseUrl]!!.getRecord(tableName, recordId).record

   override suspend fun searchRecords(tableName: String, primaryKey: String, search: com.kingsrook.qqq.frontend.android.core.model.RecordSearch, offset: Int, limit: Int): List<com.kingsrook.qqq.frontend.android.core.model.RecordData> {
      require(offset >= 0 && limit in 1..100 && primaryKey.isNotBlank())
      val filter = search.filter().put("skip", offset).put("limit", limit)
         .put("orderBys", org.json.JSONArray().put(JSONObject().put("fieldName", primaryKey).put("isAscending", true)))
      val body = JSONObject().put("filter", filter).toString().toRequestBody("application/json".toMediaType())
      return qqqApiServiceMap[baseUrl]!!.queryRecords(tableName, body).records
   }

   override suspend fun countRecords(tableName: String, search: com.kingsrook.qqq.frontend.android.core.model.RecordSearch): Long {
      val body = JSONObject().put("filter", search.filter()).toString().toRequestBody("application/json".toMediaType())
      return qqqApiServiceMap[baseUrl]!!.countRecords(tableName, body).count.also { require(it >= 0) }
   }

   override suspend fun queryRelatedRecords(tableName: String, primaryKey: String, matches: Map<String, kotlinx.serialization.json.JsonElement>, offset: Int, limit: Int): List<com.kingsrook.qqq.frontend.android.core.model.RecordData> {
      require(offset >= 0 && limit in 1..100 && primaryKey.isNotBlank() && matches.isNotEmpty())
      val criteria = org.json.JSONArray()
      matches.forEach { (field, value) ->
         require(field.isNotBlank() && value is kotlinx.serialization.json.JsonPrimitive && value != kotlinx.serialization.json.JsonNull)
         criteria.put(JSONObject().put("fieldName", field).put("operator", "EQUALS")
            .put("values", org.json.JSONArray("[$value]")))
      }
      val filter = JSONObject().put("skip", offset).put("limit", limit).put("booleanOperator", "AND").put("criteria", criteria)
         .put("orderBys", org.json.JSONArray().put(JSONObject().put("fieldName", primaryKey).put("isAscending", true)))
      val body = JSONObject().put("filter", filter).toString().toRequestBody("application/json".toMediaType())
      return qqqApiServiceMap[baseUrl]!!.queryRecords(tableName, body).records
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun getAuthenticationMetaData(): BaseAuthenticationMetaData {
      return qqqApiServiceMap[baseUrl]!!.getAuthenticationMetaData()
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun manageSession(body: ManageSessionRequest): ManageSessionResponse {
      val service = requireNotNull(qqqApiServiceMap[baseUrl])
      return resolveSession(service.manageSession(body, DeferredSessionCookie()))
   }

   /*******************************************************************************
    ** Discover native session and nonce-validation support before starting browser authorization.
    *******************************************************************************/
   override suspend fun verifyNativeSessionLogin() = verifyNativeSessionLoginAt(baseUrl)

   /*******************************************************************************
    ** Check the captured origin's capability without allowing a later server switch to redirect the exchange.
    *******************************************************************************/
   private suspend fun verifyNativeSessionLoginAt(server: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO)
   {
      val version = compatibilityByServer.getOrPut(server) {
         compatibility?.takeIf { it.server == server } ?: UiApiCompatibility(server, observer = { requestObserver(it) })
      }.verify()
      UiApiCompatibility.validateNativeSessionLogin(version)
   }

   /*******************************************************************************
    ** Return a provisional session from the initiating origin; only the current login attempt may adopt it.
    *******************************************************************************/
   override suspend fun exchangeNativeSession(body: ManageSessionRequest): ManageSessionResponse {
      require(
         body.authenticationFlow == com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.OAuth2AuthenticationMetaData.SESSION_FLOW &&
            com.kingsrook.qqq.frontend.android.core.model.metadata.authentication.isValidExpectedNonce(body.expectedNonce)
      ) {
         "Native sign-in requires its original nonce"
      }
      val server = baseUrl
      val service = requireNotNull(qqqApiServiceMap[server])
      verifyNativeSessionLoginAt(server)
      val response = service.exchangeNativeSession(body, DeferredSessionCookie())
      return resolveSession(response)
   }

   /*******************************************************************************
    ** Login cookies remain provisional until the initiating ViewModel accepts the response.
    *******************************************************************************/
   private fun resolveSession(response: retrofit2.Response<ManageSessionResponse>): ManageSessionResponse {
      if (!response.isSuccessful) throw retrofit2.HttpException(response)
      val result = response.body() ?: throw IllegalStateException("Sign-in response did not establish a session")
      val requestUrl = response.raw().request.url
      val cookie = response.headers().values("Set-Cookie").mapNotNull { Cookie.parse(requestUrl, it) }
         .lastOrNull { it.name == "sessionUUID" && it.matches(requestUrl) }?.value?.takeIf { it.isNotBlank() }
      return result.copy(uuid = cookie ?: result.uuid?.takeIf { it.isNotBlank() }
      ?: throw IllegalStateException("Sign-in response did not establish a session"))
   }

   /*******************************************************************************
    ** Revoke an abandoned exchange at its original server without activating its response cookie.
    *******************************************************************************/
   override suspend fun discardNativeSession(server: String, session: String) {
      val service = qqqApiServiceMap[server] ?: return
      service.discardNativeSession("sessionUUID=$session", DeferredSessionCookie()).close()
   }

   /*******************************************************************************
    ** Send credentials only to the session endpoint, never to subsequent requests.
    *******************************************************************************/
   override suspend fun loginWithPassword(username: String, password: String): ManageSessionResponse {
      val service = requireNotNull(qqqApiServiceMap[baseUrl])
      return resolveSession(service.loginWithPassword(Credentials.basic(username, password, Charsets.UTF_8), emptyMap(), DeferredSessionCookie()))
   }

   /*******************************************************************************
    ** Preserve the cookie until the server has received the revocation request. A 401 means the server no longer
    ** holds the session, which is signed out; any other failure throws a [ServerLogoutException] so the caller can
    ** show it (local credentials are dropped either way).
    *******************************************************************************/
   override suspend fun logout() {
      val server = baseUrl
      val session = sessionUUIDs[server]
      try {
         if (!session.isNullOrBlank()) revokeSession(server, "Sign-out") { it.discardNativeSession("sessionUUID=$session", DeferredSessionCookie()) }
      } finally {
         if (session != null) sessionUUIDs.remove(server, session)
      }
   }

   /*******************************************************************************
    ** Capture the original origin/cookie; neither a response cookie nor a server switch can adopt a session.
    ** Returns Core's `LogoutResponseV1` (null when there was no session, the server no longer held it, or the server
    ** predates native provider logout and received only the ordinary logout).
    *******************************************************************************/
   override suspend fun logoutWithProvider(postLogoutRedirectUri: String): LogoutResponseV1? {
      val server = baseUrl
      val session = sessionUUIDs[server] ?: return null
      try {
         val supported = supportsNativeSessionLogoutAt(server)
         if (!supported) {
            revokeSession(server, "Sign-out") { it.discardNativeSession("sessionUUID=$session", DeferredSessionCookie()) }
            return null
         }
         return revokeSession(server, "Company sign-out") {
            it.logoutWithProvider("sessionUUID=$session", NativeLogoutRequest(NativeLogout(postLogoutRedirectUri)), DeferredSessionCookie())
         }
      } finally {
         sessionUUIDs.remove(server, session)
      }
   }

   /*******************************************************************************
    ** Send one `POST /qqq/v1/logout` to the captured server and read Core's `LogoutResponseV1` privately.
    ** 401 is "already signed out" and yields null. Other error responses become a [ServerLogoutException] that names
    ** only the HTTP status: the server's message is not repeated, because a logout body may carry provider material.
    ** A 200 that names a status other than `LOGGED_OUT` is a failure too.
    *******************************************************************************/
   private suspend fun revokeSession(server: String, action: String, call: suspend (QQQApiService) -> ResponseBody): LogoutResponseV1? {
      val service = qqqApiServiceMap[server] ?: return null
      val body = try {
         call(service)
      } catch (exception: UiApiException) {
         if (exception.httpStatus == 401) return null
         throw ServerLogoutException(exception.httpStatus, "$action failed on the server (HTTP ${exception.httpStatus}).")
      }
      val response = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { body.use { readLogoutResponse(it) } }
      if (response != null && !response.confirmsLoggedOut) throw ServerLogoutException(null, "$action was not confirmed by the server.")
      return response
   }

   /*******************************************************************************
    ** Bounded private parse: serialization errors may include input fragments, so never propagate them. An empty or
    ** unparsable 200 body (older servers) is a plain success without provider material.
    *******************************************************************************/
   private fun readLogoutResponse(body: ResponseBody): LogoutResponseV1? {
      val source = body.source()
      source.request(65537)
      if (source.buffer.size > 65536) return null
      return try {
         retroJson.decodeFromString<LogoutResponseV1>(source.readUtf8())
      } catch (exception: Exception) {
         null
      }
   }

   /*******************************************************************************
    ** Discover optional company sign-out independently from native login support.
    *******************************************************************************/
   override suspend fun supportsNativeSessionLogout(): Boolean = supportsNativeSessionLogoutAt(baseUrl)

   /*******************************************************************************
    ** Use the captured server's public capability before sending its existing session for company sign-out.
    *******************************************************************************/
   private suspend fun supportsNativeSessionLogoutAt(server: String): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO)
   {
      try {
         val version = compatibilityByServer.getOrPut(server) {
            compatibility?.takeIf { it.server == server } ?: UiApiCompatibility(server, observer = { requestObserver(it) })
         }.verify()
         UiApiCompatibility.validateNativeSessionLogout(version)
         true
      } catch (exception: UiApiCompatibilityException) {
         false
      }
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun getMetaData(
      frontendName: String, frontendVersion: String, applicationName: String, applicationVersion: String
   ): QInstance {
      try {
         return metaDataApiServiceMap[baseUrl]!!.getMetaData(frontendName, frontendVersion, applicationName, applicationVersion)
      } catch (e: InterruptedIOException) {
         // OkHttp reports read and call timeouts as InterruptedIOException (SocketTimeoutException); the bare "timeout" is not diagnosable.
         // Coroutine cancellation is a CancellationException, not an IOException, so it is unaffected.
         throw IOException("Timed out after ${metaDataTimeoutMillis / 1000.0}s loading the server's metadata from ${baseUrl.trimEnd('/')}/qqq/v1/metaData", e)
      }
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun getProcessMetaData(processName: String): QProcessMetaData {
      return qqqApiServiceMap[baseUrl]!!.getProcessMetaData(processName)
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun processInit(processName: String, values: Map<String, Any?>, recordsParam: String?, recordIds: String?, filterJSON: String?, stepTimeoutMillis: Int?): ProcessStepResult {
      return qqqApiServiceMap[baseUrl]!!.processInit(processName, buildProcessInitOrStepRequestBodyV1(values, recordsParam, recordIds, filterJSON, stepTimeoutMillis))
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun processStep(processName: String, processUUID: String, stepName: String, values: Map<String, Any?>, stepTimeoutMillis: Int?): ProcessStepResult {
      return qqqApiServiceMap[baseUrl]!!.processStep(processName, processUUID, stepName, buildProcessInitOrStepRequestBodyV1(values, stepTimeoutMillis = stepTimeoutMillis))
   }

   /*******************************************************************************
    *******************************************************************************/
   override suspend fun processCancel(processName: String, processUUID: String) {
      qqqApiServiceMap[baseUrl]!!.processCancel(processName, processUUID).close()
   }

   /*******************************************************************************
    ** Options use the semantic `{options:[{id,label}]}` response; ids stay JSON scalars so they round-trip unchanged.
    *******************************************************************************/
   override suspend fun processPossibleValues(processName: String, fieldName: String, values: Map<String, Any?>, processValues: Map<String, Any?>): List<com.kingsrook.qqq.frontend.android.core.model.QPossibleValue> {
      fun json(map: Map<String, Any?>) = JSONObject().apply { map.forEach { (key, value) -> put(key, value ?: JSONObject.NULL) } }
      val request = JSONObject().put("values", json(values)).put("processValues", json(processValues)).put("useCase", "form")
      val body = qqqApiServiceMap[baseUrl]!!.processPossibleValues(
         processName, fieldName, request.toString().toRequestBody("application/json".toMediaType())
      ).use { JSONObject(it.string()) }
      // The server omits `options` when empty.
      val options = body.optJSONArray("options") ?: return emptyList()
      return (0 until options.length()).map { options.getJSONObject(it) }.map { option ->
         val id = option.get("id")
         com.kingsrook.qqq.frontend.android.core.model.QPossibleValue(
            id as? java.io.Serializable ?: id.toString(), option.optString("label", id.toString()))
      }
   }

   /*******************************************************************************
    ** Poll the exact process/job identity supplied by the server instead of assuming background completion.
    *******************************************************************************/
   override suspend fun processJobStatus(processName: String, processUUID: String, jobUUID: String): ProcessStepResult {
      return qqqApiServiceMap[baseUrl]!!.processJobStatus(processName, processUUID, jobUUID)
   }

   /*******************************************************************************
    *******************************************************************************/
   private fun buildProcessInitOrStepRequestBodyV1(values: Map<String, Any?>, recordsParam: String? = null, recordIds: String? = null, filterJSON: String? = null, stepTimeoutMillis: Int? = null): RequestBody {
      val bodyBuilder = MultipartBody.Builder()
         .setType(MultipartBody.FORM)

      if (!values.isEmpty()) {
         val valuesJson = JSONObject()
         for (entry in values.entries) {
            valuesJson.put(entry.key, entry.value ?: JSONObject.NULL)
         }
         bodyBuilder.addFormDataPart("values", valuesJson.toString())
      }

      if (recordsParam != null) {
         bodyBuilder.addFormDataPart("recordsParam", recordsParam)
      }

      if (recordIds != null) {
         bodyBuilder.addFormDataPart("recordIds", recordIds)
      }

      if (filterJSON != null) {
         bodyBuilder.addFormDataPart("filterJSON", filterJSON)
      }

      if (stepTimeoutMillis != null) {
         bodyBuilder.addFormDataPart("stepTimeoutMillis", stepTimeoutMillis.toString())
      }

      val requestBody: RequestBody = bodyBuilder.build()
      return requestBody
   }

   /*******************************************************************************
    *******************************************************************************/


   /*******************************************************************************
    *******************************************************************************/
   override fun getURI(path: String): String {
      val uri = java.net.URI(baseUrl).resolve(path)
      require(uri.scheme in setOf("https", "http") && uri.userInfo == null && uri.host != null) { "Unsupported media URL" }
      return uri.toASCIIString()
   }

   /*******************************************************************************
    *******************************************************************************/
}
