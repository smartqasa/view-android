package com.smartqasa.view.connection

import androidx.appcompat.app.AppCompatActivity
import com.smartqasa.view.Configuration

@Suppress("UNUSED_PARAMETER")
internal fun Page.initialOvernight(host: AppCompatActivity, draft: SetupState) = Unit

@Suppress("UNUSED_PARAMETER")
internal fun reviewManagedAccess(activity: AppCompatActivity, draft: SetupState, home: Configuration,
    routes: HomeRoutes, complete: (Configuration) -> Unit) = complete(home)
