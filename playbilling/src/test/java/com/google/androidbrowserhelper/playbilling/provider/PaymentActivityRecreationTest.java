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
import android.os.Bundle;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ProductDetails;

import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.ArgumentCaptor;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.internal.DoNotInstrument;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.robolectric.Shadows.shadowOf;

/**
 * Tests for activity recreation and post-destroy lifecycle handling in {@link PaymentActivity}.
 */
@RunWith(RobolectricTestRunner.class)
@DoNotInstrument
@Config(sdk = {Build.VERSION_CODES.O_MR1})
public class PaymentActivityRecreationTest {
    private static final String DEFAULT_METHOD_DATA = "{ \"sku\": \"mySku\" }";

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
    public void freshCreation_connectsToPlayBilling() {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create().get();

        assertFalse(activity.isFinishing());
        verify(mWrapper).connect(any());
    }

    @Test
    public void recreatedWithSavedInstanceState_failsWithoutConnecting() throws JSONException {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create(new Bundle()).get();

        assertFailedOnRecreation(activity);
        verify(mWrapper, never()).connect(any());
    }

    @Test
    public void saveAndRecreateLifecycle_doesNotConnectSecondTime() throws JSONException {
        ActivityController<PaymentActivity> firstController = buildController();
        PaymentActivity firstActivity = firstController.create().get();

        assertFalse(firstActivity.isFinishing());
        verify(mWrapper, times(1)).connect(any());

        Bundle outState = new Bundle();
        firstController.saveInstanceState(outState);
        firstController.destroy();

        ActivityController<PaymentActivity> recreatedController = buildController();
        PaymentActivity recreatedActivity = recreatedController.create(outState).get();

        assertFailedOnRecreation(recreatedActivity);
        verify(mWrapper, times(1)).connect(any());
        recreatedController.destroy();
    }

    @Test
    public void billingConnectedAfterDestroy_doesNotQueryOrLaunchPaymentFlow() {
        ActivityController<PaymentActivity> controller = buildController();
        controller.create();
        BillingClientStateListener listener = captureBillingClientStateListener();

        controller.destroy();

        listener.onBillingSetupFinished(BillingResult.newBuilder().build());

        verify(mWrapper, never()).queryProductDetails(any(), any(), any());
        verify(mWrapper, never()).launchPaymentFlow(any(), any(), any());
    }

    @Test
    public void billingDisconnectedAfterDestroy_doesNotSetResult() {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create().get();
        BillingClientStateListener listener = captureBillingClientStateListener();

        controller.destroy();

        listener.onBillingServiceDisconnected();

        assertNull(shadowOf(activity).getResultIntent());
    }

    @Test
    public void productDetailsQueriedAfterDestroy_doesNotLaunchPaymentFlow() {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create().get();
        BillingClientStateListener listener = captureBillingClientStateListener();

        BillingResult okResult = BillingResult.newBuilder()
                .setResponseCode(BillingClient.BillingResponseCode.OK)
                .build();
        listener.onBillingSetupFinished(okResult);

        ArgumentCaptor<BillingWrapper.ProductDetailsResponseListener> callbackCaptor =
                ArgumentCaptor.forClass(BillingWrapper.ProductDetailsResponseListener.class);
        verify(mWrapper, times(2)).queryProductDetails(any(), any(), callbackCaptor.capture());

        controller.destroy();

        ProductDetails mockProductDetails = mock(ProductDetails.class);
        callbackCaptor.getAllValues().get(0).onProductDetailsResponse(
                okResult, Collections.singletonList(mockProductDetails));
        callbackCaptor.getAllValues().get(1).onProductDetailsResponse(
                okResult, Collections.emptyList());

        verify(mWrapper, never()).launchPaymentFlow(any(), any(), any());
        assertNull(shadowOf(activity).getResultIntent());
    }

    @Test
    public void purchaseFlowCompleteAfterDestroy_doesNotSetResult() {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create().get();

        controller.destroy();

        activity.onPurchaseFlowComplete(
                BillingResult.newBuilder()
                        .setResponseCode(BillingClient.BillingResponseCode.OK)
                        .build(),
                "token123");

        assertNull(shadowOf(activity).getResultIntent());
    }

    @Test
    public void callbacksAfterFinish_doNotQueryOrOverwriteResult() {
        ActivityController<PaymentActivity> controller = buildController();
        PaymentActivity activity = controller.create().get();
        BillingClientStateListener listener = captureBillingClientStateListener();

        // Trigger finish() without destroying the activity (isFinishing() == true,
        // isDestroyed() == false).
        activity.finish();
        assertTrue(activity.isFinishing());
        assertFalse(activity.isDestroyed());

        BillingResult okResult = BillingResult.newBuilder()
                .setResponseCode(BillingClient.BillingResponseCode.OK)
                .build();
        listener.onBillingSetupFinished(okResult);
        listener.onBillingServiceDisconnected();
        activity.onPurchaseFlowComplete(okResult, "token123");

        verify(mWrapper, never()).queryProductDetails(any(), any(), any());
        verify(mWrapper, never()).launchPaymentFlow(any(), any(), any());
        assertNull(shadowOf(activity).getResultIntent());
    }

    private BillingClientStateListener captureBillingClientStateListener() {
        ArgumentCaptor<BillingClientStateListener> listenerCaptor =
                ArgumentCaptor.forClass(BillingClientStateListener.class);
        verify(mWrapper).connect(listenerCaptor.capture());
        return listenerCaptor.getValue();
    }

    private static ActivityController<PaymentActivity> buildController() {
        return PaymentActivityTestHelper.buildController(DEFAULT_METHOD_DATA);
    }

    private static void assertFailedOnRecreation(PaymentActivity activity) throws JSONException {
        assertTrue(activity.isFinishing());
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).getResultCode());

        Intent resultIntent = shadowOf(activity).getResultIntent();
        assertNotNull(resultIntent);
        assertEquals(PaymentActivityTestHelper.PAYMENT_METHOD,
                resultIntent.getStringExtra("methodName"));

        String details = resultIntent.getStringExtra("details");
        assertNotNull(details);
        JSONObject detailsJson = new JSONObject(details);
        assertTrue(detailsJson.getString("error").contains("recreated"));
    }
}
