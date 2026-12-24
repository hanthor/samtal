package dev.send.matrix

import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecoveryKeyVaultTest {
    @Test
    fun theKeyIsNotSavedUnderTheAccountsLogin() {
        assertEquals("@a:example.org recovery key", recoveryKeyId("@a:example.org"))
    }

    @Test
    fun theAccountPasswordIsNeverUsedAsAKey() {
        assertNull(pickedRecoveryKey("@a:example.org", "hunter2 hunter2"))
        assertNull(pickedRecoveryKey("a", ""))
    }

    @Test
    fun aPhraseSavedAsAKeyIsUsed() {
        assertEquals("a long phrase", pickedRecoveryKey(recoveryKeyId("@a:example.org"), "a long phrase"))
    }

    @Test
    fun cancellingAndHavingNoneAreNotFailures() {
        assertEquals(KeySaved.Cancelled, saveFailed(CreateCredentialCancellationException()))
        assertEquals(KeySaved.Unavailable, saveFailed(CreateCredentialUnknownException()))
        assertEquals(SavedKey.Cancelled, loadFailed(GetCredentialCancellationException()))
        assertEquals(SavedKey.None, loadFailed(NoCredentialException()))
        assertEquals(SavedKey.Unavailable, loadFailed(GetCredentialUnknownException()))
    }
}
