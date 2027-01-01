// Copyright 2019 Google Inc. All Rights Reserved.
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


import static android.R.style.Theme_DeviceDefault_Dialog_Alert;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.browser.customtabs.CustomTabsCallback;
import androidx.browser.customtabs.CustomTabsClient;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.browser.customtabs.CustomTabsService;
import androidx.browser.customtabs.CustomTabsServiceConnection;
import androidx.browser.customtabs.CustomTabsSession;
import androidx.browser.customtabs.TrustedWebUtils;
import androidx.browser.trusted.Token;
import androidx.browser.trusted.TokenStore;
import androidx.browser.trusted.TrustedWebActivityIntent;
import androidx.browser.trusted.TrustedWebActivityIntentBuilder;

import com.google.androidbrowserhelper.BuildConfig;
import com.google.androidbrowserhelper.R;
import com.google.androidbrowserhelper.trusted.splashscreens.SplashScreenStrategy;

import java.util.List;

/**
 * Encapsulates the steps necessary to launch a Trusted Web Activity, such as establishing a
 * connection with {@link CustomTabsService}.
 *
 * <p><b>Delegation token lifecycle:</b> On non-ARC devices, {@link TwaLauncher} manages the single
 * delegation {@link Token} in {@link TokenStore} (read by {@link DelegationService} and Play
 * Billing verification). The token is stored in {@link #launchWhenSessionEstablished} once the
 * chosen provider has bound its {@link CustomTabsService} and issued a {@link CustomTabsSession},
 * and is cleared ({@code mTokenStore.store(null)}) whenever a launch proceeds in a non-TWA mode
 * ({@code CUSTOM_TAB} / {@code BROWSER}) or when session establishment fails. It is deliberately
 * <em>not</em> cleared on {@link CustomTabsServiceConnection#onServiceDisconnected}, which is
 * transient. On ChromeOS/ARC ({@link ChromeOsSupport#isRunningOnArc}), {@link DelegationService}
 * owns the token and {@link TwaLauncher} neither stores nor clears it.
 */
public class TwaLauncher {
    private static final String TAG = "TwaLauncher";

    private static final int DEFAULT_SESSION_ID = 96375;

    private static final String EXTRA_STARTUP_UPTIME_MILLIS =
            "org.chromium.chrome.browser.customtabs.trusted.STARTUP_UPTIME_MILLIS";

    private static final String EXTRA_ANDROID_BROWSER_HELPER_VERSION =
            "org.chromium.chrome.browser.ANDROID_BROWSER_HELPER_VERSION";



    /** 
     * Strategy for showing a dialog when no browser is available. Interface exists just to
     * facilitate unit testing.
     */
    public interface BrowserUnavailableDialogStrategy {
        void show(Activity activity, boolean queryInstalledBrowsers, @Nullable String browserName);
    }

    private static BrowserUnavailableDialogStrategy sDialogStrategy =
            TwaLauncher::showBrowserUnavailableDialog;

    /** For testing: allows mocking the dialog show. */
    @VisibleForTesting
    public static void setDialogStrategyForTesting(BrowserUnavailableDialogStrategy strategy) {
        sDialogStrategy = strategy;
    }

    /**
     * Returns a FallbackStrategy that shows the browser unavailable dialog with the specified browser name.
     */
    public static FallbackStrategy getBlockedDialogFallbackStrategy(@Nullable String browserName) {
        return (context, twaBuilder, providerPackage, completionCallback) -> {
            if (context instanceof Activity) {
                sDialogStrategy.show((Activity) context, false, browserName);
            } else {
                Log.e(TAG, "Cannot show browser unavailable dialog without an Activity context.");
            }
        };
    }

