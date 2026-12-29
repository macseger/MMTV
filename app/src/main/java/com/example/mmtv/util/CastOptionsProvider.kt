package com.example.mmtv.util

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.CastMediaControlIntent

class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        return CastOptions.Builder()
            .apply { if (com.example.mmtv.BuildConfig.IS_DEV) setStopReceiverApplicationWhenEndingSession(true) }
            .setReceiverApplicationId("CC1AD845") // Default Media Receiver ID
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? {
        return null
    }
}
