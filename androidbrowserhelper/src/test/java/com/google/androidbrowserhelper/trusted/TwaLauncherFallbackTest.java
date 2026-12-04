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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Build;

import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsServiceConnection;
import androidx.browser.customtabs.TrustedWebUtils;
import androidx.browser.trusted.Token;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.trusted.TwaLauncherTestHelper.RecordingTokenStore;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowPackageManager;

/**
 * Unit tests for fallback handling in {@link TwaLauncher#launch(Uri)} and
 * {@link TwaLauncher#launch(TrustedWebActivityIntentBuilder, CustomTabsCallback,
 * com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy, Runnable,
 * TwaLauncher.FallbackStrategy)}.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class TwaLauncherFallbackTest {
    private static final Uri LAUNCH_URI = Uri.parse("https://www.example.com/");
    private static final String TWA_PROVIDER = "com.trustedweb.provider";
    private static final String CCT_PROVIDER = "com.customtabs.provider";

    private Application mContext;
    private ShadowPackageManager mShadowPackageManager;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.application;
        mShadowPackageManager = shadowOf(mContext.getPackageManager());
        mShadowPackageManager.setSystemFeature(ChromeOsSupport.ARC_FEATURE, false);
        ShadowAlertDialog.reset();
    }

    @After
    public void tearDown() {
        ShadowAlertDialog.reset();
    }

    private static void assertCustomTabFallbackIntent(Activity activity, String expectedPackage) {
        Intent launched = shadowOf(activity).getNextStartedActivity();
        assertNotNull(launched);
        assertEquals(Intent.ACTION_VIEW, launched.getAction());
        assertEquals(LAUNCH_URI, launched.getData());
        assertEquals(expectedPackage, launched.getPackage());
        assertFalse(launched.getBooleanExtra(
                TrustedWebUtils.EXTRA_LAUNCH_AS_TRUSTED_WEB_ACTIVITY, false));
    }

    @Test
    public void launchUri_withCustomTabsOnlyProvider_launchesCustomTabIntent() {
        TwaLauncherTestHelper.installCustomTabsProvider(mShadowPackageManager, CCT_PROVIDER);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        TwaLauncher launcher = new TwaLauncher(activity);
        assertEquals(TwaProviderPicker.LaunchMode.CUSTOM_TAB, launcher.getLaunchMode());

        launcher.launch(LAUNCH_URI);

        assertCustomTabFallbackIntent(activity, CCT_PROVIDER);
    }

    @Test
    public void launchUri_withNoBrowserInstalled_andActivityContext_showsUnavailableDialog() {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        TwaLauncher launcher = new TwaLauncher(activity);
        assertNull(launcher.getProviderPackage());

        launcher.launch(LAUNCH_URI);

        assertNull(shadowOf(activity).getNextStartedActivity());
        assertNotNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void launchUri_withNoBrowserInstalled_andNonActivityContext_doesNotThrow() {
        TwaLauncher launcher = new TwaLauncher(mContext);
        assertNull(launcher.getProviderPackage());

        launcher.launch(LAUNCH_URI);

        assertNull(shadowOf(mContext).getNextStartedActivity());
        assertNull(ShadowAlertDialog.getLatestAlertDialog());
    }

    @Test
    public void launchUri_onSynchronousBindFailure_fallsBackToCustomTabs() {
        TwaLauncherTestHelper.installTrustedWebActivityProvider(
                mShadowPackageManager, TWA_PROVIDER);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        Context bindFailingContext = new ContextWrapper(activity) {
            @Override
            public boolean bindService(Intent service, ServiceConnection conn, int flags) {
                return false;
            }
        };
        TwaLauncher launcher = new TwaLauncher(bindFailingContext);
        assertEquals(TwaProviderPicker.LaunchMode.TRUSTED_WEB_ACTIVITY, launcher.getLaunchMode());

        launcher.launch(LAUNCH_URI);

        assertCustomTabFallbackIntent(activity, TWA_PROVIDER);
    }

    @Test
    public void launchUri_whenAsyncNewSessionReturnsNull_fallsBackToCustomTabs() {
        TwaLauncherTestHelper.installTrustedWebActivityProvider(
                mShadowPackageManager, TWA_PROVIDER);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        final CustomTabsServiceConnection[] capturedConnection = new CustomTabsServiceConnection[1];
        Context capturingContext = new ContextWrapper(activity) {
            @Override
            public boolean bindService(Intent service, ServiceConnection conn, int flags) {
                capturedConnection[0] = (CustomTabsServiceConnection) conn;
                return true;
            }
        };
        TwaLauncher launcher = new TwaLauncher(capturingContext);
        assertEquals(TwaProviderPicker.LaunchMode.TRUSTED_WEB_ACTIVITY, launcher.getLaunchMode());

        launcher.launch(LAUNCH_URI);

        assertNull(shadowOf(activity).getNextStartedActivity());
        assertNotNull(capturedConnection[0]);

        CustomTabsClient mockClient = mock(CustomTabsClient.class);
        when(mockClient.newSession(any(), anyInt())).thenReturn(null);
        capturedConnection[0].onCustomTabsServiceConnected(
                new ComponentName(TWA_PROVIDER, "CustomTabsService"), mockClient);

        assertCustomTabFallbackIntent(activity, TWA_PROVIDER);
    }

    @Test
    public void launchFiveArg_withNullFallback_inCustomTabMode_doesNotThrowAndClearsToken() {
        TwaLauncherTestHelper.installCustomTabsProvider(mShadowPackageManager, CCT_PROVIDER);
        Token staleToken = Token.create(CCT_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);

        TwaLauncher launcher = new TwaLauncher(mContext, null, 1, tokenStore);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, null);

        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.calls.get(0));
        assertNull(tokenStore.load());
        assertNull(shadowOf(mContext).getNextStartedActivity());
    }

    @Test
    public void launchFiveArg_withNullFallback_inBrowserMode_doesNotThrowAndClearsToken() {
        TwaLauncherTestHelper.registerSignedPackage(mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);

        TwaLauncher launcher = new TwaLauncher(mContext, null, 1, tokenStore);
        assertNull(launcher.getProviderPackage());
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, null);

        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.calls.get(0));
        assertNull(tokenStore.load());
        assertNull(shadowOf(mContext).getNextStartedActivity());
    }

    @Test
    public void launchFiveArg_withNullFallback_onSynchronousBindFailure_doesNotThrowAndClearsToken() {
        TwaLauncherTestHelper.installTrustedWebActivityProvider(
                mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);

        Context bindFailingContext = new ContextWrapper(mContext) {
            @Override
            public boolean bindService(Intent service, ServiceConnection conn, int flags) {
                return false;
            }
        };

        TwaLauncher launcher = new TwaLauncher(bindFailingContext, null, 1, tokenStore);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, null);

        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.calls.get(0));
        assertNull(tokenStore.load());
        assertNull(shadowOf(mContext).getNextStartedActivity());
    }

    @Test
    public void launchFiveArg_withNullFallback_whenAsyncNewSessionReturnsNull_doesNotThrowAndClearsToken() {
        TwaLauncherTestHelper.installTrustedWebActivityProvider(
                mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);

        final CustomTabsServiceConnection[] capturedConnection = new CustomTabsServiceConnection[1];
        Context capturingContext = new ContextWrapper(mContext) {
            @Override
            public boolean bindService(Intent service, ServiceConnection conn, int flags) {
                capturedConnection[0] = (CustomTabsServiceConnection) conn;
                return true;
            }
        };

        TwaLauncher launcher = new TwaLauncher(capturingContext, null, 42, tokenStore);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, null);

        assertTrue(tokenStore.calls.isEmpty());
        assertNotNull(capturedConnection[0]);

        CustomTabsClient mockClient = mock(CustomTabsClient.class);
        when(mockClient.newSession(any(), eq(42))).thenReturn(null);
        capturedConnection[0].onCustomTabsServiceConnected(
                new ComponentName(TWA_PROVIDER, "CustomTabsService"), mockClient);

        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.calls.get(0));
        assertNull(tokenStore.load());
        assertNull(shadowOf(mContext).getNextStartedActivity());
    }
}
