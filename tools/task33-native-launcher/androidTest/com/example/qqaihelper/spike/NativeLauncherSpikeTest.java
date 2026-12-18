package com.example.qqaihelper.spike;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@RunWith(AndroidJUnit4.class)
public final class NativeLauncherSpikeTest {
    @Test
    public void installedArm64PiePreservesArgv() throws Exception {
        ApplicationInfo app = InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getApplicationInfo();
        assertTrue("Run on API 35+", Build.VERSION.SDK_INT >= 35);
        assertEquals("Run on a device with ARM64 as the primary ABI",
                "arm64-v8a", Build.SUPPORTED_ABIS[0]);
        assertEquals(37, app.targetSdkVersion);
        assertTrue("Native extraction must be enabled",
                (app.flags & ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) != 0);
        File executable = new File(app.nativeLibraryDir, "libtask33_argv_probe.so");
        assertTrue("Missing APK-installed executable: " + executable, executable.isFile());
        assertTrue("APK-installed file is not executable: " + executable, executable.canExecute());

        String[] argv = {"\u4e2d\u6587", "two words", " \u6587\u4ef6 \u540d ", ""};
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        for (String arg : argv) {
            byte[] bytes = arg.getBytes(StandardCharsets.UTF_8);
            expected.write(bytes, 0, bytes.length);
            expected.write(0);
        }
        Process child = new ProcessBuilder(executable.getAbsolutePath(), argv[0], argv[1], argv[2], argv[3])
                .redirectErrorStream(true)
                .start();
        try (InputStream output = child.getInputStream()) {
            // Fixed benign exec target emits far less than a pipe buffer and spawns no descendants.
            assertTrue("Probe did not exit within five seconds", child.waitFor(5, TimeUnit.SECONDS));
            ByteArrayOutputStream actual = new ByteArrayOutputStream();
            for (int i = 0; i <= expected.size(); ++i) {
                int next = output.read();
                if (next == -1) break;
                actual.write(next);
            }
            assertEquals("Unexpected probe exit; output=" + actual.toString("UTF-8"), 0, child.exitValue());
            assertArrayEquals(expected.toByteArray(), actual.toByteArray());
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
        Log.i("Task33NativeLauncher", "Matched " + argv.length + " argv entries (" + expected.size()
                + " bytes) from " + executable + "; API=" + Build.VERSION.SDK_INT
                + "; ABI=" + Build.SUPPORTED_ABIS[0] + "; targetSdk=" + app.targetSdkVersion);
    }
}
