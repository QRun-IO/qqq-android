/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package io.qrun.mobile.scanner

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/*******************************************************************************
 **
 *******************************************************************************/
class UserActivityTest {
   private var now = 0L
   private val systemClock = UserActivity.clock

   /*******************************************************************************
    **
    *******************************************************************************/
   @Before
   fun useAFakeClock() {
      now = 7_200_000L
      UserActivity.clock = { now }
      UserActivity.reset()
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @After
   fun restoreTheClock() {
      UserActivity.clock = systemClock
      UserActivity.reset()
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun beforeAnyUserActionNothingIsAssumedInTheUsersFavour() {
      assertEquals(7200L, UserActivity.ageSeconds())
      assertTrue(UserActivity.remainingSeconds(900) <= 0)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun ageIsWholeSecondsSinceTheLastUserActionAndNeverNegative() {
      UserActivity.record()
      assertEquals(0L, UserActivity.ageSeconds())
      now += 999
      assertEquals(0L, UserActivity.ageSeconds())
      now += 60_501
      assertEquals(61L, UserActivity.ageSeconds())
      now -= 120_000
      assertEquals(0L, UserActivity.ageSeconds())
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun timePassingAloneNeverCountsOnlyARecordedActionDoes() {
      UserActivity.record()
      now += 899_000
      assertEquals(1L, UserActivity.remainingSeconds(900))
      now += 1_000
      assertEquals(0L, UserActivity.remainingSeconds(900))
      now += 600_000
      assertEquals(-600L, UserActivity.remainingSeconds(900))
      UserActivity.record()
      assertEquals(900L, UserActivity.remainingSeconds(900))
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun theOnScreenTimerOfAResumedSessionStartsWhenItIsShownTheHeaderDoesNot() {
      val shownAt = UserActivity.now()
      now += 30_000
      assertEquals(870L, UserActivity.remainingSeconds(900, shownAt))
      assertEquals(mapOf("X-QQQ-User-Activity-Age" to "7230"), UserActivity.header())
      UserActivity.record()
      now += 10_000
      assertEquals(890L, UserActivity.remainingSeconds(900, shownAt))
      assertEquals(mapOf("X-QQQ-User-Activity-Age" to "10"), UserActivity.header())
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun everySessionRequestStatesTheAgeInTheUiApiHeader() {
      UserActivity.record()
      now += 42_000
      assertEquals(mapOf("X-QQQ-User-Activity-Age" to "42"), UserActivity.header())
      assertEquals("X-QQQ-User-Activity-Age", UserActivity.HEADER)
      assertEquals(60, UserActivity.WARNING_SECONDS)
   }
}
