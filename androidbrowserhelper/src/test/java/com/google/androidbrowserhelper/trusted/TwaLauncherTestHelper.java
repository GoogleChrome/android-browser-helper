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

import static androidx.browser.customtabs.CustomTabsService.TRUSTED_WEB_ACTIVITY_CATEGORY;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.browser.customtabs.CustomTabsService;
import androidx.browser.trusted.Token;
import androidx.browser.trusted.TokenStore;

import org.robolectric.shadows.ShadowPackageManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared Robolectric test fixtures and helpers for {@link TwaLauncher} tests.
 */
final class TwaLauncherTestHelper {

    private TwaLauncherTestHelper() {}

    /**
     * Hand-written fake {@link TokenStore} that records every {@link #store(Token)} call in order,
     * distinguishing "never called" from "called with {@code null}".
     */
    static final class RecordingTokenStore implements TokenStore {
        final List<Token> calls = new ArrayList<>();
        @Nullable
        Token currentToken;

        RecordingTokenStore(@Nullable Token initialToken) {
            this.currentToken = initialToken;
        }

        @Override
        public void store(@Nullable Token token) {
            calls.add(token);
            currentToken = token;
        }

        @Nullable
        @Override
        public Token load() {
            return currentToken;
        }
    }

    static void registerSignedPackage(ShadowPackageManager shadowPm, String packageName) {
        PackageInfo packageInfo = new PackageInfo();
        packageInfo.packageName = packageName;
        packageInfo.signatures = new Signature[]{new Signature("0102030405060708")};
        shadowPm.addPackage(packageInfo);
    }

    static void installBrowserActivity(ShadowPackageManager shadowPm, String packageName) {
        Intent intent = new Intent()
                .setData(Uri.fromParts("http", "", null))
                .setAction(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_BROWSABLE);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.activityInfo = new ActivityInfo();
        resolveInfo.activityInfo.packageName = packageName;
        shadowPm.addResolveInfoForIntent(intent, resolveInfo);
    }

    static void installCustomTabsProvider(ShadowPackageManager shadowPm, String packageName) {
        installProvider(shadowPm, packageName, false);
    }

    static void installTrustedWebActivityProvider(
            ShadowPackageManager shadowPm, String packageName) {
        installProvider(shadowPm, packageName, true);
    }

    private static void installProvider(
            ShadowPackageManager shadowPm, String packageName, boolean supportsTwa) {
        registerSignedPackage(shadowPm, packageName);
        installBrowserActivity(shadowPm, packageName);

        Intent serviceIntent = new Intent()
                .setAction(CustomTabsService.ACTION_CUSTOM_TABS_CONNECTION);
        ResolveInfo resolveInfo = new ResolveInfo();
        resolveInfo.serviceInfo = new ServiceInfo();
        resolveInfo.serviceInfo.packageName = packageName;
        if (supportsTwa) {
            resolveInfo.filter = mock(IntentFilter.class);
            when(resolveInfo.filter.hasCategory(eq(TRUSTED_WEB_ACTIVITY_CATEGORY)))
                    .thenReturn(true);
        }
        shadowPm.addResolveInfoForIntent(serviceIntent, resolveInfo);
    }
}
