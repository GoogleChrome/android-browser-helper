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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.graphics.ColorUtils;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.core.view.insets.ProtectionLayout;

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
import java.util.Arrays;

@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class WebViewFallbackActivityTest {
    private static final String DEFAULT_URL = "https://www.example.com/twa/home";
    private static final String EXTRA_ORIGIN = "https://sub.example.com";
    private static final int EXTRA_ORIGINS_RES_ID = 0x7f030002;
    private static final String KEY_PREFIX =
            "com.google.browser.examples.twawebviewfallback.WebViewFallbackActivity.";
    private static final String KEY_LAUNCH_URI = KEY_PREFIX + "LAUNCH_URL";
    private static final String KEY_NAVIGATION_BAR_COLOR = KEY_PREFIX + "KEY_NAVIGATION_BAR_COLOR";
    private static final String KEY_STATUS_BAR_COLOR = KEY_PREFIX + "KEY_STATUS_BAR_COLOR";
    private static final String KEY_EXTRA_ORIGINS = KEY_PREFIX + "KEY_EXTRA_ORIGINS";

    public static class TestWebViewFallbackActivity extends WebViewFallbackActivity {
        int setupWebSettingsCallCount = 0;
        boolean throwActivityNotFoundOnStartActivity = false;

        @Override
        public Resources getResources() {
            Resources spied = spy(super.getResources());
            doReturn(new String[]{EXTRA_ORIGIN}).when(spied).getStringArray(EXTRA_ORIGINS_RES_ID);
            return spied;
        }

        @Override
        protected void setupWebSettings(WebSettings webSettings) {
            super.setupWebSettings(webSettings);
            setupWebSettingsCallCount++;
        }

        @Override
        public void startActivity(Intent intent) {
            if (throwActivityNotFoundOnStartActivity) {
                throw new ActivityNotFoundException("No browser installed");
            }
            super.startActivity(intent);
        }

        @Override
        public void startActivity(Intent intent, Bundle options) {
            if (throwActivityNotFoundOnStartActivity) {
                throw new ActivityNotFoundException("No browser installed");
            }
            super.startActivity(intent, options);
        }
    }

    private Context mContext;
    private ShadowPackageManager mShadowPackageManager;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.application;
        mShadowPackageManager = shadowOf(mContext.getPackageManager());

        PackageInfo packageInfo = new PackageInfo();
        packageInfo.packageName = mContext.getPackageName();

        ActivityInfo launcherActivityInfo = new ActivityInfo();
        launcherActivityInfo.packageName = mContext.getPackageName();
        launcherActivityInfo.name = LauncherActivity.class.getName();
        launcherActivityInfo.metaData = new Bundle();
        launcherActivityInfo.metaData.putString(
                "android.support.customtabs.trusted.DEFAULT_URL", DEFAULT_URL);
        launcherActivityInfo.metaData.putInt(
                "android.support.customtabs.trusted.ADDITIONAL_TRUSTED_ORIGINS",
                EXTRA_ORIGINS_RES_ID);

        ActivityInfo webViewActivityInfo = new ActivityInfo();
        webViewActivityInfo.packageName = mContext.getPackageName();
        webViewActivityInfo.name = TestWebViewFallbackActivity.class.getName();

        packageInfo.activities = new ActivityInfo[]{
                launcherActivityInfo, webViewActivityInfo
        };
        mShadowPackageManager.addPackage(packageInfo);
    }

    // Note: ProtectionLayout (androidx.core 1.17.0) places non-protection content children at
    // index 0 and appends internal PROTECTION_VIEW children tagged with FrameLayout.LayoutParams
    // gravity on attach; tests below rely on that layout structure since ProtectionLayout exposes
    // no public getter for its protections.
    private static ProtectionLayout getProtectionLayout(WebViewFallbackActivity activity) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        assertNotNull(content);
        assertEquals(1, content.getChildCount());
        assertTrue(content.getChildAt(0) instanceof ProtectionLayout);
        return (ProtectionLayout) content.getChildAt(0);
    }

    private static FrameLayout getWebViewContainer(WebViewFallbackActivity activity) {
        ProtectionLayout protectionLayout = getProtectionLayout(activity);
        assertTrue(protectionLayout.getChildCount() >= 1);
        assertTrue(protectionLayout.getChildAt(0) instanceof FrameLayout);
        return (FrameLayout) protectionLayout.getChildAt(0);
    }

    private static WebView getLoadedWebView(WebViewFallbackActivity activity) {
        FrameLayout webViewContainer = getWebViewContainer(activity);
        assertEquals(1, webViewContainer.getChildCount());
        assertTrue(webViewContainer.getChildAt(0) instanceof WebView);
        return (WebView) webViewContainer.getChildAt(0);
    }

    private static int getProtectionColorForGravity(
            ProtectionLayout protectionLayout, int gravity) {
        for (int i = 1; i < protectionLayout.getChildCount(); i++) {
            View child = protectionLayout.getChildAt(i);
            ViewGroup.LayoutParams lp = child.getLayoutParams();
            if (lp instanceof FrameLayout.LayoutParams
                    && ((FrameLayout.LayoutParams) lp).gravity == gravity) {
                assertTrue(child.getBackground() instanceof ColorDrawable);
                return ((ColorDrawable) child.getBackground()).getColor();
            }
        }
        throw new AssertionError("No protection view found for gravity " + gravity);
    }

    @Test
    public void onCreate_acceptsTrustedLaunchUrl() {
        Uri trustedDeepLink = Uri.parse("https://www.example.com/articles/42");
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, trustedDeepLink);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        assertEquals(trustedDeepLink.toString(), shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void onCreate_acceptsUppercaseHttpsLaunchUrl() {
        Uri uppercaseLaunchUri = Uri.parse("HTTPS://www.example.com/articles/42");
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, uppercaseLaunchUri);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        assertEquals(uppercaseLaunchUri.toString(), shadowOf(webView).getLastLoadedUrl());
    }

    @Test
    public void onCreate_loadsLaunchUrlWithoutOriginRevalidation() {
        Uri customAllowedUri = Uri.parse("https://partner.example.net/callback");
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, customAllowedUri);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        assertEquals(customAllowedUri.toString(), shadowOf(webView).getLastLoadedUrl());
    }

    public static class BareHostExtraOriginWebViewFallbackActivity extends WebViewFallbackActivity {
        @Override
        public Resources getResources() {
            Resources spied = spy(super.getResources());
            doReturn(new String[]{"bare.example.com", "bareport.example.com:8443"})
                    .when(spied).getStringArray(EXTRA_ORIGINS_RES_ID);
            return spied;
        }
    }

    @Test
    public void webViewFallback_ignoresSchemeLessExtraOrigin() {
        PackageInfo packageInfo = mShadowPackageManager.getInternalMutablePackageInfo(
                mContext.getPackageName());
        ActivityInfo bareHostActivityInfo = new ActivityInfo();
        bareHostActivityInfo.packageName = mContext.getPackageName();
        bareHostActivityInfo.name = BareHostExtraOriginWebViewFallbackActivity.class.getName();
        packageInfo.activities = new ActivityInfo[]{
                packageInfo.activities[0],
                packageInfo.activities[1],
                bareHostActivityInfo
        };

        Uri trustedLaunchUri = Uri.parse(DEFAULT_URL);
        ArrayList<String> extraOrigins = new ArrayList<>(
                Arrays.asList("bare.example.com", "https://bareport.example.com:8443"));
        Intent intent = new Intent(mContext, BareHostExtraOriginWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, trustedLaunchUri)
                .putStringArrayListExtra(KEY_EXTRA_ORIGINS, extraOrigins);

        ActivityController<BareHostExtraOriginWebViewFallbackActivity> controller =
                Robolectric.buildActivity(BareHostExtraOriginWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        // Only full https origins are honoured; scheme-less entries are ignored, as before.
        assertTrue(client.shouldOverrideUrlLoading(
                webView, "https://bare.example.com/outside-twa"));
        assertFalse(client.shouldOverrideUrlLoading(
                webView, "https://bareport.example.com:8443/inside-twa"));
        assertTrue(client.shouldOverrideUrlLoading(
                webView, "https://www.evil.com/outside-twa"));
    }

    @SuppressWarnings("deprecation")
    @Test
    public void setupWebSettings_disablesFileAndContentAccess() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebSettings settings = webView.getSettings();
        assertFalse(settings.getAllowFileAccess());
        assertFalse(settings.getAllowContentAccess());
        assertFalse(settings.getAllowFileAccessFromFileURLs());
        assertFalse(settings.getAllowUniversalAccessFromFileURLs());

        WebSettings mockSettings = mock(WebSettings.class);
        controller.get().setupWebSettings(mockSettings);
        verify(mockSettings).setAllowFileAccess(false);
        verify(mockSettings).setAllowContentAccess(false);
        verify(mockSettings).setAllowFileAccessFromFileURLs(false);
        verify(mockSettings).setAllowUniversalAccessFromFileURLs(false);
    }

    @Test
    public void onRenderProcessGone_reappliesHardenedWebSettingsAndSubclassOverride() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        assertEquals(1, controller.get().setupWebSettingsCallCount);
        WebView initialWebView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(initialWebView).getWebViewClient();
        assertNotNull(client);

        assertTrue(client.onRenderProcessGone(
                initialWebView, mock(RenderProcessGoneDetail.class)));
        assertEquals(2, controller.get().setupWebSettingsCallCount);

        WebView replacementWebView = getLoadedWebView(controller.get());
        assertFalse(replacementWebView.getSettings().getAllowFileAccess());
        assertFalse(replacementWebView.getSettings().getAllowContentAccess());
    }

    @Test
    public void shouldOverrideUrlLoading_allowsDataUriInWebView() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        assertFalse(client.shouldOverrideUrlLoading(
                webView, "data:image/svg+xml;utf8,<svg></svg>"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());
    }

    @Test
    public void shouldOverrideUrlLoading_launchesExternalCctForUntrustedHttpAndHttps() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        String untrustedHttps = "https://www.untrusted.example/page";
        assertTrue(client.shouldOverrideUrlLoading(webView, untrustedHttps));
        Intent startedHttps = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull(startedHttps);
        assertEquals(Intent.ACTION_VIEW, startedHttps.getAction());
        assertEquals(Uri.parse(untrustedHttps), startedHttps.getData());

        // Cleartext http on the same host is not a trusted https origin and bounces out to CCT.
        String cleartextSameHost = "http://www.example.com/twa/home";
        assertTrue(client.shouldOverrideUrlLoading(webView, cleartextSameHost));
        Intent startedHttp = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull(startedHttp);
        assertEquals(Intent.ACTION_VIEW, startedHttp.getAction());
        assertEquals(Uri.parse(cleartextSameHost), startedHttp.getData());
    }

    @Test
    public void shouldOverrideUrlLoading_blocksDisallowedSchemesWithoutStartingExternalActivity() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        String[] disallowedUris = new String[]{
                "file:///data/data/" + mContext.getPackageName() + "/shared_prefs/secret.xml",
                "content://" + mContext.getPackageName() + ".provider/secret",
                "intent://scan/#Intent;scheme=zxing;package=com.google.zxing.client.android;end",
                "javascript:alert(1)",
                "FILE:///sdcard/Download/test.html"
        };

        for (String uri : disallowedUris) {
            assertTrue("Expected shouldOverrideUrlLoading to block " + uri,
                    client.shouldOverrideUrlLoading(webView, uri));
            assertNull("Expected no external Activity to be started for " + uri,
                    shadowOf(controller.get()).getNextStartedActivity());
        }
    }

    @Test
    public void shouldOverrideUrlLoading_failsClosedWhenExternalBrowserThrowsActivityNotFoundException() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();
        controller.get().throwActivityNotFoundOnStartActivity = true;

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        // Must return true (cancel the in-WebView load) even when launching an external browser
        // throws ActivityNotFoundException.
        assertTrue(client.shouldOverrideUrlLoading(
                webView, "https://www.untrusted.example/page"));
    }

    @Test
    public void shouldOverrideUrlLoading_intentFilterOnlyOriginTreatedAsUntrustedAndLaunchesCct() {
        Uri filterUri = Uri.parse("https://airhorner.com/other");
        Intent probe = new Intent(Intent.ACTION_VIEW, filterUri)
                .addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(mContext.getPackageName());
        IntentFilter filter = new IntentFilter(Intent.ACTION_VIEW);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        filter.addCategory(Intent.CATEGORY_BROWSABLE);
        filter.addDataScheme("https");
        filter.addDataAuthority("airhorner.com", null);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = mContext.getPackageName();
        resolveInfo.activityInfo.name = LauncherActivity.class.getName();
        resolveInfo.filter = filter;
        mShadowPackageManager.addResolveInfoForIntent(probe, resolveInfo);

        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        assertTrue(client.shouldOverrideUrlLoading(webView, "https://airhorner.com/other"));
        Intent started = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(Intent.ACTION_VIEW, started.getAction());
        assertEquals(Uri.parse("https://airhorner.com/other"), started.getData());
        assertTrue(started.hasExtra(androidx.browser.customtabs.CustomTabsIntent.EXTRA_SESSION));
    }

    @Test
    public void shouldOverrideUrlLoading_launchesBrowsableActionViewWithoutCctExtrasForExternalSchemes() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        String[] externalSchemeUris = new String[]{
                "tel:+15551234",
                "mailto:user@example.com",
                "myapp://x"
        };

        for (String uriString : externalSchemeUris) {
            assertTrue(client.shouldOverrideUrlLoading(webView, uriString));
            Intent started = shadowOf(controller.get()).getNextStartedActivity();
            assertNotNull("Expected ACTION_VIEW for " + uriString, started);
            assertEquals(Intent.ACTION_VIEW, started.getAction());
            assertEquals(Uri.parse(uriString), started.getData());
            assertTrue(started.hasCategory(Intent.CATEGORY_BROWSABLE));
            assertNull(started.getComponent());
            assertNull(started.getSelector());
            assertFalse(started.hasExtra(androidx.browser.customtabs.CustomTabsIntent.EXTRA_SESSION));
        }
    }

    @Test
    public void shouldOverrideUrlLoading_failsClosedWhenExternalSchemeThrowsActivityNotFoundException() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();
        controller.get().throwActivityNotFoundOnStartActivity = true;

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        assertTrue(client.shouldOverrideUrlLoading(webView, "tel:+15551234"));
    }

    @Test
    public void shouldOverrideUrlLoading_subframeNavigationsDoNotStartExternalActivities() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        android.webkit.WebResourceRequest untrustedHttpsSubframe =
                mock(android.webkit.WebResourceRequest.class);
        doReturn(Uri.parse("https://www.untrusted.example/sub")).when(untrustedHttpsSubframe).getUrl();
        doReturn(false).when(untrustedHttpsSubframe).isForMainFrame();
        assertTrue(client.shouldOverrideUrlLoading(webView, untrustedHttpsSubframe));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        android.webkit.WebResourceRequest telSubframe =
                mock(android.webkit.WebResourceRequest.class);
        doReturn(Uri.parse("tel:+15551234")).when(telSubframe).getUrl();
        doReturn(false).when(telSubframe).isForMainFrame();
        assertTrue(client.shouldOverrideUrlLoading(webView, telSubframe));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        android.webkit.WebResourceRequest trustedHttpsSubframe =
                mock(android.webkit.WebResourceRequest.class);
        doReturn(Uri.parse("https://www.example.com/embed")).when(trustedHttpsSubframe).getUrl();
        doReturn(false).when(trustedHttpsSubframe).isForMainFrame();
        assertFalse(client.shouldOverrideUrlLoading(webView, trustedHttpsSubframe));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());
    }

    @Test
    public void shouldOverrideUrlLoading_allowsAboutBlankAndSrcdocButBlocksOtherAboutUris() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        assertFalse(client.shouldOverrideUrlLoading(webView, "about:blank"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        assertFalse(client.shouldOverrideUrlLoading(webView, "about:srcdoc"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        assertTrue(client.shouldOverrideUrlLoading(webView, "about:config"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());
    }

    @Test
    public void shouldOverrideUrlLoading_allowsTrustedOriginBlobAndBlocksUntrustedBlob() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertNotNull(client);

        assertFalse(client.shouldOverrideUrlLoading(
                webView, "blob:https://www.example.com/123e4567-e89b-12d3-a456-426614174000"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        assertTrue(client.shouldOverrideUrlLoading(
                webView, "blob:https://www.evil.com/123e4567-e89b-12d3-a456-426614174000"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());

        assertTrue(client.shouldOverrideUrlLoading(webView, "blob:https:x"));
        assertNull(shadowOf(controller.get()).getNextStartedActivity());
    }

    public static class WrappingWebViewClientFallbackActivity extends TestWebViewFallbackActivity {
        FallbackWebViewClient wrapperClient;

        @Override
        protected WebViewClient createWebViewClient() {
            wrapperClient = new FallbackWebViewClient() {
                @Override
                protected boolean shouldOverrideUrlLoading(
                        @androidx.annotation.NonNull Uri url, boolean isMainFrame) {
                    if ("myapp".equalsIgnoreCase(url.getScheme())) {
                        return false;
                    }
                    return super.shouldOverrideUrlLoading(url, isMainFrame);
                }
            };
            return wrapperClient;
        }
    }

    @Test
    public void onRenderProcessGone_preservesCustomWebViewClientWrapper() {
        PackageInfo packageInfo = mShadowPackageManager.getInternalMutablePackageInfo(
                mContext.getPackageName());
        ActivityInfo wrappingActivityInfo = new ActivityInfo();
        wrappingActivityInfo.packageName = mContext.getPackageName();
        wrappingActivityInfo.name = WrappingWebViewClientFallbackActivity.class.getName();
        packageInfo.activities = new ActivityInfo[]{
                packageInfo.activities[0],
                packageInfo.activities[1],
                wrappingActivityInfo
        };

        Intent intent = new Intent(mContext, WrappingWebViewClientFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<WrappingWebViewClientFallbackActivity> controller =
                Robolectric.buildActivity(WrappingWebViewClientFallbackActivity.class, intent);
        controller.create();

        WebView initialWebView = getLoadedWebView(controller.get());
        WebViewClient initialClient = shadowOf(initialWebView).getWebViewClient();
        org.junit.Assert.assertSame(controller.get().wrapperClient, initialClient);
        assertFalse(initialClient.shouldOverrideUrlLoading(initialWebView, "myapp://x"));
        assertTrue(controller.get().wrapperClient.isTrustedOrigin(Uri.parse(DEFAULT_URL)));
        assertFalse(controller.get().wrapperClient.isTrustedOrigin(
                Uri.parse("https://www.untrusted.example/page")));

        assertTrue(initialClient.onRenderProcessGone(
                initialWebView, mock(RenderProcessGoneDetail.class)));

        WebView replacementWebView = getLoadedWebView(controller.get());
        WebViewClient replacementClient = shadowOf(replacementWebView).getWebViewClient();
        org.junit.Assert.assertSame(controller.get().wrapperClient, replacementClient);
        assertFalse(replacementClient.shouldOverrideUrlLoading(replacementWebView, "myapp://x"));
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.Q})
    public void onCreate_enablesEdgeToEdgeAndDisablesNavBarContrastEnforced_api29() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebViewFallbackActivity activity = controller.get();
        int flags = activity.getWindow().getAttributes().flags;
        assertTrue((flags & WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0);
        assertFalse(activity.getWindow().isNavigationBarContrastEnforced());
        assertEquals(Color.TRANSPARENT, activity.getWindow().getStatusBarColor());
        assertEquals(Color.TRANSPARENT, activity.getWindow().getNavigationBarColor());
        assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
                activity.getWindow().getAttributes().layoutInDisplayCutoutMode);
        int expectedLayoutFlags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN;
        assertEquals(expectedLayoutFlags,
                activity.getWindow().getDecorView().getSystemUiVisibility() & expectedLayoutFlags);
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.R})
    public void onCreate_enablesEdgeToEdgeAndDisablesNavBarContrastEnforced_api30() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        WebViewFallbackActivity activity = controller.get();
        int flags = activity.getWindow().getAttributes().flags;
        assertTrue((flags & WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS) != 0);
        assertFalse(activity.getWindow().isNavigationBarContrastEnforced());
        assertEquals(Color.TRANSPARENT, activity.getWindow().getStatusBarColor());
        assertEquals(Color.TRANSPARENT, activity.getWindow().getNavigationBarColor());
        assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
                activity.getWindow().getAttributes().layoutInDisplayCutoutMode);
    }

    @Test
    public void onCreate_appliesColorProtectionsAndContainerBgFromIntentExtras() {
        int statusColor = Color.rgb(0x12, 0x34, 0x56);
        int navColor = Color.rgb(0xAB, 0xCD, 0xEF);
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, statusColor)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, navColor);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        ProtectionLayout protectionLayout = getProtectionLayout(controller.get());
        assertEquals(5, protectionLayout.getChildCount());
        assertEquals(statusColor, getProtectionColorForGravity(protectionLayout, Gravity.TOP));
        assertEquals(navColor, getProtectionColorForGravity(protectionLayout, Gravity.BOTTOM));
        assertEquals(navColor, getProtectionColorForGravity(protectionLayout, Gravity.LEFT));
        assertEquals(navColor, getProtectionColorForGravity(protectionLayout, Gravity.RIGHT));

        FrameLayout webViewContainer = getWebViewContainer(controller.get());
        assertTrue(webViewContainer.getBackground() instanceof ColorDrawable);
        assertEquals(navColor, ((ColorDrawable) webViewContainer.getBackground()).getColor());

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertTrue(client.shouldOverrideUrlLoading(webView, "https://www.untrusted.example/page"));
        Intent started = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(statusColor, started.getIntExtra(CustomTabsIntent.EXTRA_TOOLBAR_COLOR, 0));
    }

    public static class MaterialLightThemeWebViewFallbackActivity
            extends TestWebViewFallbackActivity {}

    public static class TranslucentThemeWebViewFallbackActivity
            extends TestWebViewFallbackActivity {}

    public static class SoftInputModeWebViewFallbackActivity
            extends TestWebViewFallbackActivity {}

    private void appendActivityInfo(ActivityInfo activityInfo) {
        PackageInfo packageInfo = mShadowPackageManager.getInternalMutablePackageInfo(
                mContext.getPackageName());
        int oldLength = packageInfo.activities.length;
        packageInfo.activities = Arrays.copyOf(packageInfo.activities, oldLength + 1);
        packageInfo.activities[oldLength] = activityInfo;
    }

    @Test
    public void onCreate_omittedExtrasUsesOpaqueThemeColors() {
        ActivityInfo materialLightInfo = new ActivityInfo();
        materialLightInfo.packageName = mContext.getPackageName();
        materialLightInfo.name = MaterialLightThemeWebViewFallbackActivity.class.getName();
        materialLightInfo.theme = android.R.style.Theme_Material_Light_NoActionBar;
        appendActivityInfo(materialLightInfo);

        Intent intent = new Intent(mContext, MaterialLightThemeWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<MaterialLightThemeWebViewFallbackActivity> controller =
                Robolectric.buildActivity(MaterialLightThemeWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        TypedArray expectedStatusTa = controller.get().obtainStyledAttributes(
                new int[]{android.R.attr.statusBarColor});
        int expectedStatusColor = expectedStatusTa.getColor(0, Color.TRANSPARENT);
        expectedStatusTa.recycle();
        TypedArray expectedNavTa = controller.get().obtainStyledAttributes(
                new int[]{android.R.attr.navigationBarColor});
        int expectedNavColor = expectedNavTa.getColor(0, Color.TRANSPARENT);
        expectedNavTa.recycle();
        assertEquals(255, Color.alpha(expectedStatusColor));
        assertEquals(255, Color.alpha(expectedNavColor));

        ProtectionLayout protectionLayout = getProtectionLayout(controller.get());
        assertEquals(expectedStatusColor,
                getProtectionColorForGravity(protectionLayout, Gravity.TOP));
        assertEquals(expectedNavColor,
                getProtectionColorForGravity(protectionLayout, Gravity.BOTTOM));
        assertEquals(expectedNavColor,
                getProtectionColorForGravity(protectionLayout, Gravity.LEFT));
        assertEquals(expectedNavColor,
                getProtectionColorForGravity(protectionLayout, Gravity.RIGHT));

        WebView webView = getLoadedWebView(controller.get());
        WebViewClient client = shadowOf(webView).getWebViewClient();
        assertTrue(client.shouldOverrideUrlLoading(webView, "https://www.untrusted.example/page"));
        Intent started = shadowOf(controller.get()).getNextStartedActivity();
        assertNotNull(started);
        assertEquals(expectedStatusColor,
                started.getIntExtra(CustomTabsIntent.EXTRA_TOOLBAR_COLOR, 0));
    }

    @Test
    public void onCreate_translucentWindowTheme_preservesOpaqueBarsAndContainer() {
        ActivityInfo translucentInfo = new ActivityInfo();
        translucentInfo.packageName = mContext.getPackageName();
        translucentInfo.name = TranslucentThemeWebViewFallbackActivity.class.getName();
        translucentInfo.theme = android.R.style.Theme_Translucent_NoTitleBar;
        appendActivityInfo(translucentInfo);

        Intent intent = new Intent(mContext, TranslucentThemeWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TranslucentThemeWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TranslucentThemeWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        // Theme_Translucent_NoTitleBar inherits opaque @color/black system bar attributes.
        ProtectionLayout protectionLayout = getProtectionLayout(controller.get());
        assertEquals(Color.BLACK, getProtectionColorForGravity(protectionLayout, Gravity.TOP));
        assertEquals(Color.BLACK, getProtectionColorForGravity(protectionLayout, Gravity.BOTTOM));
        assertEquals(Color.BLACK, getProtectionColorForGravity(protectionLayout, Gravity.LEFT));
        assertEquals(Color.BLACK, getProtectionColorForGravity(protectionLayout, Gravity.RIGHT));

        FrameLayout webViewContainer = getWebViewContainer(controller.get());
        assertTrue(webViewContainer.getBackground() instanceof ColorDrawable);
        assertEquals(Color.BLACK, ((ColorDrawable) webViewContainer.getBackground()).getColor());
    }

    @Test
    public void extractOpaqueColorOrWhite_preservesOpaqueAndFallsBackForNonOpaqueOrMissing() {
        TypedArray opaqueTa = mock(TypedArray.class);
        int opaqueColor = Color.rgb(0x20, 0x40, 0x60);
        doReturn(true).when(opaqueTa).hasValue(0);
        doReturn(opaqueColor).when(opaqueTa).getColor(0, Color.TRANSPARENT);
        assertEquals(opaqueColor, WebViewFallbackActivity.extractOpaqueColorOrWhite(opaqueTa));
        verify(opaqueTa).recycle();

        TypedArray translucentTa = mock(TypedArray.class);
        doReturn(true).when(translucentTa).hasValue(0);
        doReturn(0x80112233).when(translucentTa).getColor(0, Color.TRANSPARENT);
        assertEquals(Color.WHITE, WebViewFallbackActivity.extractOpaqueColorOrWhite(translucentTa));
        verify(translucentTa).recycle();

        TypedArray transparentTa = mock(TypedArray.class);
        doReturn(true).when(transparentTa).hasValue(0);
        doReturn(Color.TRANSPARENT).when(transparentTa).getColor(0, Color.TRANSPARENT);
        assertEquals(Color.WHITE, WebViewFallbackActivity.extractOpaqueColorOrWhite(transparentTa));
        verify(transparentTa).recycle();

        TypedArray missingTa = mock(TypedArray.class);
        doReturn(false).when(missingTa).hasValue(0);
        assertEquals(Color.WHITE, WebViewFallbackActivity.extractOpaqueColorOrWhite(missingTa));
        verify(missingTa).recycle();

        TypedArray nonColorTa = mock(TypedArray.class);
        doReturn(true).when(nonColorTa).hasValue(0);
        doThrow(new UnsupportedOperationException("not a color"))
                .when(nonColorTa).getColor(0, Color.TRANSPARENT);
        assertEquals(Color.WHITE, WebViewFallbackActivity.extractOpaqueColorOrWhite(nonColorTa));
        verify(nonColorTa).recycle();
    }

    @Test
    public void onCreate_semiTransparentNavBarExtra_doesNotDoubleCompositeAndKeepsConsistentIcons() {
        int semiTransparentNavColor = 0x40000000;
        int expectedComposited = ColorUtils.compositeColors(semiTransparentNavColor, Color.WHITE);
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.WHITE)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, semiTransparentNavColor);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        ProtectionLayout protectionLayout = getProtectionLayout(controller.get());
        assertEquals(expectedComposited,
                getProtectionColorForGravity(protectionLayout, Gravity.BOTTOM));
        assertEquals(expectedComposited,
                getProtectionColorForGravity(protectionLayout, Gravity.LEFT));
        assertEquals(expectedComposited,
                getProtectionColorForGravity(protectionLayout, Gravity.RIGHT));

        FrameLayout webViewContainer = getWebViewContainer(controller.get());
        assertTrue(webViewContainer.getBackground() instanceof ColorDrawable);
        assertEquals(expectedComposited,
                ((ColorDrawable) webViewContainer.getBackground()).getColor());

        WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(
                controller.get().getWindow(),
                controller.get().getWindow().getDecorView());
        assertTrue(insetsController.isAppearanceLightNavigationBars());
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.Q})
    public void onCreate_preR_setsAdjustResizeWhenUnspecifiedAndPreservesStateBits() {
        ActivityInfo activityInfo = new ActivityInfo();
        activityInfo.packageName = mContext.getPackageName();
        activityInfo.name = SoftInputModeWebViewFallbackActivity.class.getName();
        activityInfo.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        appendActivityInfo(activityInfo);

        Intent intent = new Intent(mContext, SoftInputModeWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<SoftInputModeWebViewFallbackActivity> controller =
                Robolectric.buildActivity(SoftInputModeWebViewFallbackActivity.class, intent);
        controller.create();

        int softInputMode = controller.get().getWindow().getAttributes().softInputMode;
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE,
                softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST);
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN,
                softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE);
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.Q})
    public void onCreate_preR_preservesExplicitManifestSoftInputAdjustMode() {
        ActivityInfo activityInfo = new ActivityInfo();
        activityInfo.packageName = mContext.getPackageName();
        activityInfo.name = SoftInputModeWebViewFallbackActivity.class.getName();
        activityInfo.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE;
        appendActivityInfo(activityInfo);

        Intent intent = new Intent(mContext, SoftInputModeWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<SoftInputModeWebViewFallbackActivity> controller =
                Robolectric.buildActivity(SoftInputModeWebViewFallbackActivity.class, intent);
        controller.create();

        int softInputMode = controller.get().getWindow().getAttributes().softInputMode;
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN,
                softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST);
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE,
                softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE);
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.R})
    public void onCreate_api30Plus_leavesUnspecifiedSoftInputModeUnchanged() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create();

        int softInputMode = controller.get().getWindow().getAttributes().softInputMode;
        assertEquals(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_UNSPECIFIED,
                softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST);
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.N_MR1})
    public void onCreate_preOreo_guardsLightNavBarWithBlackAndPreservesDarkNavBar() {
        // Light nav bar color (white) falls back to black on API 24-25 where light nav icons
        // are unsupported, while keeping light status bar color and dark status icons (API 23+).
        Intent lightNavIntent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.WHITE)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, Color.WHITE);
        ActivityController<TestWebViewFallbackActivity> lightController =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, lightNavIntent);
        lightController.create().start().resume().visible();

        ProtectionLayout lightProtection = getProtectionLayout(lightController.get());
        assertEquals(Color.WHITE, getProtectionColorForGravity(lightProtection, Gravity.TOP));
        assertEquals(Color.BLACK, getProtectionColorForGravity(lightProtection, Gravity.BOTTOM));
        assertEquals(Color.BLACK, getProtectionColorForGravity(lightProtection, Gravity.LEFT));
        assertEquals(Color.BLACK, getProtectionColorForGravity(lightProtection, Gravity.RIGHT));
        FrameLayout lightContainer = getWebViewContainer(lightController.get());
        assertEquals(Color.BLACK, ((ColorDrawable) lightContainer.getBackground()).getColor());
        WindowInsetsControllerCompat lightInsetsController = WindowCompat.getInsetsController(
                lightController.get().getWindow(),
                lightController.get().getWindow().getDecorView());
        assertTrue(lightInsetsController.isAppearanceLightStatusBars());

        // Already-dark nav bar color is preserved on API 24-25.
        int darkNavColor = Color.rgb(0x10, 0x20, 0x30);
        Intent darkNavIntent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.BLACK)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, darkNavColor);
        ActivityController<TestWebViewFallbackActivity> darkController =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, darkNavIntent);
        darkController.create().start().resume().visible();

        ProtectionLayout darkProtection = getProtectionLayout(darkController.get());
        assertEquals(darkNavColor, getProtectionColorForGravity(darkProtection, Gravity.BOTTOM));
        assertEquals(darkNavColor, getProtectionColorForGravity(darkProtection, Gravity.LEFT));
        assertEquals(darkNavColor, getProtectionColorForGravity(darkProtection, Gravity.RIGHT));
        FrameLayout darkContainer = getWebViewContainer(darkController.get());
        assertEquals(darkNavColor, ((ColorDrawable) darkContainer.getBackground()).getColor());
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.R})
    public void webViewContainer_padsForSystemBarsDisplayCutoutAndImeAndHasOpaqueBackground() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        FrameLayout webViewContainer = getWebViewContainer(controller.get());
        assertTrue(webViewContainer.getBackground() instanceof ColorDrawable);
        int bgColor = ((ColorDrawable) webViewContainer.getBackground()).getColor();
        assertEquals(255, Color.alpha(bgColor));

        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(10, 24, 12, 48))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(30, 16, 0, 0))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, 300))
                .build();

        ViewCompat.dispatchApplyWindowInsets(webViewContainer, insets);

        assertEquals(30, webViewContainer.getPaddingLeft());
        assertEquals(24, webViewContainer.getPaddingTop());
        assertEquals(12, webViewContainer.getPaddingRight());
        assertEquals(300, webViewContainer.getPaddingBottom());

        // When IME closes, bottom padding reverts to systemBars/displayCutout bottom inset.
        WindowInsetsCompat imeHiddenInsets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(10, 24, 12, 48))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(30, 16, 0, 0))
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .build();
        ViewCompat.dispatchApplyWindowInsets(webViewContainer, imeHiddenInsets);
        assertEquals(48, webViewContainer.getPaddingBottom());
    }

    @Test
    public void onCreate_setsLightAndDarkSystemBarIconAppearanceFromLuminance() {
        Intent lightStatusDarkNav = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.WHITE)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, Color.BLACK);
        ActivityController<TestWebViewFallbackActivity> controller1 =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, lightStatusDarkNav);
        controller1.create();
        WindowInsetsControllerCompat insetsController1 = WindowCompat.getInsetsController(
                controller1.get().getWindow(),
                controller1.get().getWindow().getDecorView());
        assertTrue(insetsController1.isAppearanceLightStatusBars());
        assertFalse(insetsController1.isAppearanceLightNavigationBars());

        Intent darkStatusLightNav = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.BLACK)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, Color.WHITE);
        ActivityController<TestWebViewFallbackActivity> controller2 =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, darkStatusLightNav);
        controller2.create();
        WindowInsetsControllerCompat insetsController2 = WindowCompat.getInsetsController(
                controller2.get().getWindow(),
                controller2.get().getWindow().getDecorView());
        assertFalse(insetsController2.isAppearanceLightStatusBars());
        assertTrue(insetsController2.isAppearanceLightNavigationBars());

        // Transparent intent extras composite over the opaque container background (white),
        // selecting dark icons rather than treating alpha=0 as black.
        Intent transparentExtras = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.TRANSPARENT)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, Color.TRANSPARENT);
        ActivityController<TestWebViewFallbackActivity> controller3 =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, transparentExtras);
        controller3.create();
        WindowInsetsControllerCompat insetsController3 = WindowCompat.getInsetsController(
                controller3.get().getWindow(),
                controller3.get().getWindow().getDecorView());
        assertTrue(insetsController3.isAppearanceLightStatusBars());
        assertTrue(insetsController3.isAppearanceLightNavigationBars());
    }

    @Test
    public void onRenderProcessGone_preservesProtectionLayoutAndWebViewContainer() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        ProtectionLayout initialProtectionLayout = getProtectionLayout(controller.get());
        FrameLayout initialContainer = getWebViewContainer(controller.get());
        WebView initialWebView = getLoadedWebView(controller.get());

        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(0, 40, 0, 60))
                .build();
        ViewCompat.dispatchApplyWindowInsets(initialContainer, insets);
        assertEquals(40, initialContainer.getPaddingTop());
        assertEquals(60, initialContainer.getPaddingBottom());

        WebViewClient client = shadowOf(initialWebView).getWebViewClient();
        assertNotNull(client);
        assertTrue(client.onRenderProcessGone(
                initialWebView, mock(RenderProcessGoneDetail.class)));

        ProtectionLayout afterProtectionLayout = getProtectionLayout(controller.get());
        FrameLayout afterContainer = getWebViewContainer(controller.get());
        WebView replacementWebView = getLoadedWebView(controller.get());

        assertSame(initialProtectionLayout, afterProtectionLayout);
        assertSame(initialContainer, afterContainer);
        assertNotSame(initialWebView, replacementWebView);
        assertEquals(40, afterContainer.getPaddingTop());
        assertEquals(60, afterContainer.getPaddingBottom());
        assertEquals(1, afterContainer.getChildCount());
    }

    @Test
    public void customViewFullscreen_hidesAndRestoresSystemBarsAndBehavior() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL))
                .putExtra(KEY_STATUS_BAR_COLOR, Color.WHITE)
                .putExtra(KEY_NAVIGATION_BAR_COLOR, Color.BLACK);

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        WebViewFallbackActivity activity = controller.get();
        WebView webView = getLoadedWebView(activity);
        WebChromeClient chromeClient = shadowOf(webView).getWebChromeClient();
        assertNotNull(chromeClient);

        WindowInsetsControllerCompat insetsController = WindowCompat.getInsetsController(
                activity.getWindow(), activity.getWindow().getDecorView());
        int initialBehavior = insetsController.getSystemBarsBehavior();
        assertTrue(insetsController.isAppearanceLightStatusBars());
        assertFalse(insetsController.isAppearanceLightNavigationBars());

        // Calling onHideCustomView before entering fullscreen is a no-op.
        chromeClient.onHideCustomView();
        assertEquals(initialBehavior, insetsController.getSystemBarsBehavior());

        // Enter fullscreen with first custom view.
        View firstCustomView = new View(activity);
        chromeClient.onShowCustomView(
                firstCustomView, mock(WebChromeClient.CustomViewCallback.class));

        ViewGroup content = activity.findViewById(android.R.id.content);
        assertSame(content, firstCustomView.getParent());
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                insetsController.getSystemBarsBehavior());
        int hiddenFlags = View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        assertEquals(hiddenFlags,
                activity.getWindow().getDecorView().getSystemUiVisibility() & hiddenFlags);
        assertEquals(0,
                activity.getWindow().getAttributes().flags
                        & WindowManager.LayoutParams.FLAG_FULLSCREEN);

        // Replacing an active custom view removes the previous view without clobbering
        // the saved original system bars behavior.
        View secondCustomView = new View(activity);
        chromeClient.onShowCustomView(
                secondCustomView, mock(WebChromeClient.CustomViewCallback.class));
        assertNull(firstCustomView.getParent());
        assertSame(content, secondCustomView.getParent());
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                insetsController.getSystemBarsBehavior());

        // Exit fullscreen: removes custom view, restores behavior and system bars, and preserves
        // ProtectionLayout and bar icon contrast.
        chromeClient.onHideCustomView();
        assertNull(secondCustomView.getParent());
        assertEquals(1, content.getChildCount());
        assertTrue(content.getChildAt(0) instanceof ProtectionLayout);
        assertEquals(initialBehavior, insetsController.getSystemBarsBehavior());
        assertEquals(0,
                activity.getWindow().getDecorView().getSystemUiVisibility() & hiddenFlags);
        assertTrue(insetsController.isAppearanceLightStatusBars());
        assertFalse(insetsController.isAppearanceLightNavigationBars());
    }

    @Test
    @Config(sdk = {Build.VERSION_CODES.R})
    public void customViewFullscreen_api30_hidesAndRestoresSystemBars() {
        Intent intent = new Intent(mContext, TestWebViewFallbackActivity.class)
                .putExtra(KEY_LAUNCH_URI, Uri.parse(DEFAULT_URL));

        ActivityController<TestWebViewFallbackActivity> controller =
                Robolectric.buildActivity(TestWebViewFallbackActivity.class, intent);
        controller.create().start().resume().visible();

        WebViewFallbackActivity activity = controller.get();
        WebView webView = getLoadedWebView(activity);
        WebChromeClient chromeClient = shadowOf(webView).getWebChromeClient();
        assertNotNull(chromeClient);

        View decorView = activity.getWindow().getDecorView();
        WindowInsetsControllerCompat insetsController =
                WindowCompat.getInsetsController(activity.getWindow(), decorView);
        int initialBehavior = insetsController.getSystemBarsBehavior();

        // Seed visible system bar state in Robolectric's ShadowViewRootImpl before entering
        // fullscreen so the hide() -> false and show() -> true transitions are both observed.
        insetsController.show(WindowInsetsCompat.Type.systemBars());
        WindowInsetsCompat initialInsets = ViewCompat.getRootWindowInsets(decorView);
        assertNotNull(initialInsets);
        assertTrue(initialInsets.isVisible(WindowInsetsCompat.Type.statusBars()));
        assertTrue(initialInsets.isVisible(WindowInsetsCompat.Type.navigationBars()));

        View customView = new View(activity);
        chromeClient.onShowCustomView(
                customView, mock(WebChromeClient.CustomViewCallback.class));
        assertSame(activity.findViewById(android.R.id.content), customView.getParent());
        assertEquals(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
                insetsController.getSystemBarsBehavior());
        WindowInsetsCompat hiddenInsets = ViewCompat.getRootWindowInsets(decorView);
        assertNotNull(hiddenInsets);
        assertFalse(hiddenInsets.isVisible(WindowInsetsCompat.Type.statusBars()));
        assertFalse(hiddenInsets.isVisible(WindowInsetsCompat.Type.navigationBars()));

        chromeClient.onHideCustomView();
        assertNull(customView.getParent());
        assertEquals(initialBehavior, insetsController.getSystemBarsBehavior());
        WindowInsetsCompat restoredInsets = ViewCompat.getRootWindowInsets(decorView);
        assertNotNull(restoredInsets);
        assertTrue(restoredInsets.isVisible(WindowInsetsCompat.Type.statusBars()));
        assertTrue(restoredInsets.isVisible(WindowInsetsCompat.Type.navigationBars()));
    }
}