    public static final FallbackStrategy CCT_FALLBACK_STRATEGY =
            (context, twaBuilder, providerPackage, completionCallback) -> {
        if (providerPackage == null) {
            providerPackage = CustomTabsClient.getPackageName(context, null);
        }
        if (providerPackage == null) {
            if (context instanceof Activity) {
                sDialogStrategy.show((Activity) context, true, null);
            } else {
                Log.e(TAG, "Cannot show browser unavailable dialog without an Activity context.");
            }
            return;
        }
        // CustomTabsIntent will fall back to launching the Browser if there are no Custom Tabs
        // providers installed.
        CustomTabsIntent intent = twaBuilder.buildCustomTabsIntent();
        if (providerPackage != null) {
            intent.intent.setPackage(providerPackage);
        }
        if (ChromeOsSupport.isRunningOnArc(context.getPackageManager())) {
            // Work around as ARC++ does not support native TWAs at the moment.
            intent.intent.putExtra(TrustedWebUtils.EXTRA_LAUNCH_AS_TRUSTED_WEB_ACTIVITY, true);
        }
        intent.launchUrl(context, twaBuilder.getUri());
        if (completionCallback != null) {
            completionCallback.run();
        }
    };

    public static final FallbackStrategy WEBVIEW_FALLBACK_STRATEGY =
            (context, twaBuilder, providerPackage, completionCallback) -> {
        Intent intent = WebViewFallbackActivity.createLaunchIntent(context,
                twaBuilder.getUri(), LauncherActivityMetadata.parse(context));
        context.startActivity(intent);
        if (completionCallback != null) {
            completionCallback.run();
        }
    };

    private Context mContext;

    @Nullable
    private final String mProviderPackage;

    @TwaProviderPicker.LaunchMode
    private final int mLaunchMode;

    private final int mSessionId;

    @Nullable
    private TwaCustomTabsServiceConnection mServiceConnection;

    @Nullable
    private CustomTabsSession mSession;

    private final TokenStore mTokenStore;

    private final boolean mTokenMismatch;

    @Nullable
    private final SessionProvider mSessionProvider;

    @Nullable
    private SessionProvider.Callback mPendingSessionCallback;

    private boolean mDestroyed;

    private long mStartupUptimeMillis;

    private boolean mServiceBound;

    public interface FallbackStrategy {
        void launch(Context context,
                    TrustedWebActivityIntentBuilder twaBuilder,
                    @Nullable String providerPackage,
                    @Nullable Runnable completionCallback);
    }

    /** Acquires and retains a {@link CustomTabsSession} beyond {@link TwaLauncher#destroy()}. */
    public interface SessionProvider {
        interface Callback {
            void onSessionCreated(@NonNull CustomTabsSession session);
            void onSessionCreationFailed();
        }

        /**
         * Acquires a session for {@code providerPackage} and {@code sessionId}, calling
         * {@code callback} at most once on the main thread (sync or async).
         *
         * <p>The provider owns binding, unbinding, and any warmup or non-blocking validation for
         * {@code launchUri}. Forward to {@code customTabsCallback} when non-null; reused sessions
         * keep their initial callback, and {@link QualityEnforcer#extraCallbackWithResult} returns
         * an empty {@link android.os.Bundle} rather than {@code null} for unknown callbacks.
         */
        void acquireSession(
                @NonNull String providerPackage,
                int sessionId,
                @NonNull Uri launchUri,
                @Nullable CustomTabsCallback customTabsCallback,
                @NonNull Callback callback);

        /** Drops any reference to {@code callback} when a pending request is canceled. */
        default void cancel(@NonNull Callback callback) {}
    }

    /**
     * Creates an instance that will automatically choose the browser to launch a TWA in.
     * If no browser supports TWA, will launch a usual Custom Tab (see {@link TwaProviderPicker}.
     */
    public TwaLauncher(Context context) {
        this(context, (String) null);
    }

    /**
     * Same as above, but also allows to specify a browser to launch. If specified, it is assumed to
     * support TWAs.
     */
    public TwaLauncher(Context context, @Nullable String providerPackage) {
        this(context, providerPackage, DEFAULT_SESSION_ID,
                new SharedPreferencesTokenStore(context));
    }

    /**
     * @deprecated This method is no longer recommended for use since TwaLauncher is rolling back to
     * sessionId instead of taskId.
     */
    @Deprecated(forRemoval = true)
    public TwaLauncher(Context context, @Nullable Integer taskId) {
        this(context, null, taskId);
    }

    /**
     * @deprecated This method is no longer recommended for use since TwaLauncher is rolling back to
     * sessionId instead of taskId.
     */
    @Deprecated(forRemoval = true)
    public TwaLauncher(Context context, @Nullable String providerPackage, @Nullable Integer taskId) {
        this(context, providerPackage, SessionStore.makeSessionId(taskId),
                new SharedPreferencesTokenStore(context));
    }

