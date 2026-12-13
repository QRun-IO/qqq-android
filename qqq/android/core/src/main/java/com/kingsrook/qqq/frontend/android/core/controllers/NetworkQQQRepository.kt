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
import java.util.concurrent.atomic.AtomicLong

/*******************************************************************************
 ** Ceiling for loading the server's metadata (GET /qqq/v1/metaData). That response is large (about 1.7 MB for a
 ** platform administrator on the staging server) and the server needs 4 to 8 seconds to build it, so the default
 ** 10 second OkHttp read timeout expired on handhelds. Only this one call gets the long limit; every other call
 ** keeps the short defaults.
 *******************************************************************************/
const val METADATA_LOAD_TIMEOUT_SECONDS = 60L

/*******************************************************************************
 ** Largest logout response body read privately; anything larger is an unconfirmed sign-out, never parsed.
 *******************************************************************************/
internal const val LOGOUT_RESPONSE_MAX_BYTES = 65536L

/*******************************************************************************
 ** First UI API minor whose logout always names `status` (Core `LogoutResponseV1`); older servers may omit it.
 *******************************************************************************/
internal const val LOGOUT_STATUS_REQUIRED_MINOR = 14

/*******************************************************************************
 ** One server's active session lifetime. Every adoption, replacement or sign-out starts a new [generation]; a
 ** response may refresh [credential] only while both still equal what its request was dispatched with.
 ** Secret-bearing: deliberately not a data class, so it has no generated toString.
 *******************************************************************************/
internal class ActiveSession(val generation: Long, val credential: String?)


/*******************************************************************************
 *******************************************************************************/
class NetworkQQQRepository(private var baseUrl: String, @Volatile var requestObserver: (RequestOutcome) -> Unit = {}, private val compatibility: UiApiCompatibility? = null, private val metaDataTimeoutMillis: Long = METADATA_LOAD_TIMEOUT_SECONDS * 1000, private val additionalHeaders: (String) -> Map<String, String> = { emptyMap() }) : QQQRepository {
   private val sessions = ConcurrentHashMap<String, ActiveSession>()
   private val sessionGenerations = AtomicLong()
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
                  // Capture the session lifetime and credential this request is dispatched with (B-4).
                  val dispatched = if (deferredSession) null else sessions[baseUrl]
                  dispatched?.credential?.let { request.header("Cookie", "sessionUUID=$it") }
                  additionalHeaders(baseUrl).forEach { (name, value) -> request.header(name, value) }
                  request.header("X-QQQ-Client", ANDROID_CLIENT)
                  request.header("X-QQQ-UserTimezone", TimeZone.getDefault().toZoneId().toString())
                  val response = chain.proceed(request.build())
                  response.headers("Set-Cookie").forEach { header ->
                     Cookie.parse(response.request.url, header)?.let { cookie ->
                        if (dispatched != null && cookie.name == "sessionUUID" && cookie.matches(response.request.url)) {
                           refreshDispatchedSession(baseUrl, dispatched, cookie.value)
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
      sessions[baseUrl] = ActiveSession(sessionGenerations.incrementAndGet(), sessionUUID.takeIf { it.isNotBlank() })
   }

   /*******************************************************************************
    ** Accept a response `Set-Cookie: sessionUUID` only while the server's session generation AND credential still
    ** equal the ones its request was dispatched with. A late response that was sent before a sign-out, a sign-in of
    ** another operator, or a cookie rotation can therefore never repopulate or overwrite the current session. A
    ** request sent without a session never establishes one: only an accepted sign-in calls [setSessionUUID].
    *******************************************************************************/
   private fun refreshDispatchedSession(server: String, dispatched: ActiveSession, value: String) {
      if (dispatched.credential == null) return
      sessions.computeIfPresent(server) { _, current ->
         if (current.generation == dispatched.generation && current.credential == dispatched.credential)
            ActiveSession(current.generation, value.takeIf { it.isNotBlank() })
         else current
      }
   }

   /*******************************************************************************
    ** End the server's session lifetime if it still holds [session]; a newer session is left untouched.
    *******************************************************************************/
   private fun endSession(server: String, session: String) {
      sessions.computeIfPresent(server) { _, current ->
         if (current.credential == session) ActiveSession(sessionGenerations.incrementAndGet(), null) else current
      }
   }

   /*******************************************************************************
    ** The credential currently active for [server], or null when signed out.
    *******************************************************************************/
   private fun activeCredential(server: String): String? = sessions[server]?.credential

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
      service.discardNativeSession("sessionUUID=$session", DeferredSessionCookie()).body()?.close()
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
      val session = activeCredential(server) ?: return
      try {
         revokeSession(server, "Sign-out") { it.discardNativeSession("sessionUUID=$session", DeferredSessionCookie()) }
      } finally {
         endSession(server, session)
      }
   }

   /*******************************************************************************
    ** Capture the original origin/cookie; neither a response cookie nor a server switch can adopt a session.
    ** Returns Core's `LogoutResponseV1` (null when there was no session, the server no longer held it, or the server
    ** predates native provider logout and received only the ordinary logout).
    *******************************************************************************/
   override suspend fun logoutWithProvider(postLogoutRedirectUri: String): LogoutResponseV1? {
      val server = baseUrl
      val session = activeCredential(server) ?: return null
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
         endSession(server, session)
      }
   }

