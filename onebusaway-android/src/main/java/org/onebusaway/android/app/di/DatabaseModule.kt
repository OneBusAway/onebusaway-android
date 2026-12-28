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
package org.onebusaway.android.app.di

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import org.onebusaway.android.database.AppDatabase
import org.onebusaway.android.database.MIGRATION_10_11
import org.onebusaway.android.database.MIGRATION_11_12
import org.onebusaway.android.database.MIGRATION_12_13
import org.onebusaway.android.database.MIGRATION_13_14
import org.onebusaway.android.database.MIGRATION_14_15
import org.onebusaway.android.database.MIGRATION_1_2
import org.onebusaway.android.database.MIGRATION_2_3
import org.onebusaway.android.database.MIGRATION_3_4
import org.onebusaway.android.database.MIGRATION_4_5
import org.onebusaway.android.database.MIGRATION_5_6
import org.onebusaway.android.database.MIGRATION_6_7
import org.onebusaway.android.database.MIGRATION_7_8
import org.onebusaway.android.database.MIGRATION_8_9
import org.onebusaway.android.database.MIGRATION_9_10
import org.onebusaway.android.database.oba.DefaultImportGate
import org.onebusaway.android.database.oba.ImportGate
import org.onebusaway.android.database.oba.LegacyDataImporter
import org.onebusaway.android.database.oba.LegacyImportDao
import org.onebusaway.android.database.oba.MapStopCacheDao
import org.onebusaway.android.database.oba.NavigationSessionDao
import org.onebusaway.android.database.oba.PinnedTripDao
import org.onebusaway.android.database.oba.RegionDao
import org.onebusaway.android.database.oba.RouteDao
import org.onebusaway.android.database.oba.ServiceAlertDao
import org.onebusaway.android.database.oba.StopArrivalDepartureFilterDao
import org.onebusaway.android.database.oba.StopDao
import org.onebusaway.android.database.oba.StopHiddenRouteDao
import org.onebusaway.android.database.oba.TripDao
import org.onebusaway.android.database.survey.dao.StudiesDao
import org.onebusaway.android.database.survey.dao.SurveysDao
import org.onebusaway.android.database.widealerts.dao.AlertDao
import org.onebusaway.android.preferences.PreferencesRepository

/**
 * Provides the unified Room [AppDatabase] and its DAOs to Hilt-managed code (storage-modernization).
 * Hilt is the *sole* owner of the [AppDatabase] singleton: the few bare-[Context] callers (e.g. Backup,
 * and the GTFS alert fetcher) reach this same instance via [DatabaseEntryPoint]. Because nothing ever
 * closes/rebuilds it out-of-band (a backup restore now merges rows in place rather than swapping the
 * file), no consumer can end up holding a stale/closed instance.
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {

    @Provides
    @Singleton
    fun provideAppDatabase(@ApplicationContext context: Context): AppDatabase = Room.databaseBuilder(
        context.applicationContext,
        AppDatabase::class.java,
        AppDatabase.DATABASE_NAME
    ).addMigrations(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5,
        MIGRATION_5_6,
        MIGRATION_6_7,
        MIGRATION_7_8,
        MIGRATION_8_9,
        MIGRATION_9_10,
        MIGRATION_10_11,
        MIGRATION_11_12,
        MIGRATION_12_13,
        MIGRATION_13_14,
        MIGRATION_14_15
    ).build()

    @Provides
    fun provideLegacyImportDao(db: AppDatabase): LegacyImportDao = db.legacyImportDao()

    @Provides
    fun provideServiceAlertDao(db: AppDatabase): ServiceAlertDao = db.serviceAlertDao()

    @Provides
    fun provideStopDao(db: AppDatabase): StopDao = db.stopDao()

    @Provides
    fun provideRouteDao(db: AppDatabase): RouteDao = db.routeDao()

    @Provides
    fun provideTripDao(db: AppDatabase): TripDao = db.tripDao()

    @Provides
    fun provideRegionDao(db: AppDatabase): RegionDao = db.regionDao()

    @Provides
    fun provideNavigationSessionDao(db: AppDatabase): NavigationSessionDao = db.navigationSessionDao()

    @Provides
    fun provideMapStopCacheDao(db: AppDatabase): MapStopCacheDao = db.mapStopCacheDao()

    @Provides
    fun providePinnedTripDao(db: AppDatabase): PinnedTripDao = db.pinnedTripDao()

    @Provides
    fun provideStopHiddenRouteDao(db: AppDatabase): StopHiddenRouteDao = db.stopHiddenRouteDao()

    @Provides
    fun provideStopArrivalDepartureFilterDao(db: AppDatabase): StopArrivalDepartureFilterDao = db.stopArrivalDepartureFilterDao()

    @Provides
    fun provideStudiesDao(db: AppDatabase): StudiesDao = db.studiesDao()

    @Provides
    fun provideSurveysDao(db: AppDatabase): SurveysDao = db.surveysDao()

    @Provides
    fun provideAlertDao(db: AppDatabase): AlertDao = db.alertsDao()

    @Provides
    fun provideImportGate(impl: DefaultImportGate): ImportGate = impl

    @Provides
    @Singleton
    fun provideLegacyDataImporter(
        @ApplicationContext context: Context,
        db: AppDatabase,
        prefs: PreferencesRepository
    ): LegacyDataImporter = LegacyDataImporter(context, db, prefs)
}
