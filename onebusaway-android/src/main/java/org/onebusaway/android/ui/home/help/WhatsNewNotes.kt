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

import android.content.Context
import android.content.res.Configuration
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import org.onebusaway.android.R

/** Compare the same text across locale changes. The dialog still uses the rider's language. */
@Singleton
class WhatsNewNotes internal constructor(englishText: String) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        context.createConfigurationContext(Configuration().apply { setLocale(Locale.ENGLISH) })
            .getString(R.string.main_help_whatsnew)
    )

    val fingerprint: String = MessageDigest.getInstance("SHA-256")
        .digest(englishText.toByteArray())
        .toHexString()
}
