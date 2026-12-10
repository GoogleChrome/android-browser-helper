# Play Billing

> [!IMPORTANT]
> **Action Required:** Android Browser Helper Billing 1.2.0 upgrades Google Play Billing Library to version 8.3.0. Apps using older versions will be unable to publish updates to Google Play after August 31, 2026.
> 
> See the [Migrate to Google Play Billing Library 8](docs/play-billing-library-8-migration.md) guide for update instructions and details on behavioral changes.

The Play Billing module provides capabilities for your TWA app to connect with [Google Play Billing library](https://developer.android.com/google/play/billing), for example you can:

* ~~Query purchase history~~ *(Note: No longer supported as of Play Billing Library 8. See migration guide.)*
* Initialize a payment
* Query product details

The module uses [Version 8.3.0](https://developer.android.com/google/play/billing/release-notes#8-0-0) of the Google Play Billing library.


## How to use it? (Website)
To use this API from your website you can do it as follows:
```js
const PAYMENT_METHOD = 'https://play.google.com/billing'; 
const ITEM_IDS = [  
     'android.test.purchased',  
     'android.test.canceled', 
] 

const service = await window.getDigitalGoodsService(PAYMENT_METHOD); 
const details = await service.getDetails(ITEM_IDS);
console.log(details);
```

## How to use it? (Android Project)
To use it from your Android project you will need to do two steps:
Add this to your `AndroidManifest.xml`

```xml
      <activity
            android:name="com.google.androidbrowserhelper.playbilling.provider.PaymentActivity"
            android:theme="@android:style/Theme.Translucent.NoTitleBar"
            android:configChanges="mcc|mnc|locale|touchscreen|keyboard|keyboardHidden|navigation|orientation|screenLayout|uiMode|screenSize|smallestScreenSize|density|layoutDirection|colorMode|fontScale|fontWeightAdjustment|grammaticalGender"
            android:exported="true">

            <intent-filter>
                <action android:name="org.chromium.intent.action.PAY" />
            </intent-filter>

            <meta-data
                android:name="org.chromium.default_payment_method_name"
                android:value="https://play.google.com/billing" />
      </activity>

      <service
            android:name="com.google.androidbrowserhelper.playbilling.provider.PaymentService"
            android:exported="true" >
            <intent-filter>
                <action android:name="org.chromium.intent.action.IS_READY_TO_PAY" />
            </intent-filter>
      </service>
```

Create a new Service that extends `DelegationService` with this line in `onCreate()` method:
```java
registerExtraCommandHandler(new DigitalGoodsRequestHandler(getApplicationContext()));
```
Then add it to your AndroidManifest and make it exported (`android:exported="true"`).



You can find a working demo [here](https://github.com/GoogleChrome/android-browser-helper/tree/main/demos/twa-play-billing)
