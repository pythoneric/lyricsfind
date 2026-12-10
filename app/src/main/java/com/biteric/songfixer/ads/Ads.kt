package com.biteric.songfixer.ads

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.biteric.songfixer.BuildConfig
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * AdMob: asks for consent where the law requires it (Google's consent form, e.g. in the EU and
 * UK), then starts the SDK. A banner shows under the song list ([BannerAd]); a full-screen ad only
 * after a batch finishes and its result has been read, paced by [AdPacing]. Ads are muted.
 * Nothing about the user's songs is passed to the SDK.
 */
class Ads(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val consent: ConsentInformation = UserMessagingPlatform.getConsentInformation(appContext)

    private val _ready = MutableStateFlow(false)
    /** Consent is settled and the SDK has started: ads may load. */
    val ready: StateFlow<Boolean> = _ready.asStateFlow()

    private val _privacyOptionsRequired = MutableStateFlow(false)
    /** The user must be able to change their consent: Settings shows "Ad privacy choices". */
    val privacyOptionsRequired: StateFlow<Boolean> = _privacyOptionsRequired.asStateFlow()

    private val pacing = AdPacing(now = SystemClock::elapsedRealtime)
    private var interstitial: InterstitialAd? = null
    private var loading = false
    private var started = false

    /** Updates consent (showing the form when it's needed), then starts ads. Call from the activity. */
    fun gatherConsent(activity: Activity) {
        consent.requestConsentInfoUpdate(
            activity,
            ConsentRequestParameters.Builder().build(),
            {
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) {
                    updatePrivacyOptions()
                    if (consent.canRequestAds()) start()
                }
            },
            // Offline, say: consent given in an earlier session still counts.
            { if (consent.canRequestAds()) start() },
        )
        // Consent from an earlier session: no need to wait for the update.
        if (consent.canRequestAds()) start()
    }

    /** Google's form for changing consent. */
    fun showPrivacyOptions(activity: Activity) {
        UserMessagingPlatform.showPrivacyOptionsForm(activity) { updatePrivacyOptions() }
    }

    private fun updatePrivacyOptions() {
        _privacyOptionsRequired.value =
            consent.privacyOptionsRequirementStatus == ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
    }

    private fun start() {
        if (started) return
        started = true
        updatePrivacyOptions()
        // The SDK's start-up is slow; keep it off the main thread. Its callback comes on the main thread.
        scope.launch(Dispatchers.IO) {
            // The developer's own phones get test ads through the real units (release builds), so
            // nobody taps a live ad of their own. Debug builds use Google's test units anyway.
            MobileAds.setRequestConfiguration(
                RequestConfiguration.Builder().setTestDeviceIds(TEST_DEVICE_IDS).build(),
            )
            MobileAds.initialize(appContext) {
                MobileAds.setAppMuted(true)
                _ready.value = true
                loadInterstitial()
            }
        }
    }

    private fun loadInterstitial() {
        if (loading || interstitial != null || !_ready.value) return
        loading = true
        InterstitialAd.load(
            appContext,
            BuildConfig.ADMOB_INTERSTITIAL_ID,
            AdRequest.Builder().build(),
            object : InterstitialAdLoadCallback() {
                override fun onAdLoaded(ad: InterstitialAd) {
                    loading = false
                    interstitial = ad
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                }
            },
        )
    }

    /**
     * A batch finished and the user has read its result: a natural pause. Now and then (see
     * [AdPacing]) a full-screen ad shows.
     */
    fun onBatchFinished(activity: Activity) {
        if (!_ready.value || !pacing.mayShow()) return
        val ad = interstitial ?: return loadInterstitial()
        interstitial = null
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() = pacing.onShown()
            override fun onAdDismissedFullScreenContent() = loadInterstitial()
            override fun onAdFailedToShowFullScreenContent(error: AdError) = loadInterstitial()
        }
        ad.show(activity)
    }

    companion object {
        /**
         * Hashed device IDs the Ads SDK logs as `setTestDeviceIds(...)` (`adb logcat | grep setTestDeviceIds`).
         * They depend on the signing key: these are for release builds signed with
         * songfixer-release.jks.
         */
        val TEST_DEVICE_IDS: List<String> = listOf(
            "AF92106CD02E51E1244771AE27301EBA", // Galaxy Z Fold7
            "2185A65811534EE45B44EE63A334AB8F", // Galaxy S26 Ultra
            "BBB5F18A67C92F553ABD7B92CFBFB09F", // Galaxy Tab (SM-X920)
        )
    }
}
