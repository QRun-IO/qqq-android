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

package com.kingsrook.qqq.frontend.android.core.model.metadata

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*******************************************************************************
 ** Current QQQ core serializes widget icons as plain strings and sends
 ** summary-only help entries; the decoder must accept those shapes and the
 ** older object/content shapes.
 *******************************************************************************/
class MetadataDecodingTest {
   private val json = Json { ignoreUnknownKeys = true }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun widgetIconAsStringDecodes() {
      val widget = json.decodeFromString<QWidgetMetaData>("""{"name":"w","type":"table","icon":"troubleshoot"}""")
      assertEquals(JsonPrimitive("troubleshoot"), widget.icon)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun widgetIconAsObjectStillDecodes() {
      val widget = json.decodeFromString<QWidgetMetaData>("""{"name":"w","type":"table","icon":{"name":"troubleshoot"}}""")
      assertTrue(widget.icon is JsonObject)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun widgetWithoutIconDecodes() {
      assertNull(json.decodeFromString<QWidgetMetaData>("""{"name":"w","type":"table"}""").icon)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun summaryOnlyHelpDecodes() {
      val help = json.decodeFromString<QHelpContent>("""{"summary":"short help","roles":["ALL_SCREENS"]}""")
      assertEquals("short help", help.summary)
      assertNull(help.content)
      assertNull(help.format)
   }

   /*******************************************************************************
    **
    *******************************************************************************/
   @Test
   fun contentHelpStillDecodes() {
      val help = json.decodeFromString<QHelpContent>("""{"content":"body","format":"TEXT"}""")
      assertEquals("body", help.content)
      assertEquals("TEXT", help.format)
      assertNull(help.summary)
   }
}