    /**
     * Same as above, but also accepts a session id. This allows to launch multiple TWAs in the same
     * task.
     */
    public TwaLauncher(Context context, @Nullable String providerPackage, @Nullable Integer sessionId,
                       TokenStore tokenStore) {
        this(context, providerPackage, sessionId, tokenStore, null);
    }

    /**
     * Same as above, but also verifies the browser. If {@code expectedToken} is non-null, the TWA
     * is only launched if the browser installed under {@code providerPackage} (which must then be
     * non-null) matches it (see {@link Token#matches}). Otherwise, the fallback strategy is invoked
     * with a {@code null} provider package ({@link #CCT_FALLBACK_STRATEGY} is replaced by
     * {@link #getBlockedDialogFallbackStrategy}, as it could open the url in the unverified
     * browser), and {@link #getProviderPackage()} returns {@code null}.
     */
    public TwaLauncher(Context context, @Nullable String providerPackage,
                       @Nullable Integer sessionId, TokenStore tokenStore,
                       @Nullable Token expectedToken) {
        this(context, providerPackage, sessionId, tokenStore, expectedToken, null);
    }

    /**
     * Creates a {@link TwaLauncher} targeting {@code providerPackage} (or an auto-selected browser
     * when {@code null}), scoped to {@code sessionId} (or a default ID when {@code null}) and
     * storing delegation tokens in {@code tokenStore}.
     *
     * <p>If {@code expectedToken} is non-null, the launch falls back unless {@code providerPackage}
     * is non-null and matches it. If {@code sessionProvider} is non-null, it owns session creation
     * and unbinding ({@link #destroy()} only cancels pending requests), and the returned session's
     * package is verified against the chosen provider.
     */
    public TwaLauncher(Context context, @Nullable String providerPackage,
                       @Nullable Integer sessionId, TokenStore tokenStore,
                       @Nullable Token expectedToken,
                       @Nullable SessionProvider sessionProvider) {
        mContext = context;
        mSessionId = (sessionId != null) ? sessionId : DEFAULT_SESSION_ID;
        mTokenStore = tokenStore;
        mSessionProvider = sessionProvider;
        if (providerPackage == null) {
            TwaProviderPicker.Action action =
                    TwaProviderPicker.pickProvider(context.getPackageManager());
            mProviderPackage = action.provider;
            mLaunchMode = action.launchMode;
        } else {
            mProviderPackage = providerPackage;
            mLaunchMode = TwaProviderPicker.LaunchMode.TRUSTED_WEB_ACTIVITY;
        }
        mTokenMismatch = expectedToken != null
                && !providerMatchesToken(context, providerPackage, expectedToken);
    }

    private static boolean providerMatchesToken(Context context, @Nullable String providerPackage,
            Token expectedToken) {
        if (providerPackage == null) {
            Log.e(TAG, "An expected Token was provided without a provider package.");
            return false;
        }
        boolean matches;
        try {
            matches = expectedToken.matches(providerPackage, context.getPackageManager());
        } catch (RuntimeException e) {
            // Token#matches may throw for malformed tokens.
            Log.e(TAG, "Could not verify " + providerPackage + " against the expected Token.", e);
            return false;
        }
        if (!matches) {
            Log.w(TAG, providerPackage + " is not installed or does not match the expected Token.");
        }
        return matches;
    }

    /**
     * Opens the specified url in a TWA.
     * When TWA is already running in the current task, the url will be opened in existing TWA,
     * if the same instance TwaLauncher is used. If another instance of TwaLauncher is used,
     * the TWA will be reused only if the session ids match (see constructors).
     * Uses a Custom Tabs fallback ({@link #CCT_FALLBACK_STRATEGY}) when no TWA provider is
     * available or when launching the Trusted Web Activity fails.
     *
     * @param url Url to open.
     */
    public void launch(Uri url) {
        launch(new TrustedWebActivityIntentBuilder(url), new QualityEnforcer(), null, null,
                CCT_FALLBACK_STRATEGY);
    }


