package com.example.qqaihelper.tools

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.qqaihelper.data.ScheduleDbHelper
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FormatRouterTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var helper: ScheduleDbHelper
    private lateinit var scripts: File
    private lateinit var repository: ToolRepository

    @Before fun setUp() {
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        helper = ScheduleDbHelper(context)
        scripts = File(context.cacheDir, "format-router-test").apply { deleteRecursively(); mkdirs() }
        repository = ToolRepository(helper, scripts)
    }

    @After fun tearDown() {
        helper.close()
        context.deleteDatabase(ScheduleDbHelper.DATABASE_NAME)
        scripts.deleteRecursively()
    }

    @Test fun `routes only normal third party tools with normalized extensions`() {
        val normal = repository.create("reader", listOf("docx"), "Read documents", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, normal.id, ToolRepository.STATUS_NORMAL)
        val pending = repository.create("pending", listOf("txt"), "Read text", "source", false)
        val stale = repository.create("stale", listOf("csv"), "Read csv", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, stale.id, ToolRepository.STATUS_NORMAL)
        repository.setStatus(stale.id, ToolRepository.STATUS_STALE)
        val spreadsheet = repository.create("spreadsheet", listOf("xlsx"), "Read sheets", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, spreadsheet.id, ToolRepository.STATUS_NORMAL)
        val router = FormatRouter(repository, includeBuiltins = false, includeThirdParty = true)

        assertEquals(normal.id, router.route(".DOCX")?.id)
        assertEquals(normal.id, router.route(" docx ")?.id)
        assertEquals(spreadsheet.id, router.route("xlsx")?.id)
        assertEquals(ToolRepository.STATUS_PENDING, repository.get(pending.id)?.status)
        assertNull(router.route("txt"))
        assertNull(router.route("csv"))
        assertNull(router.route("unknown"))
    }

    @Test fun `does not accept paths or uris as extensions`() {
        val normal = repository.create("reader", listOf("docx"), "Read documents", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, normal.id, ToolRepository.STATUS_NORMAL)
        val router = FormatRouter(repository, includeBuiltins = false, includeThirdParty = true)

        assertNull(router.route("documents/file.docx"))
        assertNull(router.route("content://documents/file.docx"))
        assertNull(router.route(""))
    }

    @Test fun `duplicate normal candidates fail explicitly`() {
        for (name in listOf("first", "second")) {
            val tool = repository.create(name, listOf("docx"), "Read documents", "source", false)
            forceLegacyToolStatusForTest(helper.writableDatabase, tool.id, ToolRepository.STATUS_NORMAL)
        }

        assertThrows(AmbiguousDocumentToolException::class.java) {
            FormatRouter(repository, includeBuiltins = false, includeThirdParty = true).route("docx")
        }
    }

    @Test fun `normal built in requires explicit inclusion`() {
        val builtin = repository.create("builtin", listOf("docx"), "Read documents", "source", true)

        assertNull(FormatRouter(repository, includeBuiltins = false).route("docx"))
        assertEquals(builtin.id, FormatRouter(repository, includeBuiltins = true).route("docx")?.id)
    }

    @Test fun `disabled third party tools do not shadow an enabled builtin`() {
        val thirdParty = repository.create("imported", listOf("docx"), "Read", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, thirdParty.id, ToolRepository.STATUS_NORMAL)
        val builtin = repository.create("fixture", listOf("docx"), "Read", "source", true)
        forceLegacyToolStatusForTest(helper.writableDatabase, builtin.id, ToolRepository.STATUS_NORMAL)

        val routed = FormatRouter(
            repository,
            includeBuiltins = true,
            includeThirdParty = false,
        ).route("docx")

        assertEquals(builtin.id, routed?.id)
    }

    @Test fun `third party routing is disabled unless explicitly allowed`() {
        val thirdParty = repository.create("imported", listOf("docx"), "Read", "source", false)
        forceLegacyToolStatusForTest(helper.writableDatabase, thirdParty.id, ToolRepository.STATUS_NORMAL)

        assertNull(FormatRouter(repository, includeBuiltins = false).route("docx"))
    }
}
