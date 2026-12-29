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
package org.onebusaway.android.app

import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeps the restored destination-reminder entry points from being hidden by a flag regression. */
class DestinationReminderFeatureFlagTest {

    @Test
    fun destinationRemindersAreEnabled() {
        assertTrue(FeatureFlags.DESTINATION_REMINDERS)
    }
}
