package com.kazavchinskyy.quotapulse.widget

import android.content.Context
import androidx.glance.appwidget.updateAll

object QuotaWidgetUpdater {
    suspend fun refreshAll(context: Context) {
        val appContext = context.applicationContext
        runCatching { QuotaPulseMiniWidget().updateAll(appContext) }
        runCatching { QuotaPulseMediumWidget().updateAll(appContext) }
        runCatching { QuotaPulseDashboardWidget().updateAll(appContext) }
    }
}