   /*******************************************************************************
    ** Send one `POST /qqq/v1/logout` to the captured server and read Core's `LogoutResponseV1` privately (B-7).
    ** Confirmed: HTTP 401 (the server no longer holds the session; yields null), `status == "LOGGED_OUT"`, and the
    ** explicitly supported legacy shapes of servers before UI API 1.14.0 (an empty 200/204, or a well-formed 200 body
    ** that omits `status`). Unconfirmed, as a [ServerLogoutException]: any other HTTP status (including other 2xx
    ** codes), any other explicit status, a
    ** 1.14.0+ body without `status`, and a malformed or oversized nonempty body. An unconfirmed logout never returns
    ** provider logout material, and the exception names only the HTTP status because a logout body may carry
    ** provider material.
    *******************************************************************************/
   private suspend fun revokeSession(server: String, action: String, call: suspend (QQQApiService) -> retrofit2.Response<ResponseBody>): LogoutResponseV1? {
      val service = qqqApiServiceMap[server] ?: return null
      val response = try {
         call(service)
      } catch (exception: UiApiException) {
         if (exception.httpStatus == 401) return null
         throw ServerLogoutException(exception.httpStatus, "$action failed on the server (HTTP ${exception.httpStatus}).")
      }
      val body = response.body()
      if (response.code() != 200 && response.code() != 204) {
         body?.close()
         throw ServerLogoutException(response.code(), "$action was not confirmed by the server (HTTP ${response.code()}).")
      }
      val reply = if (body == null) LogoutReply.Empty
      else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { body.use { readLogoutResponse(it) } }
      val statusRequired = compatibilityByServer[server]?.verifiedVersion()?.let { requiresLogoutStatus(it) } ?: true
      return when (reply) {
         LogoutReply.Empty -> if (statusRequired) throw ServerLogoutException(null, "$action was not confirmed by the server.") else null
         LogoutReply.Invalid -> throw ServerLogoutException(null, "$action was not confirmed by the server.")
         is LogoutReply.Parsed -> reply.response.takeIf { confirmsLogout(it, statusRequired) }
            ?: throw ServerLogoutException(null, "$action was not confirmed by the server.")
      }
   }

   /*******************************************************************************
    ** Bounded private parse: serialization errors may include input fragments, so they are never propagated. Only a
    ** body that is empty (or whitespace) is [LogoutReply.Empty]; an oversized, non-object, non-UTF-8 or unparsable
    ** body is [LogoutReply.Invalid] and its content is discarded.
    *******************************************************************************/
   private fun readLogoutResponse(body: ResponseBody): LogoutReply {
      val source = body.source()
      source.request(LOGOUT_RESPONSE_MAX_BYTES + 1)
      if (source.buffer.size > LOGOUT_RESPONSE_MAX_BYTES) return LogoutReply.Invalid
      val bytes = source.buffer.readByteArray()
      val text = try {
         Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString()
      } catch (exception: java.nio.charset.CharacterCodingException) {
         return LogoutReply.Invalid
      }
      if (text.isBlank()) return LogoutReply.Empty
      return try {
         val element = retroJson.parseToJsonElement(text)
         if (element !is kotlinx.serialization.json.JsonObject) return LogoutReply.Invalid
         LogoutReply.Parsed(retroJson.decodeFromJsonElement(LogoutResponseV1.serializer(), element))
      } catch (exception: Exception) {
         LogoutReply.Invalid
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
    ** Strict logout confirmation, shared by every logout path.
    *******************************************************************************/
   internal companion object {
      /*******************************************************************************
       ** Servers that advertise UI API 1.14.0 or later always name `status`; an unknown version is held to that rule.
       *******************************************************************************/
      fun requiresLogoutStatus(version: UiApiVersion): Boolean {
         val parts = Regex("(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)\\.(0|[1-9][0-9]*)").matchEntire(version.apiVersion)?.groupValues ?: return true
         return parts[1] != "1" || (parts[2].toIntOrNull() ?: return true) >= LOGOUT_STATUS_REQUIRED_MINOR
      }

      /*******************************************************************************
       ** Only `LOGGED_OUT` confirms; an omitted status confirms only for a pre-1.14.0 server.
       *******************************************************************************/
      fun confirmsLogout(response: LogoutResponseV1, statusRequired: Boolean): Boolean =
         response.status == LogoutResponseV1.STATUS_LOGGED_OUT || (!statusRequired && response.status == null)
   }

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

/*******************************************************************************
 ** Private classification of a logout body; [Parsed] holds secret-bearing material and has no data-class toString.
 *******************************************************************************/
internal sealed class LogoutReply {
   object Empty : LogoutReply()
   object Invalid : LogoutReply()
   class Parsed(val response: LogoutResponseV1) : LogoutReply()
}
