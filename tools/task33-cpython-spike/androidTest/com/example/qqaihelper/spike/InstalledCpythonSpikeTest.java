package com.example.qqaihelper.spike;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.Build;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public final class InstalledCpythonSpikeTest {
    @Test
    public void apkInstalledPythonReadsPrivateLibraryAndPreservesUnicodeArg() throws Exception {
        assertEquals("3.14\n\"\u4e2d\u6587 two words\"\n", runPython(
                "import json, sys; print('.'.join(map(str, sys.version_info[:2]))); "
                + "print(json.dumps(sys.argv[1], ensure_ascii=False))"));
    }

    @Test
    public void apkInstalledZlibExtensionRoundTripsBytes() throws Exception {
        assertEquals("zlib round trip OK\n", runPython(
                "import importlib.util, sys; "
                + "spec = importlib.util.spec_from_file_location('zlib', sys.argv[2]); "
                + "zlib = importlib.util.module_from_spec(spec); spec.loader.exec_module(zlib); "
                + "data = bytes(range(256)); assert zlib.decompress(zlib.compress(data)) == data; "
                + "print('zlib round trip OK')"));
    }

    @Test
    public void apkInstalledSqlitePersistsRowsAcrossConnections() throws Exception {
        assertEquals("sqlite round trip OK\n", runPython(
                "import importlib.util, sys\n"
                + "from os.path import join\n"
                + "for name in ('math', '_sqlite3'):\n"
                + "    spec = importlib.util.spec_from_file_location(name, "
                + "join(sys.argv[3], 'libtask33_' + name + '_spike.so'))\n"
                + "    module = importlib.util.module_from_spec(spec)\n"
                + "    spec.loader.exec_module(module)\n"
                + "    sys.modules[name] = module\n"
                + "import sqlite3\n"
                + "db = sqlite3.connect(sys.argv[4])\n"
                + "db.execute('CREATE TABLE probe (id INTEGER PRIMARY KEY, label TEXT)')\n"
                + "db.execute('INSERT INTO probe VALUES (?, ?)', (1, sys.argv[1]))\n"
                + "db.commit()\n"
                + "db.close()\n"
                + "db = sqlite3.connect(sys.argv[4])\n"
                + "assert db.execute('SELECT label FROM probe WHERE id = ?', (1,)).fetchone() == (sys.argv[1],)\n"
                + "db.close()\n"
                + "print('sqlite round trip OK')\n"));
    }

    @Test
    public void apkInstalledSqliteSharesCommittedWalRowsWithAndroid() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File directory = Files.createTempDirectory(context.getCacheDir().toPath(), "sqlite-wal-spike-").toFile();
        File database = new File(directory, "shared.db");
        try (SQLiteDatabase androidDb = SQLiteDatabase.openOrCreateDatabase(database, null)) {
            assertTrue(androidDb.enableWriteAheadLogging());
            androidDb.execSQL("CREATE TABLE shared_rows (id INTEGER PRIMARY KEY, label TEXT NOT NULL)");
            androidDb.execSQL("INSERT INTO shared_rows VALUES (?, ?)", new Object[] {1, "\u65e5\u7a0b"});

            assertEquals("shared WAL round trip OK\n", runPython(
                    "import importlib.util, sys\n"
                    + "from os.path import join\n"
                    + "for name in ('math', '_sqlite3'):\n"
                    + "    spec = importlib.util.spec_from_file_location(name, "
                    + "join(sys.argv[3], 'libtask33_' + name + '_spike.so'))\n"
                    + "    module = importlib.util.module_from_spec(spec)\n"
                    + "    spec.loader.exec_module(module)\n"
                    + "    sys.modules[name] = module\n"
                    + "import sqlite3\n"
                    + "db = sqlite3.connect(sys.argv[4], timeout=2)\n"
                    + "assert db.execute('PRAGMA journal_mode').fetchone() == ('wal',)\n"
                    + "assert db.execute('SELECT label FROM shared_rows WHERE id = 1').fetchone() == ('\\u65e5\\u7a0b',)\n"
                    + "db.execute('INSERT INTO shared_rows VALUES (?, ?)', (2, sys.argv[1]))\n"
                    + "db.commit()\n"
                    + "db.close()\n"
                    + "print('shared WAL round trip OK')\n", database));

            try (Cursor rows = androidDb.rawQuery("SELECT label FROM shared_rows WHERE id = 2", null)) {
                assertTrue(rows.moveToFirst());
                assertEquals("\u4e2d\u6587 two words", rows.getString(0));
            }
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            Files.deleteIfExists(directory.toPath());
        }
    }

    private static String runPython(String script) throws Exception {
        return runPython(script, null);
    }

    private static String runPython(String script, File sharedDatabase) throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("arm64-v8a", Build.SUPPORTED_ABIS[0]);
        assertTrue(Build.VERSION.SDK_INT >= 35);
        assertEquals(37, context.getApplicationInfo().targetSdkVersion);
        File nativeDir = new File(context.getApplicationInfo().nativeLibraryDir);
        File executable = new File(nativeDir, "libtask33_python_spike.so");
        assertTrue("Missing APK-installed CPython executable: " + executable, executable.canExecute());
        File home = Files.createTempDirectory(context.getCacheDir().toPath(), "cpython-spike-").toFile();
        File lib = new File(home, "lib");
        File standardLibrary = new File(lib, "python314.zip");
        File output = new File(home, "output.txt");
        File database = new File(home, "probe.db");
        try {
            assertTrue(lib.mkdir());
            try (InputStream asset = context.getAssets().open("task33-python314.zip")) {
                Files.copy(asset, standardLibrary.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            ProcessBuilder builder = new ProcessBuilder(executable.getAbsolutePath(), "-S", "-B", "-c",
                    script, "\u4e2d\u6587 two words",
                    new File(nativeDir, "libtask33_zlib_spike.so").getAbsolutePath(),
                    nativeDir.getAbsolutePath(),
                    (sharedDatabase == null ? database : sharedDatabase).getAbsolutePath());
            builder.environment().clear();
            builder.environment().put("PYTHONHOME", home.getAbsolutePath());
            builder.environment().put("PYTHONUTF8", "1");
            builder.environment().put("LD_LIBRARY_PATH", nativeDir.getAbsolutePath());
            Process child = builder.redirectErrorStream(true).redirectOutput(output).start();
            try {
                assertTrue("CPython did not exit within ten seconds", child.waitFor(10, TimeUnit.SECONDS));
                assertTrue("Unexpected diagnostic size", output.length() <= 8192);
                String actual = new String(Files.readAllBytes(output.toPath()), StandardCharsets.UTF_8);
                assertEquals(actual, 0, child.exitValue());
                return actual;
            } finally {
                if (child.isAlive()) {
                    child.destroyForcibly();
                    child.waitFor(5, TimeUnit.SECONDS);
                }
            }
        } finally {
            Files.deleteIfExists(database.toPath());
            Files.deleteIfExists(new File(home, "probe.db-journal").toPath());
            Files.deleteIfExists(output.toPath());
            Files.deleteIfExists(standardLibrary.toPath());
            Files.deleteIfExists(lib.toPath());
            Files.deleteIfExists(home.toPath());
        }
    }
}
