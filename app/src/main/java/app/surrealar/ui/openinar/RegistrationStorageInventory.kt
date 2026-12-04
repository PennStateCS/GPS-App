package app.surrealar.ui.openinar

import java.io.File
import java.security.MessageDigest

/**
 * Read-only inventory of private registration storage. The hashed anchor key is compared
 * against the current database, not used to infer an identity for deleted points.
 * AtomicFile sidecars are grouped with their primary record. No file is read or repaired.
 * Results are advisory snapshots, not a deletion manifest or proof of model/provenance validity.
 */
internal object RegistrationStorageInventory {
    private val keyPattern = Regex("[0-9a-f]{64}")
    fun ownerKey(id: String): String = MessageDigest.getInstance("SHA-256")
        .digest(id.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 255) }

    data class Counts(val current: Int, val missingAnchor: Int, val missingModelLink: Int, val unknown: Int) {
        val total get() = current + missingAnchor + missingModelLink + unknown
    }
    data class Report(val drafts: Counts, val archives: Counts, val historyOwners: Counts) {
        fun format(receipts: Long): String = buildString {
            fun section(label: String, count: Counts) {
                appendLine("$label: ${count.total}")
                appendLine("  Current anchor with model: ${count.current}")
                appendLine("  Anchor absent: ${count.missingAnchor}")
                appendLine("  Model link absent: ${count.missingModelLink}")
                appendLine("  Unrecognized storage key: ${count.unknown}")
            }
            section("Recovery drafts", drafts)
            section("Calibration snapshots", archives)
            section("History folders", historyOwners)
            appendLine("Durable save receipts: $receipts")
            appendLine()
            append("Read-only inventory. Existing owners may still have stale model bytes or provenance. " +
                "Records for absent owners are retained for audit or backup recovery. Receipts are never age-evicted.")
        }
    }

    private fun children(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        return requireNotNull(dir.listFiles()) { "Could not list registration storage" }.toList()
    }

    fun scan(root: File, owners: Map<String, Boolean>): Report {
        fun classify(keys: Collection<String>): Counts = Counts(
            keys.count { keyPattern.matches(it) && owners[it] == true },
            keys.count { keyPattern.matches(it) && it !in owners },
            keys.count { keyPattern.matches(it) && owners[it] == false },
            keys.count { !keyPattern.matches(it) },
        )
        fun flat(name: String): Counts {
            val keys = children(File(root,name)).map { file ->
                val n = file.name.removeSuffix(".bak").removeSuffix(".new")
                if (n.endsWith(".json")) n.removeSuffix(".json") else "unknown:${file.name}"
            }.toSet()
            return classify(keys)
        }
        return Report(flat("registration_drafts"),flat("registration_archives"),
            classify(children(File(root,"registration_history")).map { it.name }))
    }
}
