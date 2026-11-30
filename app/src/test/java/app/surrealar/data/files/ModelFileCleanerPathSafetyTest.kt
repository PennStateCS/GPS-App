package app.surrealar.data.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Adversarial path cases for the deletion containment rules.
 *
 * These guard a path that deletes the user's files. The implementation was rewritten to drop
 * `java.nio.file` (API 26 against `minSdk` 24), so the containment and traversal rules are now
 * expressed with `java.io.File` canonical paths — exactly the kind of rewrite where an off-by-one
 * in a prefix comparison silently widens what can be deleted.
 *
 * The existing [ModelFileCleanerTest] covers the ordinary cases and symlinks. This covers the
 * shapes an attacker-ish or merely unlucky path can take.
 */
class ModelFileCleanerPathSafetyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun root(): File = tmp.newFolder("files", "models")

    @Test
    fun siblingDirectoryWithSharedPrefixIsNotInsideTheRoot() {
        val models = root()
        // "models2" shares the "models" prefix as a string but is a different directory.
        val sibling = File(models.parentFile, "models2").apply { mkdirs() }
        val victim = File(sibling, "keep.glb").apply { writeText("keep") }

        assertNull("a sibling sharing the root's name prefix must not resolve",
            ModelFileCleaner.deletionTarget(victim, models))
        assertFalse(ModelFileCleaner.deleteModelFile(victim.absolutePath, models))
        assertTrue("file outside the root must survive", victim.exists())
    }

    @Test
    fun parentTraversalCannotEscapeTheRoot() {
        val models = root()
        val outside = File(models.parentFile, "secret.glb").apply { writeText("secret") }
        val traversal = File(models, "../secret.glb")

        assertNull(ModelFileCleaner.deletionTarget(traversal, models))
        assertFalse(ModelFileCleaner.deleteModelFile(traversal.absolutePath, models))
        assertTrue("traversal must not delete outside the root", outside.exists())
    }

    @Test
    fun theRootItselfIsNeverADeletionTarget() {
        val models = root()
        File(models, "a.glb").writeText("a")
        assertNull(ModelFileCleaner.deletionTarget(models, models))
        assertFalse(ModelFileCleaner.deleteModelFile(models.absolutePath, models))
        assertTrue("the models root must survive", models.exists())
    }

    @Test
    fun deeplyNestedFileResolvesToItsTopLevelBundle() {
        val models = root()
        val bundle = File(models, "bundle").apply { mkdirs() }
        val deep = File(bundle, "a/b/c/d/e").apply { mkdirs() }
        val leaf = File(deep, "texture.png").apply { writeText("png") }
        val sibling = File(models, "untouched.glb").apply { writeText("keep") }

        assertEquals("a nested file must resolve to its top-level bundle folder",
            bundle.canonicalFile, ModelFileCleaner.deletionTarget(leaf, models))
        assertTrue(ModelFileCleaner.deleteModelFile(leaf.absolutePath, models))
        assertFalse("the whole bundle goes", bundle.exists())
        assertTrue("an unrelated sibling stays", sibling.exists())
        assertTrue(models.exists())
    }

    @Test
    fun namesWithSpacesUnicodeAndDotsAreHandled() {
        val models = root()
        val odd = File(models, "Survey Site éü — v1.2").apply { mkdirs() }
        val leaf = File(odd, "model.final.glb").apply { writeText("x") }

        assertEquals(odd.canonicalFile, ModelFileCleaner.deletionTarget(leaf, models))
        assertTrue(ModelFileCleaner.deleteModelFile(leaf.absolutePath, models))
        assertFalse(odd.exists())
    }

    @Test
    fun missingAndBlankPathsAreNoOps() {
        val models = root()
        assertFalse(ModelFileCleaner.deleteModelFile(null, models))
        assertFalse(ModelFileCleaner.deleteModelFile("", models))
        assertFalse(ModelFileCleaner.deleteModelFile("   ", models))
        assertFalse(ModelFileCleaner.deleteModelFile(File(models, "ghost.glb").absolutePath, models))
        assertTrue(models.exists())
    }

    @Test
    fun thumbnailNestedBelowTheRootDoesNotTakeItsFolder() {
        val thumbs = tmp.newFolder("files", "thumbnails")
        val sub = File(thumbs, "sub").apply { mkdirs() }
        val nested = File(sub, "t.png").apply { writeText("png") }

        // A nested path resolves to its parent folder, which is not the file itself, so the
        // thumbnail deleter must refuse rather than remove the folder.
        ModelFileCleaner.deleteThumbnailFile(nested.absolutePath, thumbs)
        assertTrue("nested thumbnail must not be deleted", nested.exists())
        assertTrue("and its folder must survive", sub.exists())
    }

    @Test
    fun thumbnailDirectlyInTheRootIsDeletedAndOthersAreNot() {
        val thumbs = tmp.newFolder("files", "thumbnails")
        val mine = File(thumbs, "mine.png").apply { writeText("png") }
        val other = File(thumbs, "other.png").apply { writeText("png") }

        ModelFileCleaner.deleteThumbnailFile(mine.absolutePath, thumbs)
        assertFalse(mine.exists())
        assertTrue(other.exists())
    }

    @Test
    fun aDirectoryIsNotDeletedByTheThumbnailPath() {
        val thumbs = tmp.newFolder("files", "thumbnails")
        val dir = File(thumbs, "adirectory").apply { mkdirs() }
        File(dir, "inner.png").writeText("png")

        ModelFileCleaner.deleteThumbnailFile(dir.absolutePath, thumbs)
        assertTrue("deleteThumbnailFile only removes regular files", dir.exists())
    }

    @Test
    fun safeTreeListsEveryEntryWithChildrenBeforeParents() {
        val models = root()
        val bundle = File(models, "b").apply { mkdirs() }
        File(bundle, "one.bin").writeText("1")
        val sub = File(bundle, "sub").apply { mkdirs() }
        File(sub, "two.bin").writeText("2")

        val tree = ModelFileCleaner.safeTree(bundle, models)
        assertTrue("tree must be resolvable", tree != null)
        val names = tree!!.map { it.name }
        assertTrue(names.containsAll(listOf("b", "one.bin", "sub", "two.bin")))
        // Deletion walks the list in reverse, so every descendant must appear after its parent.
        assertTrue("parent must precede its children",
            names.indexOf("b") < names.indexOf("one.bin") && names.indexOf("b") < names.indexOf("sub"))
        assertTrue(names.indexOf("sub") < names.indexOf("two.bin"))
    }
}
