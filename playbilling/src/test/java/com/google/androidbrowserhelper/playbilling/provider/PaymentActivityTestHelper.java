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

package com.google.androidbrowserhelper.playbilling.provider;

import static org.robolectric.Shadows.shadowOf;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import android.os.Bundle;

import com.google.androidbrowserhelper.trusted.SharedPreferencesTokenStore;

import org.robolectric.Robolectric;
import org.robolectric.android.controller.ActivityController;

import java.util.ArrayList;
import java.util.Collections;

/**
 * Shared Robolectric test fixtures and helpers for {@link PaymentActivity} tests.
 */
final class PaymentActivityTestHelper {
    static final String CALLER = "com.test.browser";
    static final String PAYMENT_METHOD = "https://play.google.com/billing";

    private PaymentActivityTestHelper() {}

    static void setUpVerifiedCaller(Application context, MockBillingWrapper wrapper) {
        PackageInfo caller = new PackageInfo();
        caller.packageName = CALLER;
        caller.signatures = new Signature[]{new Signature("abcdef1234567890")};
        shadowOf(context.getPackageManager()).installPackage(caller);
        new SharedPreferencesTokenStore(context)
                .setVerifiedProvider(CALLER, context.getPackageManager());

        BillingWrapperFactory.setBillingWrapperForTesting(wrapper);
    }

    static void tearDown() {
        BillingWrapperFactory.setBillingWrapperForTesting(null);
    }

    static ActivityController<PaymentActivity> buildController(String methodDataJson) {
        Bundle methodData = new Bundle();
        methodData.putString(PAYMENT_METHOD, methodDataJson.replace('\'', '\"'));

        Intent intent = new Intent();
        intent.putStringArrayListExtra("methodNames",
                new ArrayList<>(Collections.singletonList(PAYMENT_METHOD)));
        intent.putExtra("methodData", methodData);

        ActivityController<PaymentActivity> controller =
                Robolectric.buildActivity(PaymentActivity.class, intent);
        shadowOf(controller.get()).setCallingActivity(new ComponentName(CALLER, "Caller"));
        return controller;
    }
}
