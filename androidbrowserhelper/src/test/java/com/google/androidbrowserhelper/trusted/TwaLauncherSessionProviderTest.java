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

import static com.google.androidbrowserhelper.trusted.TwaLauncherTestHelper.installTrustedWebActivityProvider;
import static com.google.androidbrowserhelper.trusted.TwaLauncherTestHelper.registerSignedPackage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Build;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.trusted.Token;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.trusted.TwaLauncherTestHelper.RecordingTokenStore;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;
import org.robolectric.shadows.ShadowPackageManager;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

/** Unit tests for {@link TwaLauncher.SessionProvider}. */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class TwaLauncherSessionProviderTest {
    private static final Uri LAUNCH_URI = Uri.parse("https://www.example.com/");
    private static final String TWA_PROVIDER = "com.trustedweb.provider";
    private static final String OTHER_PROVIDER = "com.other.provider";
    private static final int SESSION_ID = 42;

    private static final class FakeSessionProvider implements TwaLauncher.SessionProvider {
        int acquireCount;
        String lastProvider;
        int lastSessionId;
        Uri lastLaunchUri;
        @Nullable CustomTabsCallback lastCustomTabsCallback;
        Callback lastCallback;
        final List<Callback> canceled = new ArrayList<>();
        @Nullable CustomTabsSession syncSession;
        @Nullable RuntimeException syncException;
        @Nullable RuntimeException cancelException;

        @Override
        public void acquireSession(
                @NonNull String providerPackage,
                int sessionId,
                @NonNull Uri launchUri,
                @Nullable CustomTabsCallback customTabsCallback,
                @NonNull Callback callback) {
            acquireCount++;
            lastProvider = providerPackage;
            lastSessionId = sessionId;
            lastLaunchUri = launchUri;
            lastCustomTabsCallback = customTabsCallback;
            lastCallback = callback;
            if (syncSession != null) {
                callback.onSessionCreated(syncSession);
            }
            if (syncException != null) {
                throw syncException;
            }
        }

        @Override
        public void cancel(@NonNull Callback callback) {
            canceled.add(callback);
            if (cancelException != null) {
                throw cancelException;
            }
        }
    }

    private Context mContext;
    private ShadowPackageManager mShadowPackageManager;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.application;
        mShadowPackageManager = shadowOf(mContext.getPackageManager());
        mShadowPackageManager.setSystemFeature(ChromeOsSupport.ARC_FEATURE, false);
    }

    private CustomTabsSession createMockSession(String packageName) {
        return CustomTabsSession.createMockSessionForTesting(
                new ComponentName(packageName, "CustomTabsService"));
    }

    @Test
    public void launch_withSessionProvider_delegatesAndDoesNotBindOrUnbind() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        Context spiedContext = spy(mContext);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        CustomTabsCallback customTabsCallback = new QualityEnforcer();
        int[] completions = {0};

        TwaLauncher launcher = new TwaLauncher(
                spiedContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                customTabsCallback, null, () -> completions[0]++, (c, b, p, cb) -> {});

        verify(spiedContext, never())
                .bindService(any(Intent.class), any(ServiceConnection.class), anyInt());
        assertEquals(1, provider.acquireCount);
        assertEquals(TWA_PROVIDER, provider.lastProvider);
        assertEquals(SESSION_ID, provider.lastSessionId);
        assertEquals(LAUNCH_URI, provider.lastLaunchUri);
        assertSame(customTabsCallback, provider.lastCustomTabsCallback);
        assertTrue(tokenStore.calls.isEmpty());

        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        assertEquals(1, tokenStore.calls.size());
        assertNotNull(tokenStore.load());
        assertTrue(tokenStore.load().matches(TWA_PROVIDER, mContext.getPackageManager()));
        assertEquals(1, completions[0]);

        launcher.destroy();
        verify(spiedContext, never()).unbindService(any(ServiceConnection.class));
        assertTrue(provider.canceled.isEmpty());
    }

    @Test
    public void launch_withSynchronousSessionDestroyingInCompletion_doesNotCancelOrUnbind() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        Context spiedContext = spy(mContext);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        provider.syncSession = createMockSession(TWA_PROVIDER);
        int[] completions = {0};

        TwaLauncher launcher = new TwaLauncher(
                spiedContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                null, null, () -> {
                    completions[0]++;
                    launcher.destroy();
                }, (c, b, p, cb) -> {});

        assertNull(provider.lastCustomTabsCallback);
        assertEquals(1, completions[0]);
        assertNotNull(tokenStore.load());
        assertTrue(provider.canceled.isEmpty());
        verify(spiedContext, never()).unbindService(any(ServiceConnection.class));
    }

    @Test
    public void launch_onSecondLaunchAfterCompletion_reQueriesProvider() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        int[] completions = {0};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completions[0]++, (c, b, p, cb) -> {});
        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));

        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completions[0]++, (c, b, p, cb) -> {});
        assertEquals(2, provider.acquireCount);
        assertTrue(provider.canceled.isEmpty());

        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        assertEquals(2, completions[0]);
    }

    @Test
    public void launch_onSessionFailure_clearsTokenAndRunsFallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();
        boolean[] fallbackCalled = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, (c, b, p, cb) -> fallbackCalled[0] = true);

        provider.lastCallback.onSessionCreationFailed();
        assertTrue(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());
    }

    @Test
    public void launch_onNullSession_clearsTokenAndRunsFallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();
        boolean[] fallbackCalled = {false};
        boolean[] completed = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completed[0] = true,
                (c, b, p, cb) -> fallbackCalled[0] = true);

        CustomTabsSession nullSession = null;
        provider.lastCallback.onSessionCreated(nullSession);
        assertFalse(completed[0]);
        assertTrue(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());
    }

    @Test
    public void launch_onMismatchedSessionPackage_clearsTokenAndRunsFallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        registerSignedPackage(mShadowPackageManager, OTHER_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();
        boolean[] fallbackCalled = {false};
        boolean[] completed = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completed[0] = true,
                (c, b, p, cb) -> fallbackCalled[0] = true);

        provider.lastCallback.onSessionCreated(createMockSession(OTHER_PROVIDER));
        assertFalse(completed[0]);
        assertTrue(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());
    }

    @Test
    public void launch_onDuplicateCallbackWhileActive_ignoresSecondCall() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        int[] completions = {0};
        boolean[] fallbackCalled = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completions[0]++,
                (c, b, p, cb) -> fallbackCalled[0] = true);

        TwaLauncher.SessionProvider.Callback callback = provider.lastCallback;
        callback.onSessionCreated(createMockSession(TWA_PROVIDER));
        callback.onSessionCreated(createMockSession(TWA_PROVIDER));
        callback.onSessionCreationFailed();

        assertEquals(1, completions[0]);
        assertFalse(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNotNull(tokenStore.load());
    }

    @Test
    public void launch_whilePending_cancelsPreviousAndIgnoresLateCallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        int[] completions = {0};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completions[0]++, (c, b, p, cb) -> {});
        TwaLauncher.SessionProvider.Callback firstCallback = provider.lastCallback;

        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completions[0]++, (c, b, p, cb) -> {});
        TwaLauncher.SessionProvider.Callback secondCallback = provider.lastCallback;

        assertEquals(1, provider.canceled.size());
        assertSame(firstCallback, provider.canceled.get(0));

        firstCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        assertEquals(0, completions[0]);
        assertTrue(tokenStore.calls.isEmpty());

        secondCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        assertEquals(1, completions[0]);
        assertEquals(1, tokenStore.calls.size());
    }

    @Test
    public void destroy_whilePending_cancelsAndIgnoresLateCallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        boolean[] completed = {false};
        boolean[] fallbackCalled = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completed[0] = true,
                (c, b, p, cb) -> fallbackCalled[0] = true);

        launcher.destroy();
        assertEquals(1, provider.canceled.size());
        assertSame(provider.lastCallback, provider.canceled.get(0));

        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        provider.lastCallback.onSessionCreationFailed();
        assertTrue(tokenStore.calls.isEmpty());
        assertFalse(completed[0]);
        assertFalse(fallbackCalled[0]);
    }

    @Test
    public void destroy_whenCancelThrows_clearsContextAndDoesNotRetryCancel() throws Exception {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        IllegalStateException expected = new IllegalStateException("cancel boom");
        provider.cancelException = expected;
        boolean[] completed = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completed[0] = true, (c, b, p, cb) -> {});

        try {
            launcher.destroy();
            fail("Expected IllegalStateException");
        } catch (IllegalStateException thrown) {
            assertSame(expected, thrown);
        }

        Field contextField = TwaLauncher.class.getDeclaredField("mContext");
        contextField.setAccessible(true);
        assertNull(contextField.get(launcher));

        launcher.destroy();
        assertEquals(1, provider.canceled.size());

        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        assertTrue(tokenStore.calls.isEmpty());
        assertFalse(completed[0]);
    }

    @Test
    public void launch_whenAcquireThrowsSynchronously_clearsTokenAndRunsFallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();
        provider.syncException = new IllegalStateException("boom");
        boolean[] completed = {false};
        boolean[] fallbackCalled = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, () -> completed[0] = true,
                (c, b, p, cb) -> fallbackCalled[0] = true);

        assertFalse(completed[0]);
        assertTrue(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());

        provider.lastCallback.onSessionCreated(createMockSession(TWA_PROVIDER));
        launcher.destroy();
        assertFalse(completed[0]);
        assertTrue(provider.canceled.isEmpty());
    }

    @Test
    public void launch_whenAcquireThrowsAfterSyncSession_rethrowsWithoutFallback() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();
        IllegalStateException expected = new IllegalStateException("boom");
        provider.syncSession = createMockSession(TWA_PROVIDER);
        provider.syncException = expected;
        int[] completions = {0};
        boolean[] fallbackCalled = {false};

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        try {
            launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                    new CustomTabsCallback(), null, () -> completions[0]++,
                    (c, b, p, cb) -> fallbackCalled[0] = true);
            fail("Expected IllegalStateException");
        } catch (IllegalStateException thrown) {
            assertSame(expected, thrown);
        }

        assertEquals(1, completions[0]);
        assertFalse(fallbackCalled[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNotNull(tokenStore.load());
    }

    @Test
    public void launch_onExpectedTokenMismatch_skipsProviderAndClearsToken() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        registerSignedPackage(mShadowPackageManager, OTHER_PROVIDER);
        Token expectedOtherToken = Token.create(OTHER_PROVIDER, mContext.getPackageManager());
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(expectedOtherToken);
        assertNotNull(staleToken);
        assertFalse(expectedOtherToken.matches(TWA_PROVIDER, mContext.getPackageManager()));
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();
        boolean[] fallbackCalled = {false};
        String[] fallbackProvider = {"unset"};

        TwaLauncher launcher = new TwaLauncher(
                mContext, TWA_PROVIDER, SESSION_ID, tokenStore, expectedOtherToken, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, (c, b, p, cb) -> {
                    fallbackCalled[0] = true;
                    fallbackProvider[0] = p;
                });

        assertEquals(0, provider.acquireCount);
        assertTrue(fallbackCalled[0]);
        assertNull(fallbackProvider[0]);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());
    }

    @Test
    public void launch_inNonTwaMode_skipsProviderAndClearsToken() {
        registerSignedPackage(mShadowPackageManager, TWA_PROVIDER);
        Token staleToken = Token.create(TWA_PROVIDER, mContext.getPackageManager());
        assertNotNull(staleToken);
        RecordingTokenStore tokenStore = new RecordingTokenStore(staleToken);
        FakeSessionProvider provider = new FakeSessionProvider();

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, SESSION_ID, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, (c, b, p, cb) -> {});

        assertEquals(0, provider.acquireCount);
        assertEquals(1, tokenStore.calls.size());
        assertNull(tokenStore.load());
    }

    @Test
    public void launch_withNullSessionId_usesDefaultSessionId() {
        installTrustedWebActivityProvider(mShadowPackageManager, TWA_PROVIDER);
        RecordingTokenStore tokenStore = new RecordingTokenStore(null);
        FakeSessionProvider provider = new FakeSessionProvider();

        TwaLauncher launcher = new TwaLauncher(
                mContext, null, null, tokenStore, null, provider);
        launcher.launch(new TrustedWebActivityIntentBuilder(LAUNCH_URI),
                new CustomTabsCallback(), null, null, (c, b, p, cb) -> {});

        assertEquals(1, provider.acquireCount);
        assertEquals(96375, provider.lastSessionId);
    }
}
