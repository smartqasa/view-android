package com.smartqasa.view

/** The installed binary fixes the product. Server, form factor and intents cannot select one. */
internal object Product {
    val managed = BuildConfig.FLAVOR == "managed"
    val kiosk = managed || BuildConfig.FLAVOR == "kiosk"
}