    /**
     * Similar to {@link #launch(Uri)}, but allows more customization.
     *
     * @param twaBuilder {@link TrustedWebActivityIntentBuilder} containing the url to open, along with
     * optional parameters: status bar color, additional trusted origins, etc.
     * @param customTabsCallback {@link CustomTabsCallback} to get messages from the browser, use
     * for quality enforcement.
     * @param splashScreenStrategy {@link SplashScreenStrategy} to use for showing splash screens,
     * null if splash screen not needed.
     * @param completionCallback Callback triggered when the url has been opened.
     * @param fallbackStrategy Called when there is no TWA provider available or when launching
     * the Trusted Web Activity fails, or {@code null} to skip fallback.
     */
    public void launch(TrustedWebActivityIntentBuilder twaBuilder,
                       CustomTabsCallback customTabsCallback,
                       @Nullable SplashScreenStrategy splashScreenStrategy,
                       @Nullable Runnable completionCallback,
                       @Nullable FallbackStrategy fallbackStrategy) {
        if (mDestroyed) {
            throw new IllegalStateException("TwaLauncher already destroyed");
        }

        // If the browser did not match the expected Token, don't connect to it, launch it or
        // trust it, and don't pass it to the fallback strategy either.
        if (mTokenMismatch) {
            clearDelegationToken();
            if (fallbackStrategy == CCT_FALLBACK_STRATEGY) {
                fallbackStrategy = getBlockedDialogFallbackStrategy(null);
            }
            if (fallbackStrategy != null) {
                fallbackStrategy.launch(mContext, twaBuilder, null, completionCallback);
            }
            return;
        }

        if (mLaunchMode == TwaProviderPicker.LaunchMode.TRUSTED_WEB_ACTIVITY) {
            // The token is stored in launchWhenSessionEstablished() and cleared if the provider fails
            // to give us a session. See TwaLauncher's class comment on the delegation token lifecycle.
            launchTwa(twaBuilder, customTabsCallback, splashScreenStrategy, completionCallback,
                    fallbackStrategy);
        } else {
            // Non-TWA launch: the picked provider has not proven it serves a CustomTabsService, so it
            // must not retain delegation rights. Clear before launching, so revocation happens even if
            // the fallback throws.
            clearDelegationToken();
            if (fallbackStrategy != null) {
                fallbackStrategy.launch(mContext, twaBuilder, mProviderPackage, completionCallback);
            }
        }
    }

    /**
     * ChromeOS/ARC does not follow the TWA launch path, so DelegationService owns the token there
     * and TwaLauncher must touch neither end of it. Clearing under ARC breaks ChromeOS payments.
     */
    private boolean managesDelegationToken() {
        return mContext != null
                && !ChromeOsSupport.isRunningOnArc(mContext.getPackageManager());
    }

    private void storeDelegationToken() {
        if (!managesDelegationToken() || mProviderPackage == null) return;
        Log.d(TAG, "Storing delegation token for established TWA session (provider="
                + mProviderPackage + ").");
        mTokenStore.store(Token.create(mProviderPackage, mContext.getPackageManager()));
    }

    private void clearDelegationToken() {
        if (!managesDelegationToken()) return;
        // This revocation has no opt-out flag, so make it visible at development time.
        Log.d(TAG, "Clearing delegation token (provider=" + mProviderPackage
                + ", launchMode=" + mLaunchMode + "): no Trusted Web Activity session was"
                + " established. Notification delegation and Play Billing are suspended until the"
                + " next successful TWA-mode launch.");
        mTokenStore.store(null);
    }

    /**
     * Similar to {@link #launch(Uri)}, but allows more customization. Uses a Custom Tabs fallback
     * when a TWA provider is not available or when launching a TWA fails.
     *
     * @param twaBuilder {@link TrustedWebActivityIntentBuilder} containing the url to open, along with
     * optional parameters: status bar color, additional trusted origins, etc.
     * @param customTabsCallback {@link CustomTabsCallback} to get messages from the browser, use
     * for quality enforcement.
     * @param splashScreenStrategy {@link SplashScreenStrategy} to use for showing splash screens,
     * null if splash screen not needed.
     * @param completionCallback Callback triggered when the url has been opened.
     */
    public void launch(TrustedWebActivityIntentBuilder twaBuilder,
            CustomTabsCallback customTabsCallback,
            @Nullable SplashScreenStrategy splashScreenStrategy,
            @Nullable Runnable completionCallback) {
        launch(twaBuilder, customTabsCallback, splashScreenStrategy, completionCallback,
                CCT_FALLBACK_STRATEGY);
    }

