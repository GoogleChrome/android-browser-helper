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

package com.google.androidbrowserhelper.trusted;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.trusted.TrustedWebActivityIntent;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;
import org.robolectric.shadows.ShadowPackageManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Tests for {@link LauncherActivity} task-restart and alive-counter handling.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class LauncherActivityRestartTest {
    private static final String DEFAULT_URL = "https://www.example.com/twa/home";

    public static class TestLauncherActivity extends LauncherActivity {
        public int mTwaLaunchCount;
        @Nullable
        public TrustedWebActivityIntent mCapturedTwaIntent;

        @Override
        protected TwaLauncher createTwaLauncher() {
            return new TwaLauncher(this) {
                @Override
                public void launch(
                        TrustedWebActivityIntentBuilder twaBuilder,
                        CustomTabsCallback customTabsCallback,
                        @Nullable SplashScreenStrategy splashScreenStrategy,
                        @Nullable Runnable completionCallback,
                        FallbackStrategy fallbackStrategy) {
                    mTwaLaunchCount++;
                    CustomTabsSession session = CustomTabsSession.createMockSessionForTesting(
                            new ComponentName("com.android.chrome", "CustomTabsService"));
                    mCapturedTwaIntent = twaBuilder.build(session);
                    mCapturedTwaIntent.launchTrustedWebActivity(TestLauncherActivity.this);
                }
            };
        }
    }

    public static class DelayedLauncherActivity extends TestLauncherActivity {
        @Override
        protected boolean shouldLaunchImmediately() {
            return false;
        }
    }

    private Context mContext;
    private ShadowPackageManager mShadowPackageManager;
    private final List<ActivityController<?>> mControllers = new ArrayList<>();

    @Before
    public void setUp() {
        LauncherActivity.resetLauncherActivitiesAliveForTesting();

        mContext = RuntimeEnvironment.application;
        mShadowPackageManager = shadowOf(mContext.getPackageManager());

        PackageInfo packageInfo = new PackageInfo();
        packageInfo.packageName = mContext.getPackageName();
        packageInfo.activities = new ActivityInfo[]{
                createActivityInfo(TestLauncherActivity.class),
                createActivityInfo(DelayedLauncherActivity.class)
        };
        mShadowPackageManager.addPackage(packageInfo);

        Intent browserIntent = new Intent()
                .setData(Uri.fromParts("http", "", null))
                .setAction(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = "com.android.chrome";
        resolveInfo.activityInfo.name = "com.android.chrome.ChromeTabbedActivity";
        mShadowPackageManager.addResolveInfoForIntent(browserIntent, resolveInfo);
    }

    @After
    public void tearDown() {
        try {
            List<ActivityController<?>> remaining = new ArrayList<>(mControllers);
            mControllers.clear();
            for (ActivityController<?> controller : remaining) {
                controller.destroy();
            }
        } finally {
            LauncherActivity.resetLauncherActivitiesAliveForTesting();
        }
    }

    private ActivityInfo createActivityInfo(Class<?> activityClass) {
        ActivityInfo info = new ActivityInfo();
        info.packageName = mContext.getPackageName();
        info.name = activityClass.getName();
        info.metaData = new Bundle();
        info.metaData.putString("android.support.customtabs.trusted.DEFAULT_URL", DEFAULT_URL);
        return info;
    }

    private <T extends LauncherActivity> ActivityController<T> buildAndTrack(
            Class<T> activityClass, Intent intent) {
        ActivityController<T> controller = Robolectric.buildActivity(activityClass, intent);
        mControllers.add(controller);
        return controller;
    }

    private void destroyAndUntrack(ActivityController<?> controller) {
        mControllers.remove(controller);
        controller.destroy();
    }

    private Intent createLauncherIntent(Class<?> activityClass, int flags) {
        Intent intent = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(new ComponentName(mContext, activityClass));
        intent.setFlags(flags);
        return intent;
    }

    @Test
    public void singleTopWithoutNewTask_restartsAndLaunchesTwaBeforeFirstDestroy() {
        Intent firstIntent = createLauncherIntent(
                TestLauncherActivity.class, Intent.FLAG_ACTIVITY_SINGLE_TOP);
        ActivityController<TestLauncherActivity> firstController =
                buildAndTrack(TestLauncherActivity.class, firstIntent);
        firstController.create();

        assertTrue(firstController.get().isFinishing());
        assertEquals(0, firstController.get().mTwaLaunchCount);
        assertNull(firstController.get().mCapturedTwaIntent);

        Intent restartedIntent = shadowOf(firstController.get()).getNextStartedActivity();
        assertNotNull(restartedIntent);
        assertTrue((restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP);
        assertNull(shadowOf(firstController.get()).getNextStartedActivity());

        // Start the restarted instance before the first instance is destroyed.
        ActivityController<TestLauncherActivity> secondController =
                buildAndTrack(TestLauncherActivity.class, restartedIntent);
        secondController.create();

        assertFalse(secondController.get().isFinishing());
        assertEquals(1, secondController.get().mTwaLaunchCount);
        assertNotNull(secondController.get().mCapturedTwaIntent);
        Intent launchedBrowserIntent = shadowOf(secondController.get()).getNextStartedActivity();
        assertNotNull(launchedBrowserIntent);
        assertEquals(Uri.parse(DEFAULT_URL), launchedBrowserIntent.getData());

        destroyAndUntrack(firstController);
        destroyAndUntrack(secondController);
        assertEquals(0, LauncherActivity.getLauncherActivitiesAliveForTesting());

        // A subsequent cold launch must still launch the TWA (counter neither leaked nor underflowed).
        Intent coldIntent = createLauncherIntent(
                TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityController<TestLauncherActivity> coldController =
                buildAndTrack(TestLauncherActivity.class, coldIntent);
        coldController.create();

        assertFalse(coldController.get().isFinishing());
        assertEquals(1, coldController.get().mTwaLaunchCount);
        assertNotNull(coldController.get().mCapturedTwaIntent);
        assertNotNull(shadowOf(coldController.get()).getNextStartedActivity());
    }

    @Test
    public void newDocumentWithNewTask_clearsNewDocumentAndLaunchesTwaBeforeFirstDestroy() {
        Intent newDocIntent = createLauncherIntent(
                TestLauncherActivity.class,
                Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        ActivityController<TestLauncherActivity> firstController =
                buildAndTrack(TestLauncherActivity.class, newDocIntent);
        firstController.create();

        assertTrue(firstController.get().isFinishing());
        assertEquals(0, firstController.get().mTwaLaunchCount);
        assertNull(firstController.get().mCapturedTwaIntent);

        Intent restartedIntent = shadowOf(firstController.get()).getNextStartedActivity();
        assertNotNull(restartedIntent);
        assertTrue((restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP);
        assertNull(shadowOf(firstController.get()).getNextStartedActivity());

        ActivityController<TestLauncherActivity> secondController =
                buildAndTrack(TestLauncherActivity.class, restartedIntent);
        secondController.create();

        assertFalse(secondController.get().isFinishing());
        assertEquals(1, secondController.get().mTwaLaunchCount);
        assertNotNull(secondController.get().mCapturedTwaIntent);
        assertNotNull(shadowOf(secondController.get()).getNextStartedActivity());
    }

    @Test
    public void existingLiveActivity_secondNewTaskLaunchWithoutData_finishesWithoutLaunchingTwa() {
        Intent existingIntent = createLauncherIntent(
                DelayedLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityController<DelayedLauncherActivity> existingController =
                buildAndTrack(DelayedLauncherActivity.class, existingIntent);
        existingController.create();

        assertFalse(existingController.get().isFinishing());
        assertEquals(0, existingController.get().mTwaLaunchCount);

        Intent secondIntent = createLauncherIntent(
                TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityController<TestLauncherActivity> secondController =
                buildAndTrack(TestLauncherActivity.class, secondIntent);
        secondController.create();

        assertTrue(secondController.get().isFinishing());
        assertEquals(0, secondController.get().mTwaLaunchCount);
        assertNull(secondController.get().mCapturedTwaIntent);
        assertNull(shadowOf(secondController.get()).getNextStartedActivity());
    }

    @Test
    public void existingLiveActivity_incomingSingleTopWithoutNewTask_restartsAndFinishesCleanly() {
        Intent existingIntent = createLauncherIntent(
                DelayedLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK);
        ActivityController<DelayedLauncherActivity> existingController =
                buildAndTrack(DelayedLauncherActivity.class, existingIntent);
        existingController.create();

        assertFalse(existingController.get().isFinishing());

        Intent singleTopIntent = createLauncherIntent(
                TestLauncherActivity.class, Intent.FLAG_ACTIVITY_SINGLE_TOP);
        ActivityController<TestLauncherActivity> firstController =
                buildAndTrack(TestLauncherActivity.class, singleTopIntent);
        firstController.create();

        assertTrue(firstController.get().isFinishing());
        assertEquals(0, firstController.get().mTwaLaunchCount);

        Intent restartedIntent = shadowOf(firstController.get()).getNextStartedActivity();
        assertNotNull(restartedIntent);
        assertTrue((restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) != 0);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        assertEquals(0, restartedIntent.getFlags() & Intent.FLAG_ACTIVITY_SINGLE_TOP);
        assertNull(shadowOf(firstController.get()).getNextStartedActivity());

        ActivityController<TestLauncherActivity> secondController =
                buildAndTrack(TestLauncherActivity.class, restartedIntent);
        secondController.create();

        assertTrue(secondController.get().isFinishing());
        assertEquals(0, secondController.get().mTwaLaunchCount);
        assertNull(secondController.get().mCapturedTwaIntent);
        assertNull(shadowOf(secondController.get()).getNextStartedActivity());

        // Destroying #1 and #2 while existingController remains alive must not underflow the counter.
        destroyAndUntrack(firstController);
        destroyAndUntrack(secondController);

        ActivityController<TestLauncherActivity> thirdController = buildAndTrack(
                TestLauncherActivity.class,
                createLauncherIntent(TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        thirdController.create();

        assertTrue(thirdController.get().isFinishing());
        assertEquals(0, thirdController.get().mTwaLaunchCount);
        assertNull(thirdController.get().mCapturedTwaIntent);
        assertNull(shadowOf(thirdController.get()).getNextStartedActivity());
    }

    @Test
    public void savedInstanceStateBrowserWasLaunched_rapidRelaunchBeforeDestroy_launchesTwa() {
        Bundle savedState = new Bundle();
        savedState.putBoolean("android.support.customtabs.trusted.BROWSER_WAS_LAUNCHED_KEY", true);
        ActivityController<TestLauncherActivity> firstController = buildAndTrack(
                TestLauncherActivity.class,
                createLauncherIntent(TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        firstController.create(savedState);

        assertTrue(firstController.get().isFinishing());
        assertEquals(0, firstController.get().mTwaLaunchCount);
        assertNull(firstController.get().mCapturedTwaIntent);
        assertNull(shadowOf(firstController.get()).getNextStartedActivity());
        assertEquals(0, LauncherActivity.getLauncherActivitiesAliveForTesting());

        // Relaunch before #1 is destroyed; #1 must not have inflated sLauncherActivitiesAlive.
        ActivityController<TestLauncherActivity> secondController = buildAndTrack(
                TestLauncherActivity.class,
                createLauncherIntent(TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        secondController.create();

        assertFalse(secondController.get().isFinishing());
        assertEquals(1, secondController.get().mTwaLaunchCount);
        assertNotNull(secondController.get().mCapturedTwaIntent);
        assertNotNull(shadowOf(secondController.get()).getNextStartedActivity());
        assertEquals(1, LauncherActivity.getLauncherActivitiesAliveForTesting());

        destroyAndUntrack(firstController);
        assertEquals(1, LauncherActivity.getLauncherActivitiesAliveForTesting());
    }

    @Test
    public void duplicateNoDataLaunch_doesNotInflateAliveCounterBeforeDestroy() {
        ActivityController<DelayedLauncherActivity> existingController = buildAndTrack(
                DelayedLauncherActivity.class,
                createLauncherIntent(DelayedLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        existingController.create();

        assertFalse(existingController.get().isFinishing());
        assertEquals(1, LauncherActivity.getLauncherActivitiesAliveForTesting());

        ActivityController<TestLauncherActivity> duplicateController = buildAndTrack(
                TestLauncherActivity.class,
                createLauncherIntent(TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        duplicateController.create();

        assertTrue(duplicateController.get().isFinishing());
        assertEquals(0, duplicateController.get().mTwaLaunchCount);
        assertNull(duplicateController.get().mCapturedTwaIntent);
        assertNull(shadowOf(duplicateController.get()).getNextStartedActivity());
        assertEquals(1, LauncherActivity.getLauncherActivitiesAliveForTesting());

        // Destroy the live activity before the finishing duplicate is destroyed.
        destroyAndUntrack(existingController);
        assertEquals(0, LauncherActivity.getLauncherActivitiesAliveForTesting());

        ActivityController<TestLauncherActivity> coldController = buildAndTrack(
                TestLauncherActivity.class,
                createLauncherIntent(TestLauncherActivity.class, Intent.FLAG_ACTIVITY_NEW_TASK));
        coldController.create();

        assertFalse(coldController.get().isFinishing());
        assertEquals(1, coldController.get().mTwaLaunchCount);
        assertNotNull(coldController.get().mCapturedTwaIntent);
        assertNotNull(shadowOf(coldController.get()).getNextStartedActivity());
    }
}
