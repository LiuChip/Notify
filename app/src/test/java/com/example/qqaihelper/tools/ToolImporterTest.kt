package com.example.qqaihelper.tools

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ToolImporterTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var repository: ToolRepository
    private lateinit var policy: ThirdPartyToolPolicy

    @Before
    fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE).edit().clear().commit()
        helper = ScheduleDbHelper(context)
        repository = ToolRepository(helper, temp.newFolder("tools"))
        policy = ThirdPartyToolPolicy(context)
    }

    @After
    fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        context.getSharedPreferences("third_party_tool_policy", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun disabledPolicyRejectsSafUrlAndAgentImportsBeforeOpeningSources() {
        var uriOpens = 0
        var urlOpens = 0
        var agentOpens = 0
        val importer = importer(
            openUri = { uriOpens++; ByteArrayInputStream(validArchive()) },
            openHttps = { urlOpens++; error("Network must not be opened while disabled") },
        )
        val uri = Uri.parse("content://provider/tool.zip")

        assertThrows(IllegalStateException::class.java) { importer.importFromUri(uri) }
        assertThrows(IllegalStateException::class.java) { importer.importFromUrl("https://tools.example/tool.zip") }
        assertThrows(IllegalStateException::class.java) {
            importer.importFromAgent { agentOpens++; ByteArrayInputStream(validArchive()) }
        }

        assertEquals(0, uriOpens)
        assertEquals(0, urlOpens)
        assertEquals(0, agentOpens)
        assertTrue(repository.listByLru().isEmpty())
        assertTrue(File(temp.root, "staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun validSafArchiveIsStoredAsPendingWithoutRunningOrApprovingSource() {
        policy.enableAfterAcknowledgement()
        val bytes = validArchive()
        val importer = importer(openUri = { uri ->
            assertEquals("content://provider/tool.zip", uri.toString())
            ByteArrayInputStream(bytes)
        })

        val tool = importer.importFromUri(Uri.parse("content://provider/tool.zip"))

        assertEquals("Course converter", tool.name)
        assertEquals(listOf("course", "course+json"), tool.extensions)
        assertEquals("Converts course metadata", tool.description)
        assertEquals(ToolRepository.STATUS_PENDING, tool.status)
        assertFalse(tool.builtin)
        assertEquals("# inert source\n", File(tool.scriptPath).readText())
        assertTrue(repository.approvalFor(tool.id) == null)
        assertEquals(tool, repository.get(tool.id))
        assertTrue(File(temp.root, "staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsMissingManifestFieldsPathTraversalAndUnexpectedEntriesWithoutDatabaseWrites() {
        policy.enableAfterAcknowledgement()
        val importer = importer()
        val malformed = listOf(
            archive("""{"extensions":["course"],"description":"ok","script":"tool.py"}"""),
            archive("""{"name":"No extensions","description":"ok","script":"tool.py"}"""),
            archive("""{"name":"No script","extensions":["course"],"description":"ok"}"""),
            archive("""{"name":"Traversal","extensions":["course"],"description":"ok","script":"../tool.py"}"""),
            archive(
                """{"name":"Extra","extensions":["course"],"description":"ok","script":"tool.py"}""",
                extraEntries = mapOf("nested/evil.py" to "print('outside')"),
            ),
        )

        malformed.forEach { bytes ->
            assertThrows(IllegalArgumentException::class.java) {
                importer.importFromAgent { ByteArrayInputStream(bytes) }
            }
        }
        assertTrue(repository.listByLru().isEmpty())
        assertTrue(File(temp.root, "staging").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun rejectsNonHttpsAndPackagesLargerThanOneMiB() {
        policy.enableAfterAcknowledgement()
        var opened = false
        val importer = importer(openHttps = { opened = true; error("Non-HTTPS URL must not be opened") })

        assertThrows(IllegalArgumentException::class.java) {
            importer.importFromUrl("http://tools.example/tool.zip")
        }
        assertFalse(opened)
        assertThrows(IllegalArgumentException::class.java) {
            importer.importFromAgent { ByteArrayInputStream(ByteArray(1024 * 1024 + 1)) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            importer.importFromAgent { ByteArrayInputStream(archive(
                """{"name":"Bomb","extensions":["course"],"description":"ok","script":"tool.py"}""",
                sourceBody = "x".repeat(1024 * 1024 + 1),
            )) }
        }
        assertTrue(repository.listByLru().isEmpty())
        assertTrue(File(temp.root, "staging").listFiles().orEmpty().isEmpty())
    }

    private fun importer(
        openUri: (Uri) -> java.io.InputStream? = { ByteArrayInputStream(validArchive()) },
        openHttps: (java.net.URL) -> javax.net.ssl.HttpsURLConnection = { error("Unexpected HTTPS connection") },
    ) = ToolImporter(policy, repository, File(temp.root, "staging"), openUri, openHttps)

    private fun validArchive() = archive(
        """{"name":"Course converter","extensions":[".course","course+json"],"description":"Converts course metadata","script":"tool.py"}""",
    )

    private fun archive(
        manifest: String,
        sourceName: String = "tool.py",
        extraEntries: Map<String, String> = emptyMap(),
        sourceBody: String = "# inert source\n",
    ): ByteArray =
        ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { zip ->
                zip.putNextEntry(ZipEntry("manifest.json"))
                zip.write(manifest.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(sourceName))
                zip.write(sourceBody.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
                extraEntries.forEach { (name, body) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(body.toByteArray(Charsets.UTF_8))
                    zip.closeEntry()
                }
            }
            output.toByteArray()
        }
}