    private void launchTwa(TrustedWebActivityIntentBuilder twaBuilder,
            CustomTabsCallback customTabsCallback,
            @Nullable SplashScreenStrategy splashScreenStrategy,
            @Nullable Runnable completionCallback,
            @Nullable FallbackStrategy fallbackStrategy) {
        if (splashScreenStrategy != null) {
            splashScreenStrategy.onTwaLaunchInitiated(mProviderPackage, twaBuilder);
        }

        Runnable onSessionCreatedRunnable = () ->
                launchWhenSessionEstablished(twaBuilder, splashScreenStrategy, completionCallback);

        Runnable onSessionCreationFailedRunnable = () -> {
            // The provider has been unable to create a session for us, we can't launch a
            // Trusted Web Activity. We launch a fallback specially designed to provide the
            // best user experience.
            clearDelegationToken();
            if (fallbackStrategy != null) {
                fallbackStrategy.launch(mContext, twaBuilder, mProviderPackage, completionCallback);
            }
        };

        if (mSessionProvider != null) {
            acquireSessionFromProvider(twaBuilder, customTabsCallback,
                    onSessionCreatedRunnable, onSessionCreationFailedRunnable);
        } else {
            acquireSessionWithServiceConnection(customTabsCallback,
                    onSessionCreatedRunnable, onSessionCreationFailedRunnable);
        }
    }

    private void acquireSessionFromProvider(
            TrustedWebActivityIntentBuilder twaBuilder,
            @Nullable CustomTabsCallback customTabsCallback,
            Runnable onSessionCreatedRunnable,
            Runnable onSessionCreationFailedRunnable) {
        if (mProviderPackage == null) {
            onSessionCreationFailedRunnable.run();
            return;
        }
        cancelPendingSessionRequest();
        mSession = null;
        SessionProvider.Callback providerCallback = createSessionProviderCallback(
                onSessionCreatedRunnable, onSessionCreationFailedRunnable);
        mPendingSessionCallback = providerCallback;
        try {
            mSessionProvider.acquireSession(
                    mProviderPackage, mSessionId, twaBuilder.getUri(), customTabsCallback,
                    providerCallback);
        } catch (RuntimeException e) {
            if (mPendingSessionCallback == providerCallback) {
                mPendingSessionCallback = null;
                Log.w(TAG, e);
                onSessionCreationFailedRunnable.run();
            } else {
                throw e;
            }
        }
    }

    private SessionProvider.Callback createSessionProviderCallback(
            Runnable onSessionCreatedRunnable, Runnable onSessionCreationFailedRunnable) {
        return new SessionProvider.Callback() {
            @Override
            public void onSessionCreated(@NonNull CustomTabsSession session) {
                if (!consumePendingCallback()) {
                    return;
                }
                if (session == null) {
                    onSessionCreationFailedRunnable.run();
                    return;
                }
                String sessionPackage =
                        new CustomTabsIntent.Builder(session).build().intent.getPackage();
                if (!mProviderPackage.equals(sessionPackage)) {
                    Log.w(TAG, "SessionProvider returned a session for " + sessionPackage
                            + ", expected " + mProviderPackage + ".");
                    onSessionCreationFailedRunnable.run();
                    return;
                }
                mSession = session;
                onSessionCreatedRunnable.run();
            }

            @Override
            public void onSessionCreationFailed() {
                if (!consumePendingCallback()) {
                    return;
                }
                onSessionCreationFailedRunnable.run();
            }

            private boolean consumePendingCallback() {
                if (mDestroyed || mContext == null || mPendingSessionCallback != this) {
                    return false;
                }
                mPendingSessionCallback = null;
                return true;
            }
        };
    }

