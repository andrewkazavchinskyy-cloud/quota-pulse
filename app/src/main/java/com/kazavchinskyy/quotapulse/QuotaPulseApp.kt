package com.kazavchinskyy.quotapulse

import android.app.Application
import com.kazavchinskyy.quotapulse.data.SubscriptionRepository
import com.kazavchinskyy.quotapulse.data.local.QuotaPulseDatabase
import com.kazavchinskyy.quotapulse.data.security.EncryptedCredentialStore
import com.kazavchinskyy.quotapulse.worker.QuotaSyncWorker
import com.kazavchinskyy.quotapulse.worker.RenewalReminderWorker

class AppContainer(app: Application) {
    val database: QuotaPulseDatabase = QuotaPulseDatabase.getInstance(app)
    val credentialStore: EncryptedCredentialStore = EncryptedCredentialStore(app)
    val repository: SubscriptionRepository = SubscriptionRepository(
        appContext = app,
        dao = database.subscriptionDao(),
        credentialStore = credentialStore,
    )
}

class QuotaPulseApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        RenewalReminderWorker.createChannel(this)
        QuotaSyncWorker.schedulePeriodic(this)
        RenewalReminderWorker.scheduleDaily(this)
    }
}
