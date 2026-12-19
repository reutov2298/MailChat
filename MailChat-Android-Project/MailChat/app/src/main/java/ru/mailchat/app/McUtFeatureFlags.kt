package ru.mailchat.app

import android.content.Context

/** Runtime opt-in for the UT migration. Default-off preserves the legacy MC transport paths. */
object McUtFeatureFlags {
    private const val PREFERENCES = "mc_ut_feature_flags"
    private const val RUNTIME_ENABLED = "ut_runtime_enabled"

    fun isRuntimeEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(RUNTIME_ENABLED, false)

    fun setRuntimeEnabled(context: Context, enabled: Boolean): Boolean =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .edit().putBoolean(RUNTIME_ENABLED, enabled).commit()
}
