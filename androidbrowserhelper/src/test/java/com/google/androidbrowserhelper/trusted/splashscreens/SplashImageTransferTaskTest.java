// Copyright 2026 Google Inc. All Rights Reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package com.google.androidbrowserhelper.trusted.splashscreens;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tests for {@link SplashImageTransferTask}.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class SplashImageTransferTaskTest {
    private static final String AUTHORITY = "com.example.fileprovider";
    private static final String PROVIDER_PACKAGE = "com.android.chrome";
    private static final String FOLDER_NAME = "twa_splash";
    private static final String FILE_NAME = "splash_image.png";
    private static final String PREFS_FILE = "splashImagePrefs";
    private static final String PREF_LAST_UPDATE_TIME = "lastUpdateTime";
    private static final String PREF_NIGHT_MODE = "nightMode";
    private static final long INITIAL_LAST_UPDATE_TIME = 1000L;

    private Context mAppContext;
    private Bitmap mLightBitmap;
    private Bitmap mDarkBitmap;

    private static class TestSplashImageTransferTask extends SplashImageTransferTask {
        @Nullable
        File mTransferredFile;

        TestSplashImageTransferTask(Context context, Bitmap bitmap) {
            super(context, bitmap, AUTHORITY, null, PROVIDER_PACKAGE);
        }

        @Override
        boolean transferToCustomTabsProvider(File file) {
            mTransferredFile = file;
            return true;
        }
    }

    @Before
    public void setUp() {
        mAppContext = RuntimeEnvironment.application;
        PackageInfo packageInfo = shadowOf(mAppContext.getPackageManager())
                .getInternalMutablePackageInfo(mAppContext.getPackageName());
        packageInfo.lastUpdateTime = INITIAL_LAST_UPDATE_TIME;

        mLightBitmap = createBitmap(4, 4, Color.WHITE);
        mDarkBitmap = createBitmap(8, 8, Color.BLACK);
    }

    @After
    public void tearDown() {
        File dir = new File(mAppContext.getFilesDir(), FOLDER_NAME);
        if (dir.exists()) {
            File[] children = dir.listFiles();
            if (children != null) {
                for (File child : children) {
                    child.delete();
                }
            }
            dir.delete();
        }
        mAppContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit();
        if (mLightBitmap != null && !mLightBitmap.isRecycled()) {
            mLightBitmap.recycle();
        }
        if (mDarkBitmap != null && !mDarkBitmap.isRecycled()) {
            mDarkBitmap.recycle();
        }
    }

    @Test
    public void sameNightModeAndSameUpdateTime_usesCachedImage() throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File firstFile = executeTask(lightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(firstFile);
        assertTrue(lightBytes.length > 0);

        File secondFile = executeTask(lightContext, mDarkBitmap);
        assertEquals(firstFile, secondFile);
        assertArrayEquals(lightBytes, readFileBytes(secondFile));
    }

    @Test
    public void switchFromLightToDarkMode_overwritesCachedImage() throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File lightFile = executeTask(lightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(lightFile);

        Context darkContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_YES);
        File darkFile = executeTask(darkContext, mDarkBitmap);
        byte[] darkBytes = readFileBytes(darkFile);

        assertEquals(lightFile, darkFile);
        assertFalse(Arrays.equals(lightBytes, darkBytes));
        assertEquals(Configuration.UI_MODE_NIGHT_YES, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void switchFromDarkToLightMode_overwritesCachedImage() throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File initialLightFile = executeTask(lightContext, mLightBitmap);
        byte[] initialLightBytes = readFileBytes(initialLightFile);

        Context darkContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_YES);
        File darkFile = executeTask(darkContext, mDarkBitmap);
        byte[] darkBytes = readFileBytes(darkFile);
        assertFalse(Arrays.equals(initialLightBytes, darkBytes));

        File restoredLightFile = executeTask(lightContext, mLightBitmap);
        byte[] restoredLightBytes = readFileBytes(restoredLightFile);
        assertFalse(Arrays.equals(darkBytes, restoredLightBytes));
        assertArrayEquals(initialLightBytes, restoredLightBytes);
        assertEquals(Configuration.UI_MODE_NIGHT_NO, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void updatedLastUpdateTimeWithSameNightMode_overwritesCachedImage() throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File firstFile = executeTask(lightContext, mLightBitmap);
        byte[] firstBytes = readFileBytes(firstFile);

        long updatedTime = INITIAL_LAST_UPDATE_TIME + 500L;
        PackageInfo packageInfo = shadowOf(mAppContext.getPackageManager())
                .getInternalMutablePackageInfo(mAppContext.getPackageName());
        packageInfo.lastUpdateTime = updatedTime;

        File secondFile = executeTask(lightContext, mDarkBitmap);
        byte[] secondBytes = readFileBytes(secondFile);
        assertFalse(Arrays.equals(firstBytes, secondBytes));
        assertEquals(updatedTime, getPrefs().getLong(PREF_LAST_UPDATE_TIME, 0L));
        assertEquals(Configuration.UI_MODE_NIGHT_NO, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void legacyCacheWithoutNightModePref_refreshesAndStoresNightMode() throws Exception {
        byte[] legacyBytes = new byte[] {1, 2, 3, 4};
        File file = seedLegacyCache(legacyBytes);

        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File transferredFile = executeTask(lightContext, mLightBitmap);
        assertEquals(file, transferredFile);
        assertFalse(Arrays.equals(legacyBytes, readFileBytes(transferredFile)));
        assertEquals(Configuration.UI_MODE_NIGHT_NO, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void legacyCacheWithUndefinedNightMode_refreshesAndStoresNightMode() throws Exception {
        byte[] legacyBytes = new byte[] {1, 2, 3, 4};
        File file = seedLegacyCache(legacyBytes);

        Context undefinedContext =
                createContextWithNightMode(Configuration.UI_MODE_NIGHT_UNDEFINED);
        File transferredFile = executeTask(undefinedContext, mLightBitmap);
        assertEquals(file, transferredFile);
        assertFalse(Arrays.equals(legacyBytes, readFileBytes(transferredFile)));
        assertEquals(
                Configuration.UI_MODE_NIGHT_UNDEFINED, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void nonNightUiModeChangeWithSameNightMode_usesCachedImage() throws Exception {
        Context normalLightContext = createContextWithUiMode(
                Configuration.UI_MODE_TYPE_NORMAL | Configuration.UI_MODE_NIGHT_NO);
        File firstFile = executeTask(normalLightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(firstFile);

        Context deskLightContext = createContextWithUiMode(
                Configuration.UI_MODE_TYPE_DESK | Configuration.UI_MODE_NIGHT_NO);
        File secondFile = executeTask(deskLightContext, mDarkBitmap);
        assertEquals(firstFile, secondFile);
        assertArrayEquals(lightBytes, readFileBytes(secondFile));
    }

    @Test
    public void failedCompressOnNightModeSwitch_doesNotPoisonOriginalNightModeCache()
            throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File lightFile = executeTask(lightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(lightFile);
        assertTrue(lightBytes.length > 0);

        // Simulate a failure during dark-mode compression after FileOutputStream truncates the
        // cached file.
        AtomicBoolean prefRemovedBeforeCompress = new AtomicBoolean(false);
        Bitmap failingBitmap = mock(Bitmap.class);
        when(failingBitmap.compress(any(), anyInt(), any())).thenAnswer(invocation -> {
            prefRemovedBeforeCompress.set(!getPrefs().contains(PREF_NIGHT_MODE));
            return false;
        });

        Context darkContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_YES);
        TestSplashImageTransferTask failedTask =
                executeTaskExpectingResult(darkContext, failingBitmap, false);
        assertTrue("PREF_NIGHT_MODE should be invalidated before truncating the file",
                prefRemovedBeforeCompress.get());
        assertFalse(getPrefs().contains(PREF_NIGHT_MODE));
        assertEquals(0L, lightFile.length());
        assertNull(failedTask.mTransferredFile);

        // Returning to light mode must rewrite the splash image rather than serving the truncated
        // file from a stale cache hit.
        File recoveredLightFile = executeTask(lightContext, mLightBitmap);
        assertEquals(lightFile, recoveredLightFile);
        assertArrayEquals(lightBytes, readFileBytes(recoveredLightFile));
        assertEquals(Configuration.UI_MODE_NIGHT_NO, getPrefs().getInt(PREF_NIGHT_MODE, -1));
    }

    @Test
    public void cancelledRewriteOnNightModeSwitch_doesNotPoisonOriginalNightModeCache()
            throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File lightFile = executeTask(lightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(lightFile);
        assertTrue(lightBytes.length > 0);

        AtomicBoolean callbackInvoked = new AtomicBoolean(false);
        Context darkContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_YES);
        TestSplashImageTransferTask cancellingTask =
                runCancelledRewrite(darkContext, callbackInvoked);

        // Returning to light mode (serialized after the cancelled task on AsyncTask.SERIAL_EXECUTOR)
        // must rewrite the splash image and leave the cancelled task without transfer or callback.
        File recoveredLightFile = executeTask(lightContext, mLightBitmap);
        assertEquals(lightFile, recoveredLightFile);
        assertArrayEquals(lightBytes, readFileBytes(recoveredLightFile));
        assertEquals(Configuration.UI_MODE_NIGHT_NO, getPrefs().getInt(PREF_NIGHT_MODE, -1));
        assertNull(cancellingTask.mTransferredFile);
        assertFalse(callbackInvoked.get());
    }

    @Test
    public void cancelledRewriteOnNightModeSwitch_doesNotPoisonTargetNightModeCache()
            throws Exception {
        Context lightContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_NO);
        File lightFile = executeTask(lightContext, mLightBitmap);
        byte[] lightBytes = readFileBytes(lightFile);
        assertTrue(lightBytes.length > 0);

        AtomicBoolean callbackInvoked = new AtomicBoolean(false);
        Context darkContext = createContextWithNightMode(Configuration.UI_MODE_NIGHT_YES);
        TestSplashImageTransferTask cancellingTask =
                runCancelledRewrite(darkContext, callbackInvoked);

        // Retrying dark mode (serialized after the cancelled task on AsyncTask.SERIAL_EXECUTOR)
        // must rewrite the dark splash image rather than serving the 0-byte truncated file from
        // a poisoned UI_MODE_NIGHT_YES cache entry.
        File recoveredDarkFile = executeTask(darkContext, mDarkBitmap);
        byte[] recoveredDarkBytes = readFileBytes(recoveredDarkFile);
        assertEquals(lightFile, recoveredDarkFile);
        assertTrue(recoveredDarkBytes.length > 0);
        assertFalse(Arrays.equals(lightBytes, recoveredDarkBytes));
        assertEquals(Configuration.UI_MODE_NIGHT_YES, getPrefs().getInt(PREF_NIGHT_MODE, -1));
        assertNull(cancellingTask.mTransferredFile);
        assertFalse(callbackInvoked.get());
    }

    private TestSplashImageTransferTask runCancelledRewrite(
            Context context, AtomicBoolean callbackInvoked) throws InterruptedException {
        CountDownLatch compressReached = new CountDownLatch(1);
        AtomicBoolean prefRemovedBeforeCompress = new AtomicBoolean(false);
        TestSplashImageTransferTask[] taskHolder = new TestSplashImageTransferTask[1];
        Bitmap cancellingBitmap = mock(Bitmap.class);
        when(cancellingBitmap.compress(any(), anyInt(), any())).thenAnswer(invocation -> {
            prefRemovedBeforeCompress.set(!getPrefs().contains(PREF_NIGHT_MODE));
            taskHolder[0].cancel();
            compressReached.countDown();
            return true;
        });

        TestSplashImageTransferTask cancellingTask =
                new TestSplashImageTransferTask(context, cancellingBitmap);
        taskHolder[0] = cancellingTask;
        cancellingTask.execute(successfully -> callbackInvoked.set(true));

        assertTrue("Timed out waiting for cancelled task to reach compress()",
                compressReached.await(5, TimeUnit.SECONDS));
        assertTrue("PREF_NIGHT_MODE should be invalidated before truncating the file",
                prefRemovedBeforeCompress.get());
        return cancellingTask;
    }

    private File seedLegacyCache(byte[] legacyBytes) throws IOException {
        File dir = new File(mAppContext.getFilesDir(), FOLDER_NAME);
        assertTrue(dir.mkdirs() || dir.isDirectory());
        File file = new File(dir, FILE_NAME);
        try (FileOutputStream os = new FileOutputStream(file)) {
            os.write(legacyBytes);
        }
        getPrefs().edit().putLong(PREF_LAST_UPDATE_TIME, INITIAL_LAST_UPDATE_TIME).commit();
        return file;
    }

    private Context createContextWithUiMode(int uiMode) {
        Configuration config = new Configuration(mAppContext.getResources().getConfiguration());
        config.uiMode = uiMode;
        Resources resources = mock(Resources.class);
        when(resources.getConfiguration()).thenReturn(config);
        return new ContextWrapper(mAppContext) {
            @Override
            public Resources getResources() {
                return resources;
            }
        };
    }

    private Context createContextWithNightMode(int nightMode) {
        int baseUiMode = mAppContext.getResources().getConfiguration().uiMode;
        return createContextWithUiMode((baseUiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode);
    }

    private SharedPreferences getPrefs() {
        return mAppContext.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
    }

    private File executeTask(Context context, Bitmap bitmap) throws InterruptedException {
        TestSplashImageTransferTask task = executeTaskExpectingResult(context, bitmap, true);
        assertNotNull(task.mTransferredFile);
        return task.mTransferredFile;
    }

    private TestSplashImageTransferTask executeTaskExpectingResult(
            Context context, Bitmap bitmap, boolean expectedResult) throws InterruptedException {
        TestSplashImageTransferTask task = new TestSplashImageTransferTask(context, bitmap);
        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean callbackResult = new AtomicBoolean(!expectedResult);
        task.execute(successfully -> {
            callbackResult.set(successfully);
            latch.countDown();
        });

        long deadlineMs = System.currentTimeMillis() + 5000L;
        while (latch.getCount() > 0 && System.currentTimeMillis() < deadlineMs) {
            shadowOf(Looper.getMainLooper()).idle();
            if (latch.getCount() > 0) {
                Thread.sleep(10);
            }
        }
        assertEquals("Timed out waiting for SplashImageTransferTask callback",
                0L, latch.getCount());
        assertEquals(expectedResult, callbackResult.get());
        return task;
    }

    private static Bitmap createBitmap(int width, int height, int color) {
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        bitmap.eraseColor(color);
        return bitmap;
    }

    private static byte[] readFileBytes(File file) throws IOException {
        try (FileInputStream is = new FileInputStream(file);
                ByteArrayOutputStream os = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int bytesRead;
            while ((bytesRead = is.read(buffer)) != -1) {
                os.write(buffer, 0, bytesRead);
            }
            return os.toByteArray();
        }
    }
}
