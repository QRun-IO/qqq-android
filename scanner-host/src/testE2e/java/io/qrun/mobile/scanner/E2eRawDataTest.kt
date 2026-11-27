/* Copyright (c) 2026 QRunIO. SPDX-License-Identifier: Apache-2.0 */
package io.qrun.mobile.scanner

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

/*******************************************************************************
 ** The E2E fixture's text alternative for raw bytes, which `adb shell am broadcast` can send.
 *******************************************************************************/
class E2eRawDataTest {
   private val framed = "]C101095011015300031120101421TEST000123"

   /*******************************************************************************
    ** The decoded text reaches the capture as the same canonical Base64 the byte-array extra produces.
    *******************************************************************************/
   @Test
   fun base64TextDecodesToTheExactBytes() {
      val text = java.util.Base64.getEncoder().encodeToString(framed.toByteArray(Charsets.US_ASCII))
      assertArrayEquals(framed.toByteArray(Charsets.US_ASCII), e2eRawData(null, text))
      assertEquals(text, ScannerCapture.of(framed.substring(3), "LABEL-TYPE-EAN128", e2eRawData(null, text), "]C1").rawDataBase64)
      assertArrayEquals(byteArrayOf(0x00, 0xFF.toByte(), 0x80.toByte()), e2eRawData(null, "AP+A"))
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun byteArrayWinsAndAbsenceStaysAbsent() {
      assertArrayEquals(byteArrayOf(1, 2), e2eRawData(byteArrayOf(1, 2), "AP+A"))
      assertArrayEquals(byteArrayOf(1, 2), e2eRawData(byteArrayOf(1, 2), "not base64"))
      assertNull(e2eRawData(null, null))
   }

   /*******************************************************************************
    ** Anything but canonical padded Base64 is refused, so the driver ignores that broadcast.
    *******************************************************************************/
   @Test
   fun malformedOrNonCanonicalTextIsRefused() {
      for (text in listOf("not base64", "AP+A ", " AP+A", "AP-A", "QQ", "QQ=", "QR==", "AP+A\n")) {
         assertThrows(text, IllegalArgumentException::class.java) { e2eRawData(null, text) }
      }
   }
}
