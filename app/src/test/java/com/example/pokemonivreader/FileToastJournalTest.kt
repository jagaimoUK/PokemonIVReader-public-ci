package com.example.pokemonivreader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class FileToastJournalTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    @Test fun writeIsReadableFromNewJournalAndClearPersists() {
        val receipt = ToastReceipt(0, ToastMode.DEFAULT)
        assertNull(FileToastJournal(context).get())
        FileToastJournal(context).put(receipt)
        assertEquals(receipt, FileToastJournal(context).get())
        FileToastJournal(context).clear()
        assertNull(FileToastJournal(context).get())
    }
    @Test fun corruptedJournalDoesNotAllowSuppression() {
        val path = File(context.noBackupFilesDir, "system-toast-restore-v1.txt")
        path.writeText("corrupt")
        var writes = 0
        val access = object : SystemToastAccess {
            override fun read(user: Int) = ToastMode.ALLOW
            override fun compareAndSet(user: Int, before: ToastMode, after: ToastMode): Boolean {
                writes++
                return true
            }
        }
        assertThrows(IllegalStateException::class.java) {
            SystemToastPolicy(FileToastJournal(context), access).perform(0, ToastAction.SUPPRESS)
        }
        assertEquals(0, writes)
        assertEquals("corrupt", path.readText())
    }
}
