/*
 * Copyright (C) 2026 Open Transit Software Foundation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.onebusaway.android.ui.home.help

import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test
import org.onebusaway.android.R

class WhatsNewNotesTest {
    @Test
    fun fingerprintUsesEnglishEvenWhenTheDialogIsLocalized() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val english = context.createConfigurationContext(Configuration().apply { setLocale(Locale.ENGLISH) })
        val spanish = context.createConfigurationContext(Configuration().apply { setLocale(Locale.forLanguageTag("es")) })
        val expected = WhatsNewNotes(english.getString(R.string.main_help_whatsnew)).fingerprint

        assertEquals(expected, WhatsNewNotes(english).fingerprint)
        assertEquals(expected, WhatsNewNotes(spanish).fingerprint)
    }
}
