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
package org.onebusaway.android.database.oba

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One stop's arrivals/departures filter (#851), stored as the enum name. A stop with no row shows
 * both; the repository clears the row instead of storing "BOTH", so the table only holds real
 * filters.
 */
@Entity(tableName = "stop_arrival_departure_filters", primaryKeys = ["stop_id"])
data class StopArrivalDepartureFilterRecord(
    @ColumnInfo(name = "stop_id") val stopId: String,
    @ColumnInfo(name = "filter") val filter: String
)

@Dao
interface StopArrivalDepartureFilterDao {

    /** The filter stored for [stopId], re-emitting on every change; null means no filter (both). */
    @Query("SELECT filter FROM stop_arrival_departure_filters WHERE stop_id = :stopId")
    fun observeFilter(stopId: String): Flow<String?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: StopArrivalDepartureFilterRecord)

    @Query("DELETE FROM stop_arrival_departure_filters WHERE stop_id = :stopId")
    suspend fun clear(stopId: String)
}
