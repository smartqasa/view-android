package com.smartqasa.view.apps

import android.content.Context
import com.smartqasa.view.Configuration
import com.smartqasa.view.connection.Session
import com.smartqasa.view.connection.ViewProtocol
import com.smartqasa.view.mobile.DeliveryExtension
import kotlinx.coroutines.CoroutineScope

@Suppress("UNUSED_PARAMETER")
internal object AppDelivery {
    fun attach(scope: CoroutineScope, context: Context, protocol: ViewProtocol, session: Session,
        read: () -> Configuration, interactive: () -> Boolean): DeliveryExtension? = null
}
