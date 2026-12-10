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

import android.app.Activity;
import android.content.Intent;
import android.os.Build;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;

import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

/**
 * Tests for {@code obfuscatedAccountId} and {@code obfuscatedProfileId} validation in
 * {@link PaymentActivity}.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class PaymentActivityObfuscatedIdTest {
    private final MockBillingWrapper mWrapper = mock(MockBillingWrapper.class);

    @Before
    public void setUp() {
        PaymentActivityTestHelper.setUpVerifiedCaller(
                RuntimeEnvironment.getApplication(), mWrapper);
    }

    @After
    public void tearDown() {
        PaymentActivityTestHelper.tearDown();
    }

    @Test
    public void noId_connectsToPlayBilling() {
        PaymentActivity activity = launchActivity("{ 'sku' = 'mySku' }");

        assertConnectsToPlayBilling(activity);
    }

    @Test
    public void obfuscatedAccountId_maxLength_connectsToPlayBilling() {
        PaymentActivity activity =
                launchActivity(methodDataWithIdOfLength("obfuscatedAccountId", 64));

        assertConnectsToPlayBilling(activity);
    }

    @Test
    public void obfuscatedAccountId_tooLong_fails() {
        PaymentActivity activity =
                launchActivity(methodDataWithIdOfLength("obfuscatedAccountId", 65));

        assertFailsValidation(activity, "obfuscatedAccountId is limited to 64 characters.");
    }

    @Test
    public void obfuscatedProfileId_withoutAccountId_fails() {
        PaymentActivity activity = launchActivity(
                "{ 'sku' = 'mySku', 'obfuscatedProfileId' = 'profile123' }");

        assertFailsValidation(activity,
                "obfuscatedProfileId cannot be set without obfuscatedAccountId.");
    }

    @Test
    public void obfuscatedProfileId_withEmptyAccountId_fails() {
        PaymentActivity activity = launchActivity(
                "{ 'sku' = 'mySku', 'obfuscatedAccountId' = '', "
                        + "'obfuscatedProfileId' = 'profile123' }");

        assertFailsValidation(activity,
                "obfuscatedProfileId cannot be set without obfuscatedAccountId.");
    }

    @Test
    public void obfuscatedProfileId_withNullAccountId_fails() {
        PaymentActivity activity = launchActivity(
                "{ 'sku' = 'mySku', 'obfuscatedAccountId' = null, "
                        + "'obfuscatedProfileId' = 'profile123' }");

        assertFailsValidation(activity,
                "obfuscatedProfileId cannot be set without obfuscatedAccountId.");
    }

    @Test
    public void bothIds_maxLength_connectsToPlayBilling() {
        PaymentActivity activity = launchActivity(methodDataWithBothIds(64, 64));

        assertConnectsToPlayBilling(activity);
    }

    @Test
    public void validAccountIdAndTooLongProfileId_fails() {
        PaymentActivity activity = launchActivity(methodDataWithBothIds(64, 65));

        assertFailsValidation(activity, "obfuscatedProfileId is limited to 64 characters.");
    }

    @Test
    public void tooLongAccountIdAndValidProfileId_fails() {
        PaymentActivity activity = launchActivity(methodDataWithBothIds(65, 64));

        assertFailsValidation(activity, "obfuscatedAccountId is limited to 64 characters.");
    }

    private void assertConnectsToPlayBilling(PaymentActivity activity) {
        assertFalse(activity.isFinishing());
        verify(mWrapper).connect(any());
    }

    private void assertFailsValidation(PaymentActivity activity, String expectedMessage) {
        assertTrue(activity.isFinishing());
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).getResultCode());
        verify(mWrapper, never()).connect(any());

        Intent resultIntent = shadowOf(activity).getResultIntent();
        assertNotNull(resultIntent);
        String details = resultIntent.getStringExtra("details");
        assertNotNull(details);
        assertTrue(details.contains(expectedMessage));
    }

    private static PaymentActivity launchActivity(String methodDataJson) {
        return PaymentActivityTestHelper.buildController(methodDataJson).create().get();
    }

    private static String repeat(char ch, int length) {
        char[] chars = new char[length];
        Arrays.fill(chars, ch);
        return new String(chars);
    }

    private static String methodDataWithIdOfLength(String fieldName, int length) {
        return "{ 'sku' = 'mySku', '" + fieldName + "' = '" + repeat('a', length) + "' }";
    }

    private static String methodDataWithBothIds(int accountLen, int profileLen) {
        return "{ 'sku' = 'mySku', 'obfuscatedAccountId' = '" + repeat('a', accountLen)
                + "', 'obfuscatedProfileId' = '" + repeat('b', profileLen) + "' }";
    }
}