    private void acquireSessionWithServiceConnection(
            @Nullable CustomTabsCallback customTabsCallback,
            Runnable onSessionCreatedRunnable,
            Runnable onSessionCreationFailedRunnable) {
        if (mSession != null) {
            onSessionCreatedRunnable.run();
            return;
        }

        if (mServiceConnection == null) {
            mServiceConnection = new TwaCustomTabsServiceConnection(customTabsCallback);
        }

        mServiceConnection.setSessionCreationRunnables(
                onSessionCreatedRunnable, onSessionCreationFailedRunnable);
        mServiceBound = CustomTabsClient.bindCustomTabsServicePreservePriority(
                mContext, mProviderPackage, mServiceConnection);
        if (!mServiceBound) {
            onSessionCreationFailedRunnable.run();
        }
    }

    private void launchWhenSessionEstablished(TrustedWebActivityIntentBuilder twaBuilder,
            @Nullable SplashScreenStrategy splashScreenStrategy,
            @Nullable Runnable completionCallback) {
        if (mSession == null) {
            throw new IllegalStateException("mSession is null in launchWhenSessionEstablished");
        }

        storeDelegationToken();

        if (splashScreenStrategy != null) {
            splashScreenStrategy.configureTwaBuilder(twaBuilder, mSession,
                    () -> launchWhenSplashScreenReady(twaBuilder, completionCallback));
        } else {
            launchWhenSplashScreenReady(twaBuilder, completionCallback);
        }
    }

    private void launchWhenSplashScreenReady(TrustedWebActivityIntentBuilder builder,
            @Nullable Runnable completionCallback) {
        if (mDestroyed || mSession == null) {
            return;  // Service was disconnected and / or TwaLauncher was destroyed while preparing
                     // the splash screen (e.g. user closed the app). See https://crbug.com/1052367
                     // for further details.
        }
        Log.d(TAG, "Launching Trusted Web Activity.");
        TrustedWebActivityIntent intent = onPrepareIntent(builder.build(mSession));
        if (mStartupUptimeMillis != 0) {
            intent.getIntent().putExtra(EXTRA_STARTUP_UPTIME_MILLIS, mStartupUptimeMillis);
        }
        intent.getIntent().putExtra(
                EXTRA_ANDROID_BROWSER_HELPER_VERSION, BuildConfig.LIBRARY_VERSION);
        FocusActivity.addToIntent(intent.getIntent(), mContext);
        intent.launchTrustedWebActivity(mContext);

        if (completionCallback != null) {
            completionCallback.run();
        }
    }

    /**
     * Hook method for subclasses to customize the Trusted Web Activity Intent before launch.
     * This method is called with the built Intent and can be overridden to add custom headers,
     * extras, or other modifications.
     *
     * @param intent the built TrustedWebActivityIntent that will be launched
     * @return the (potentially modified) TrustedWebActivityIntent to launch
     */
    protected TrustedWebActivityIntent onPrepareIntent(TrustedWebActivityIntent intent) {
        return intent;
    }

    /**
     * Performs clean-up.
     */
    public void destroy() {
        if (mDestroyed) {
            return;
        }
        mDestroyed = true;
        if (mServiceBound && mServiceConnection != null) {
            mContext.unbindService(mServiceConnection);
            mServiceBound = false;
        }
        mContext = null;
        cancelPendingSessionRequest();
    }

    private void cancelPendingSessionRequest() {
        if (mPendingSessionCallback == null) {
            return;
        }
        SessionProvider.Callback callback = mPendingSessionCallback;
        mPendingSessionCallback = null;
        if (mSessionProvider != null) {
            mSessionProvider.cancel(callback);
        }
    }

    /**
     * Returns package name of the browser this TwaLauncher is launching, or {@code null} if the
     * browser did not match the expected {@link Token} (so that it is not remembered as the last
     * launched provider).
     */
    @Nullable
    public String getProviderPackage() {
        if (mTokenMismatch) {
            return null;
        }
        return mProviderPackage;
    }

    /**
     * Returns the launch mode selected for this TwaLauncher.
     */
    @TwaProviderPicker.LaunchMode
    int getLaunchMode() {
        return mLaunchMode;
    }

