package ru.mailchat.ut.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import ru.mailchat.app.ProfileContext
import ru.mailchat.app.ProfileId
import ru.mailchat.app.ProfileRecord
import ru.mailchat.ut.api.TransferId

class UtWorkManagerProfilePolicyTest {
    private fun profile(legacy: Boolean): ProfileContext {
        val id = ProfileId.create()
        return ProfileContext(
            ProfileRecord(
                id = id,
                utNamespace = "ut-${id.value}",
                displayName = if (legacy) "Legacy" else "Additional",
                createdAt = 1L,
                updatedAt = 1L,
                usesLegacyIdentityStorage = legacy
            )
        )
    }

    @Test fun legacyDispatchAndRecoveryNamesRemainBackwardCompatible() {
        val legacy = profile(legacy = true)
        val transferId = TransferId("transfer-legacy-01")

        assertEquals("ut-dispatch-transfer-legacy-01", WorkManagerUtDispatchScheduler.dispatchWorkName(transferId, legacy))
        assertEquals("ut-outbox-recovery", WorkManagerUtDispatchScheduler.recoveryWorkName(legacy))
    }

    @Test fun additionalProfilesGetIndependentDispatchAndRecoveryNames() {
        val first = profile(legacy = false)
        val second = profile(legacy = false)
        val transferId = TransferId("transfer-shared-01")

        val firstDispatch = WorkManagerUtDispatchScheduler.dispatchWorkName(transferId, first)
        val secondDispatch = WorkManagerUtDispatchScheduler.dispatchWorkName(transferId, second)

        assertNotEquals(firstDispatch, secondDispatch)
        assertEquals("ut-dispatch-${first.profileId.value}-transfer-shared-01", firstDispatch)
        assertEquals("ut-outbox-recovery-${first.profileId.value}", WorkManagerUtDispatchScheduler.recoveryWorkName(first))
        assertEquals("ut-outbox-recovery-${second.profileId.value}", WorkManagerUtDispatchScheduler.recoveryWorkName(second))
        assertNotEquals(
            WorkManagerUtDispatchScheduler.profileTag(first),
            WorkManagerUtDispatchScheduler.profileTag(second)
        )
    }


    @Test fun startupRecoveryIncludesLegacyOwnerWhenAnotherProfileIsActive() {
        val active = profile(legacy = false)
        val legacy = profile(legacy = true)

        val selected = UtRecoveryProfilePolicy.profilesToRecover(active, legacy)

        assertEquals(listOf(active, legacy), selected)
    }

    @Test fun startupRecoveryDoesNotDuplicateLegacyOwnerWhenItIsActive() {
        val legacy = profile(legacy = true)

        val selected = UtRecoveryProfilePolicy.profilesToRecover(legacy, legacy)

        assertEquals(listOf(legacy), selected)
    }

    @Test fun startupRecoveryWorksWithoutLegacyOwner() {
        val active = profile(legacy = false)

        assertEquals(
            listOf(active),
            UtRecoveryProfilePolicy.profilesToRecover(active, null)
        )
    }

    @Test fun missingProfileContextRetainsLegacyWorkNamesForOldCallers() {
        val transferId = TransferId("transfer-old-call-01")

        assertEquals("ut-dispatch-transfer-old-call-01", WorkManagerUtDispatchScheduler.workName(transferId))
        assertEquals("ut-outbox-recovery", WorkManagerUtDispatchScheduler.recoveryWorkName(null))
    }
}
