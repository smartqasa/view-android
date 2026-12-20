package com.smartqasa.view.discovery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

fun Context.canReachLocalHomes() = Build.VERSION.SDK_INT < 37 ||
    checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
