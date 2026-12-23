package pl.synchrofazotron.core.prefs

import android.content.Context
import java.io.File
import java.util.UUID

private var known = ""

/**
 * Tells this phone from the others, so that a device can say who started the
 * music. Random, says nothing about the person, and is not in Android's backup:
 * a new phone set up from it is another phone.
 */
@Synchronized
fun phoneId(context: Context): String {
    if (known.isNotEmpty()) return known
    val file = File(context.applicationContext.noBackupFilesDir, "phone-id")
    val saved = runCatching { file.readText().trim() }.getOrNull().orEmpty()
    known = saved.ifEmpty {
        UUID.randomUUID().toString().replace("-", "").also { id -> runCatching { file.writeText(id) } }
    }
    return known
}
