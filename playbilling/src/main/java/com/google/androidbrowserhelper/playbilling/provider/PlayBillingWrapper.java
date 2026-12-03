// Copyright 2020 Google Inc. All Rights Reserved.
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
import android.content.Context;

import androidx.annotation.Nullable;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.AcknowledgePurchaseResponseListener;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.ConsumeResponseListener;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesResponseListener;
import com.android.billingclient.api.PurchasesUpdatedListener;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.QueryProductDetailsResult;

import java.util.ArrayList;
import java.util.List;

/**
 * A {@link BillingWrapper} that communicates with the Play Billing libraries.
 */
public class PlayBillingWrapper implements BillingWrapper {
    private final Listener mListener;
    private final BillingClient mClient;

    private final PurchasesUpdatedListener mPurchaseUpdateListener =
            new PurchasesUpdatedListener() {
        @Override
        public void onPurchasesUpdated(BillingResult billingResult, @Nullable List<Purchase> list) {
            Logging.logPurchasesUpdate(billingResult, list);

            if (list == null || list.size() == 0) {
                mListener.onPurchaseFlowComplete(billingResult, "");
            } else {
                mListener.onPurchaseFlowComplete(billingResult, list.get(0).getPurchaseToken());
            }
        }
    };

    public PlayBillingWrapper(Context context, Listener listener) {
        mListener = listener;
        mClient = BillingClient
                .newBuilder(context)
                .setListener(mPurchaseUpdateListener)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder()
                        .enableOneTimeProducts()
                        .build())
                .build();
    }

    @Override
    public void connect(BillingClientStateListener callback) {
        mClient.startConnection(callback);
    }

    @Override
    public void queryProductDetails(@BillingClient.ProductType String productType, List<String> productIds,
            final BillingWrapper.ProductDetailsResponseListener callback) {
        List<QueryProductDetailsParams.Product> productList = new ArrayList<>();
        for (String productId : productIds) {
            productList.add(
                QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(productId)
                    .setProductType(productType)
                    .build()
            );
        }
        QueryProductDetailsParams params = QueryProductDetailsParams.newBuilder()
                .setProductList(productList)
                .build();

        mClient.queryProductDetailsAsync(params, new com.android.billingclient.api.ProductDetailsResponseListener() {
            @Override
            public void onProductDetailsResponse(BillingResult billingResult, QueryProductDetailsResult queryProductDetailsResult) {
                List<ProductDetails> productDetailsList = queryProductDetailsResult.getProductDetailsList();
                callback.onProductDetailsResponse(billingResult, productDetailsList != null ? productDetailsList : new ArrayList<>());
            }
        });
    }

    @Override
    public void queryPurchases(@BillingClient.ProductType String productType,
                               PurchasesResponseListener callback) {
        QueryPurchasesParams params = QueryPurchasesParams.newBuilder()
                .setProductType(productType)
                .build();
        mClient.queryPurchasesAsync(params, callback);
    }

    @Override
    public void acknowledge(String token, AcknowledgePurchaseResponseListener callback) {
        AcknowledgePurchaseParams params = AcknowledgePurchaseParams
                .newBuilder()
                .setPurchaseToken(token)
                .build();

        mClient.acknowledgePurchase(params, callback);
    }

    @Override
    public void consume(String token, ConsumeResponseListener callback) {
        ConsumeParams params = ConsumeParams
                .newBuilder()
                .setPurchaseToken(token)
                .build();

        mClient.consumeAsync(params, callback);
    }

    @Override
    public boolean launchPaymentFlow(Activity activity, ProductDetails productDetails, MethodData methodData) {
        BillingFlowParams.SubscriptionUpdateParams.Builder subUpdateParamsBuilder =
            BillingFlowParams.SubscriptionUpdateParams.newBuilder();

        BillingFlowParams.ProductDetailsParams.Builder productDetailsParamsBuilder =
            BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(productDetails);

        if (productDetails.getProductType().equals(BillingClient.ProductType.SUBS)) {
            List<ProductDetails.SubscriptionOfferDetails> offerDetails =
                productDetails.getSubscriptionOfferDetails();
            if (offerDetails != null && !offerDetails.isEmpty()) {
                productDetailsParamsBuilder.setOfferToken(offerDetails.get(0).getOfferToken());
            }
        }

        List<BillingFlowParams.ProductDetailsParams> productDetailsParamsList = new ArrayList<>();
        productDetailsParamsList.add(productDetailsParamsBuilder.build());

        BillingFlowParams.Builder builder = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(productDetailsParamsList);

        if (methodData.obfuscatedAccountId != null) {
            builder.setObfuscatedAccountId(methodData.obfuscatedAccountId);
        }

        if (methodData.obfuscatedProfileId != null) {
            builder.setObfuscatedProfileId(methodData.obfuscatedProfileId);
        }

        if (methodData.replacementMode != null) {
            subUpdateParamsBuilder.setSubscriptionReplacementMode(methodData.replacementMode);
        }

        if (methodData.purchaseToken != null) {
            subUpdateParamsBuilder.setOldPurchaseToken(methodData.purchaseToken);
            builder.setSubscriptionUpdateParams(subUpdateParamsBuilder.build());
        }

        BillingResult result = mClient.launchBillingFlow(activity, builder.build());

        Logging.logLaunchPaymentFlow(result);

        return result.getResponseCode() == BillingClient.BillingResponseCode.OK;
    }
}
