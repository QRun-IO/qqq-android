/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package com.kingsrook.qqq.frontend.android.core.controllers

import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/*******************************************************************************
 ** The one set of network limits for every HTTP client in the app, sized for a slow warehouse link.
 ** A limit that is too short turns a slow answer into a failure; a call that the client abandons also
 ** closes its connection, so the retry pays for a new TLS handshake on the same slow link.
 *******************************************************************************/
object NetworkTimeouts {
   /*******************************************************************************
    ** Opening the TCP connection. Kept at OkHttp's default: one round trip, so a server that cannot be
    ** reached at all is still reported quickly.
    *******************************************************************************/
   const val CONNECT_SECONDS = 10L

   /*******************************************************************************
    ** Small request and response calls: version discovery, branding, logo, reachability, device
    ** enrollment and status, session heartbeat, sign-in, table and process-status calls.
    *******************************************************************************/
   const val SMALL_CALL_SECONDS = 30L

   /*******************************************************************************
    ** Process init and step. These carry the operator's work: if the client gives up after the server
    ** has run the step, the operator retries and the work is done twice.
    *******************************************************************************/
   const val PROCESS_STEP_SECONDS = 60L

   /*******************************************************************************
    ** Loading the server's metadata (GET /qqq/v1/metaData): the largest response, and the server takes
    ** seconds to build it.
    *******************************************************************************/
   const val METADATA_LOAD_SECONDS = 60L

   /*******************************************************************************
    ** Calls whose failure is tolerated and that must never hold the operator: ending the device session
    ** before sign-out or a server change (the usual reason to change server is that it cannot be reached)
    ** and live screen frames, which are stale after a few seconds.
    *******************************************************************************/
   const val BEST_EFFORT_CALL_SECONDS = 5L
}

/*******************************************************************************
 ** Apply the shared connect limit and one read and write limit to a client.
 *******************************************************************************/
fun OkHttpClient.Builder.slowLinkTimeouts(seconds: Long = NetworkTimeouts.SMALL_CALL_SECONDS): OkHttpClient.Builder =
   connectTimeout(NetworkTimeouts.CONNECT_SECONDS, TimeUnit.SECONDS).readTimeout(seconds, TimeUnit.SECONDS).writeTimeout(seconds, TimeUnit.SECONDS)

/*******************************************************************************
 ** The same, with the whole call (connect, request, response) bounded by the same limit.
 *******************************************************************************/
fun OkHttpClient.Builder.slowLinkCallTimeouts(seconds: Long = NetworkTimeouts.SMALL_CALL_SECONDS): OkHttpClient.Builder =
   slowLinkTimeouts(seconds).callTimeout(seconds, TimeUnit.SECONDS)
