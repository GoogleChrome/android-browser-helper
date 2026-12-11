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
import static org.junit.Assert.assertNotNull;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;
import androidx.lifecycle.Lifecycle;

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

/**
 * Verifies {@link LauncherActivity} extends {@link ComponentActivity} and supports Activity Result
 * APIs under non-AppCompat themes such as {@link android.R.style#Theme_Translucent_NoTitleBar}.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class LauncherActivityComponentActivityTest {
    private static final String DEFAULT_URL = "https://www.example.com/twa/home";

    public static class TranslucentResultLauncherActivity extends LauncherActivity {
        public ActivityResultLauncher<Intent> mResultLauncher;

        @Override
        protected void onCreate(@Nullable Bundle savedInstanceState) {
            mResultLauncher = registerForActivityResult(
                    new ActivityResultContracts.StartActivityForResult(),
                    result -> launchTwa());
            super.onCreate(savedInstanceState);
        }

        @Override
        protected boolean shouldLaunchImmediately() {
            return false;
        }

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
                    CustomTabsSession session = CustomTabsSession.createMockSessionForTesting(
                            new ComponentName("com.android.chrome", "CustomTabsService"));
                    twaBuilder.build(session)
                            .launchTrustedWebActivity(TranslucentResultLauncherActivity.this);
                }
            };
        }
    }

    private Context mContext;
    @Nullable
    private ActivityController<TranslucentResultLauncherActivity> mController;

    @Before
    public void setUp() {
        LauncherActivity.resetLauncherActivitiesAliveForTesting();

        mContext = RuntimeEnvironment.application;
        ShadowPackageManager shadowPackageManager = shadowOf(mContext.getPackageManager());

        PackageInfo packageInfo = new PackageInfo();
        packageInfo.packageName = mContext.getPackageName();
        ActivityInfo activityInfo = new ActivityInfo();
        activityInfo.packageName = mContext.getPackageName();
        activityInfo.name = TranslucentResultLauncherActivity.class.getName();
        activityInfo.theme = android.R.style.Theme_Translucent_NoTitleBar;
        activityInfo.metaData = new Bundle();
        activityInfo.metaData.putString("android.support.customtabs.trusted.DEFAULT_URL", DEFAULT_URL);
        packageInfo.activities = new ActivityInfo[]{activityInfo};
        shadowPackageManager.addPackage(packageInfo);

        Intent browserIntent = new Intent()
                .setData(Uri.fromParts("http", "", null))
                .setAction(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = "com.android.chrome";
        resolveInfo.activityInfo.name = "com.android.chrome.ChromeTabbedActivity";
        shadowPackageManager.addResolveInfoForIntent(browserIntent, resolveInfo);
    }

    @After
    public void tearDown() {
        try {
            if (mController != null) {
                mController.destroy();
            }
        } finally {
            LauncherActivity.resetLauncherActivitiesAliveForTesting();
        }
    }

    @Test
    public void translucentThemeSubclassIsComponentActivityAndRegistersForActivityResult() {
        Intent launchIntent = new Intent(mContext, TranslucentResultLauncherActivity.class);
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        mController = Robolectric.buildActivity(
                TranslucentResultLauncherActivity.class, launchIntent).create().start().resume();
        TranslucentResultLauncherActivity activity = mController.get();

        assertEquals(Lifecycle.State.RESUMED, activity.getLifecycle().getCurrentState());
        assertNotNull(activity.mResultLauncher);

        Intent requestIntent = new Intent("com.example.ACTION_PICK");
        activity.mResultLauncher.launch(requestIntent);
        // Drain the queued activity-for-result intent before asserting the subsequent TWA launch.
        assertNotNull(shadowOf(activity).getNextStartedActivityForResult());

        shadowOf(activity).receiveResult(requestIntent, Activity.RESULT_OK, new Intent());

        Intent launchedTwa = shadowOf(activity).getNextStartedActivity();
        assertNotNull(launchedTwa);
        assertEquals(Uri.parse(DEFAULT_URL), launchedTwa.getData());
    }
}
