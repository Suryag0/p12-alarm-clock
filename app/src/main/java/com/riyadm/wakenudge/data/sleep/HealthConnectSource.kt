package com.riyadm.wakenudge.data.sleep

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.riyadm.wakenudge.domain.sleep.HealthSession
import com.riyadm.wakenudge.domain.sleep.HealthStage
import com.riyadm.wakenudge.domain.sleep.HealthStageType
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The only code that reads Health Connect. It is the phone's own store (part of Android from version 14, an app before
 * that), so nothing here goes over the network. Reading sleep is all it can do: the manifest asks for READ_SLEEP alone.
 */
@Singleton
class HealthConnectSource @Inject constructor(@ApplicationContext private val context: Context) : HealthSleepSource {
    override val ownPackage: String get() = context.packageName

    override fun availability(): HealthAvailability = when (HealthConnectClient.getSdkStatus(context)) {
        HealthConnectClient.SDK_AVAILABLE -> HealthAvailability.AVAILABLE
        // The library says "update" for an app that is too old and for one that is not there at all.
        HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED ->
            if (runCatching { context.packageManager.getPackageInfo(PROVIDER, 0) }.isSuccess) HealthAvailability.UPDATE_NEEDED else HealthAvailability.UNAVAILABLE
        else -> HealthAvailability.UNAVAILABLE
    }

    private fun client() = HealthConnectClient.getOrCreate(context)

    override suspend fun canRead(): Boolean = READ_SLEEP in client().permissionController.getGrantedPermissions()

    override suspend fun read(fromMs: Long, toMs: Long, page: String?): HealthPage {
        val response = client().readRecords(
            ReadRecordsRequest(
                recordType = SleepSessionRecord::class,
                timeRangeFilter = TimeRangeFilter.between(Instant.ofEpochMilli(fromMs), Instant.ofEpochMilli(toMs)),
                pageSize = PAGE_SIZE,
                pageToken = page,
            ),
        )
        return HealthPage(response.records.map(::toSession), response.pageToken)
    }

    /** Apps with an icon on the home screen are visible to this app already (see `queries` in the manifest). */
    override fun appLabel(packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().trim().takeIf { it.isNotEmpty() && it != packageName }
    }.getOrNull()

    companion object {
        const val READ_SLEEP = "android.permission.health.READ_SLEEP"

        /** Health Connect before it became part of Android. */
        const val PROVIDER = "com.google.android.apps.healthdata"

        /** A night can hold hundreds of stages, and before Android 14 a page has to fit in one binder call. */
        private const val PAGE_SIZE = 50

        fun toSession(record: SleepSessionRecord) = HealthSession(
            startMs = record.startTime.toEpochMilli(),
            endMs = record.endTime.toEpochMilli(),
            packageName = record.metadata.dataOrigin.packageName,
            stages = record.stages.map { HealthStage(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), stageType(it.stage)) },
            startOffset = record.startZoneOffset,
            endOffset = record.endZoneOffset,
        )

        fun stageType(stage: Int): HealthStageType = when (stage) {
            SleepSessionRecord.STAGE_TYPE_AWAKE -> HealthStageType.AWAKE
            SleepSessionRecord.STAGE_TYPE_SLEEPING -> HealthStageType.SLEEPING
            SleepSessionRecord.STAGE_TYPE_OUT_OF_BED -> HealthStageType.OUT_OF_BED
            SleepSessionRecord.STAGE_TYPE_LIGHT -> HealthStageType.LIGHT
            SleepSessionRecord.STAGE_TYPE_DEEP -> HealthStageType.DEEP
            SleepSessionRecord.STAGE_TYPE_REM -> HealthStageType.REM
            SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED -> HealthStageType.AWAKE_IN_BED
            // STAGE_TYPE_UNKNOWN, and whatever a later version adds.
            else -> HealthStageType.UNKNOWN
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class HealthSleepModule {
    @Binds abstract fun source(source: HealthConnectSource): HealthSleepSource
}
