package com.smartqasa.view.browser

import android.webkit.WebViewClient
import com.smartqasa.view.R

enum class Problem(val title: Int, val detail: Int) {
    OFFLINE(R.string.offline, R.string.offline_help),
    SERVER(R.string.connect_failed, R.string.connect_help),
    CERTIFICATE(R.string.bad_certificate, R.string.certificate_help),
    PERMISSION(R.string.permission_title, R.string.permission_help),
    ADDRESS(R.string.bad_path, R.string.path_help),
    LOCAL_ADDRESS(R.string.no_internal, R.string.no_internal_help),
    ACCOUNT(R.string.denied, R.string.denied_help),
    REDIRECT(R.string.outside, R.string.outside_help),
    NOT_HOME(R.string.not_home, R.string.not_home_help),
    SESSION(R.string.session, R.string.session_help),
    PAIR_NETWORK(R.string.network_title, R.string.view_pair_network),
    INTEGRATION(R.string.no_view, R.string.no_view_help),
    REGISTRATION(R.string.register_failed, R.string.register_failed_help),
    NETWORK(R.string.wrong_network, R.string.wrong_network_help),
    WEBVIEW(R.string.web_failed, R.string.web_help);

    companion object {
        fun network(code: Int, offline: Boolean) = when {
            code == WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> CERTIFICATE
            code == WebViewClient.ERROR_BAD_URL -> ADDRESS
            offline -> OFFLINE
            else -> SERVER
        }

        fun http(status: Int) = when (status) {
            401, 403 -> ACCOUNT
            404, 410 -> ADDRESS
            else -> SERVER
        }
    }
}