    /**
     * Sets the timestamp (in SystemClock.uptimeMillis()) when the TWA launcher
     * activity was created. This timestamp is used to report the full startup
     * duration to the browser.
     */
    public void setStartupUptimeMillis(long startupUptimeMillis) {
        mStartupUptimeMillis = startupUptimeMillis;
    }

    /**
     * Shows a dialog explaining that no browser is available to open the URL.
     *
     * @param activity The {@link Activity} used to show the dialog.
     * @param queryInstalledBrowsers Whether to query the system for installed browsers to determine the browser name.
     * @param browserName The name of the browser to display, if known.
     */
    private static void showBrowserUnavailableDialog(Activity activity, boolean queryInstalledBrowsers, @Nullable String browserName) {
        if (queryInstalledBrowsers) {
            PackageManager pm = activity.getPackageManager();

            // Query for all browsers that can handle a standard URL. This allows us to find the
            // user's preferred browser to provide a helpful name in the dialog.
            Intent queryBrowsersIntent = new Intent()
                    .setAction(Intent.ACTION_VIEW)
                    .addCategory(Intent.CATEGORY_BROWSABLE)
                    .setData(Uri.fromParts("http", "", null));

            List<ResolveInfo> allBrowsers = pm.queryIntentActivities(queryBrowsersIntent,
                    PackageManager.MATCH_DEFAULT_ONLY | PackageManager.MATCH_UNINSTALLED_PACKAGES);

            browserName = activity.getString(R.string.provider_unavailable_default_browser);
            if (!allBrowsers.isEmpty()) {
                // The list is ordered from best to worst match, so we pick the first one.
                browserName = allBrowsers.get(0).loadLabel(pm).toString();
            }
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(activity, Theme_DeviceDefault_Dialog_Alert);
        builder.setTitle(R.string.provider_unavailable_title);

        if (TextUtils.isEmpty(browserName)) {
            builder.setMessage(activity.getString(R.string.provider_unavailable_fallback_message));
        } else {
            builder.setMessage(activity.getString(R.string.provider_unavailable_message, browserName));
        }

        builder.setPositiveButton(R.string.provider_unavailable_button_ok, (dialog, which) -> dialog.dismiss())
                .setCancelable(true);
        builder.setOnDismissListener(dialog -> activity.finish());
        builder.show();
    }

    private class TwaCustomTabsServiceConnection extends CustomTabsServiceConnection {
        private Runnable mOnSessionCreatedRunnable;
        private Runnable mOnSessionCreationFailedRunnable;
        private final CustomTabsCallback mCustomTabsCallback;

        TwaCustomTabsServiceConnection(CustomTabsCallback callback) {
            mCustomTabsCallback = callback;
        }

        private void setSessionCreationRunnables(@Nullable Runnable onSuccess,
                @Nullable Runnable onFailure) {
            mOnSessionCreatedRunnable = onSuccess;
            mOnSessionCreationFailedRunnable = onFailure;
        }

        @Override
        public void onCustomTabsServiceConnected(@NonNull ComponentName componentName,
                @NonNull CustomTabsClient client) {
            if (mDestroyed || mContext == null) {
                return;
            }
            if (!ChromeLegacyUtils
                    .supportsLaunchWithoutWarmup(mContext.getPackageManager(), mProviderPackage)) {
                client.warmup(0);
            }

            try {
                mSession = client.newSession(mCustomTabsCallback, mSessionId);

                if (mSession != null && mOnSessionCreatedRunnable != null) {
                    mOnSessionCreatedRunnable.run();
                } else if (mSession == null && mOnSessionCreationFailedRunnable != null) {
                    mOnSessionCreationFailedRunnable.run();
                }
            } catch (RuntimeException e) {
                Log.w(TAG, e);
                mOnSessionCreationFailedRunnable.run();
            }

            mOnSessionCreatedRunnable = null;
            mOnSessionCreationFailedRunnable = null;
        }

        @Override
        public void onServiceDisconnected(ComponentName componentName) {
            // Deliberately do not clear the delegation token here: service disconnection is
            // transient (e.g. backgrounding or memory pressure) and the provider has already
            // proven it serves a CustomTabsService for this session. Clearing on disconnect
            // would cause notification delegation and Play Billing verification to flap.
            mSession = null;
        }
    }
}
