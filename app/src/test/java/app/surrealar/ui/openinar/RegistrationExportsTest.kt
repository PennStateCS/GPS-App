package app.surrealar.ui.openinar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class RegistrationExportsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun pruneRemovesExpiredShareCopiesOnly() {
        val cache = temp.root
        val expired = RegistrationExports.create(cache, ".json")
        val recent = RegistrationExports.create(cache, ".csv")
        val expiredReport = RegistrationExports.create(cache, ".txt")
        val unrelated = File(expired.parentFile, "other.json").apply { writeText("{}") }
        val now = System.currentTimeMillis()
        val old = now - TimeUnit.HOURS.toMillis(25)
        assertTrue(expired.setLastModified(old))
        assertTrue(unrelated.setLastModified(old))
        assertTrue(expiredReport.setLastModified(old))

        RegistrationExports.prune(cache, now)

        assertFalse(expired.exists())
        assertFalse(expiredReport.exists())
        assertTrue(recent.exists())
        assertTrue(unrelated.exists())
    }
}
