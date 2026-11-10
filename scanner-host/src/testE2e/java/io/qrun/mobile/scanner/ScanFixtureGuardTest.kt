/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package io.qrun.mobile.scanner

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*******************************************************************************
 ** The fixture driver exists off the disposable E2E package only on an Android emulator.
 *******************************************************************************/
class ScanFixtureGuardTest {
   private val hardware = "ranchu"
   private val product = "sdk_gphone64_x86_64"
   private val model = "sdk_gphone64_x86_64"
   private val fingerprint = "google/sdk_gphone64_x86_64/emu64xa:15/AE3A.240806.043/12960925:userdebug/dev-keys"
   private val handheld = "Zebra/TC22/TC22:13/13-00-00.00-TG-U00-STD/000:user/release-keys"

   /*******************************************************************************
    ** Values as an API 35 Google APIs emulator image reports them, and an older generic image.
    *******************************************************************************/
   @Test
   fun sdkEmulatorImagesAreRecognised() {
      assertTrue(isAndroidEmulator(hardware, product, model, fingerprint))
      assertTrue(isAndroidEmulator("goldfish", "sdk_x86", "Android SDK built for x86", "generic/sdk_x86/generic_x86:9/PSR1.180720.075/5124027:userdebug/test-keys"))
   }

   /*******************************************************************************
    ** Fake handheld values: nothing about a real device may pass, whatever it is.
    *******************************************************************************/
   @Test
   fun realHardwareIsRefused() {
      assertFalse(isAndroidEmulator("qcom", "TC22", "TC22", handheld))
      assertFalse(isAndroidEmulator("qcom", "MC9400", "MC9400", "Zebra/MC9400/MC9400:13/13-00-00.00-TG-U00-STD/000:user/release-keys"))
      assertFalse(isAndroidEmulator(null, null, null, null))
      assertFalse(isAndroidEmulator("", "", "", ""))
   }

   /*******************************************************************************
    ** Every signal is required; one emulator-looking property on otherwise real values proves nothing.
    *******************************************************************************/
   @Test
   fun everySignalMustAgree() {
      assertFalse(isAndroidEmulator("qcom", product, model, fingerprint))
      assertFalse(isAndroidEmulator("ranchu2", product, model, fingerprint))
      assertFalse(isAndroidEmulator(hardware, "TC22", model, fingerprint))
      assertFalse(isAndroidEmulator(hardware, "sdk", model, fingerprint))
      assertFalse(isAndroidEmulator(hardware, product, "TC22", fingerprint))
      assertFalse(isAndroidEmulator(hardware, product, model, handheld))
      assertFalse(isAndroidEmulator(hardware, product, model, "google/sdk_gphone64_arm64/emu64a:15/AE3A.240806.043/12960925:userdebug/dev-keys"))
      assertFalse(isAndroidEmulator(hardware, product, model, null))
      assertFalse(isAndroidEmulator("ranchu", "TC22", "TC22", handheld))
   }

   /*******************************************************************************
    ** The disposable E2E package keeps its behaviour; the normal application ID is emulator-only.
    *******************************************************************************/
   @Test
   fun onlyTheE2ePackageIsExemptFromTheEmulatorRule() {
      assertTrue(scanFixtureAllowed("io.qrun.mobile.scanner.e2e", "qcom", "TC22", "TC22", handheld))
      assertFalse(scanFixtureAllowed("io.qrun.mobile.scanner", "qcom", "TC22", "TC22", handheld))
      assertFalse(scanFixtureAllowed("io.qrun.mobile.scanner.qa", "qcom", "TC22", "TC22", handheld))
      assertFalse(scanFixtureAllowed("io.qrun.mobile.scanner.e2e.other", "qcom", "TC22", "TC22", handheld))
      assertTrue(scanFixtureAllowed("io.qrun.mobile.scanner", hardware, product, model, fingerprint))
   }
}
