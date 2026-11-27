/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package io.qrun.mobile.scanner

import android.os.SystemClock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/*******************************************************************************
 ** Automatic logoff (UI API 1.12.0). A request is not a user action: this app sends heartbeats. When the
 ** server has a user inactivity timeout, only what the operator does (a touch, a key, a scan) keeps the
 ** session alive. This object remembers when that last happened and states its age on every session request.
 **
 ** The time base counts device sleep, so a handheld left in a cradle ages while its screen is off. Until the
 ** first user action of this process the age is the device's uptime: nothing is assumed in the user's favour.
 *******************************************************************************/
object UserActivity {
   const val HEADER = "X-QQQ-User-Activity-Age"
   const val WARNING_SECONDS = 60

   @Volatile
   internal var clock: () -> Long = { SystemClock.elapsedRealtime() }

   @Volatile
   private var lastActionAt = 0L

   /*******************************************************************************
    ** Record a user action. Call it only from a real touch, key or scan, never from a timer or a response.
    *******************************************************************************/
   fun record() {
      lastActionAt = clock()
   }

   /*******************************************************************************
    ** The current time on this object's time base, for a caller that needs a starting point.
    *******************************************************************************/
   fun now(): Long = clock()

   /*******************************************************************************
    ** Whole seconds since the last user action, never negative. A caller that only started watching at
    ** notBefore (the on-screen timer) counts from there when no action has been seen since.
    *******************************************************************************/
   fun ageSeconds(notBefore: Long = 0L): Long = ((clock() - maxOf(lastActionAt, notBefore)) / 1000).coerceAtLeast(0)

   /*******************************************************************************
    ** The header that states the user's activity to the server; sent with every request of a session.
    *******************************************************************************/
   fun header(): Map<String, String> = mapOf(HEADER to ageSeconds().toString())

   /*******************************************************************************
    ** Seconds left before the server's timeout runs out; zero or less means the session is over.
    *******************************************************************************/
   fun remainingSeconds(timeoutSeconds: Int, notBefore: Long = 0L): Long = timeoutSeconds - ageSeconds(notBefore)

   /*******************************************************************************
    ** Forget the last user action; for tests.
    *******************************************************************************/
   internal fun reset() {
      lastActionAt = 0L
   }
}

/*******************************************************************************
 ** Sign the operator out when the server's user inactivity timeout runs out, and warn a minute before. The
 ** server enforces the same timeout at the next request; this is what the operator sees. Shows nothing
 ** unless the server has such a timeout and somebody is signed in.
 *******************************************************************************/
@Composable
fun InactivityLogoff(timeoutSeconds: Int?, signedIn: Boolean, onLogoff: () -> Unit) {
   if (timeoutSeconds == null || timeoutSeconds <= 0 || !signedIn) return
   var remaining by remember(timeoutSeconds) { mutableStateOf<Long?>(null) }
   // A session resumed by a fresh process has seen no action yet: the on-screen timer starts now, while the
   // header still states the full age and the server decides from what it recorded.
   val shownAt = remember(timeoutSeconds) { UserActivity.now() }
   LaunchedEffect(timeoutSeconds)
   {
      while (true) {
         val left = UserActivity.remainingSeconds(timeoutSeconds, shownAt)
         if (left <= 0) {
            remaining = null
            onLogoff()
            break
         }
         remaining = left.takeIf { it <= UserActivity.WARNING_SECONDS }
         delay(1000)
      }
   }
   val left = remaining ?: return
   // A dialog has its own window: touches in it do not reach the activity, so they are recorded here.
   val stay = { UserActivity.record(); remaining = null }
   AlertDialog(
      onDismissRequest = stay,
      confirmButton = { TextButton(onClick = stay) { Text("Stay signed in") } },
      title = { Text("Are you still there?") },
      text = { Text("You will be signed out in $left ${if (left == 1L) "second" else "seconds"} because of inactivity.") }
   )
}
